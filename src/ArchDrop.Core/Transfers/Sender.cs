using System.Net;
using System.Net.Http.Json;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Text;
using ArchDrop.Core.Discovery;
using Microsoft.AspNetCore.StaticFiles;

namespace ArchDrop.Core.Transfers;

public sealed class Sender(X509Certificate2 identity, AppSettings? settings = null)
{
    public const int MaxTextBytes = 16 * 1024;
    private const string Api = "/api/localsend/v2/";
    private static readonly FileExtensionContentTypeProvider Types = new();
    private sealed record Metadata(string Id, string FileName, long Size, string FileType, string? Preview = null);
    private sealed record Approval(string SessionId, Dictionary<string, string> Files);

    public async Task<int> SendAsync(IPAddress address, Device peer, IReadOnlyList<string> paths,
        IProgress<TransferStatus> progress, CancellationToken token, string? pin = null, string? text = null)
    {
        var local = Device.Desktop(identity.GetCertHashString(HashAlgorithmName.SHA256), settings);
        if (!peer.IsPeer(local.Fingerprint)) throw new InvalidDataException("Refresh the device list and try again.");
        if (text == null && paths.Count is < 1 or > 1000) throw new InvalidDataException("Choose between 1 and 1,000 files.");
        var sources = new Dictionary<string, FileInfo>();
        var files = new Dictionary<string, Metadata>();
        if (text != null)
        {
            if (paths.Count != 0 || string.IsNullOrWhiteSpace(text) || Encoding.UTF8.GetByteCount(text) > MaxTextBytes)
                throw new InvalidDataException("Send text separately, up to 16 KiB.");
            var id = Guid.NewGuid().ToString();
            files.Add(id, new(id, "Message.txt", Encoding.UTF8.GetByteCount(text), "text/plain", text));
        }
        foreach (var path in paths)
        {
            token.ThrowIfCancellationRequested();
            var source = new FileInfo(path);
            var id = Guid.NewGuid().ToString();
            var type = Types.TryGetContentType(source.Name, out var mime) ? mime : "application/octet-stream";
            files.Add(id, new(id, source.Name, source.Length, type));
            sources.Add(id, source);
        }

        using var client = Registration.CreateClient(address, peer, Timeout.InfiniteTimeSpan, identity);
        using var wait = CancellationTokenSource.CreateLinkedTokenSource(token);
        wait.CancelAfter(TimeSpan.FromMinutes(2));
        progress.Report(new($"Waiting for {peer.Alias} to accept", 0, 0, true));
        var prepare = Api + "prepare-upload" + (pin == null ? "" : "?pin=" + Uri.EscapeDataString(pin));
        using var response = await client.PostAsJsonAsync(prepare, new { info = local, files },
            wait.Token).ConfigureAwait(false);
        if (response.StatusCode == HttpStatusCode.NoContent) return text == null ? 0 : 1;
        CheckResponse(response);
        var approval = await response.Content.ReadFromJsonAsync<Approval>(wait.Token).ConfigureAwait(false);
        if (approval == null || string.IsNullOrWhiteSpace(approval.SessionId) || approval.Files == null)
            throw new InvalidDataException("The receiver returned an invalid session.");

        var session = Uri.EscapeDataString(approval.SessionId);
        try
        {
            if (approval.Files.Count == 0 || approval.Files.Any(pair =>
                !files.ContainsKey(pair.Key) || string.IsNullOrWhiteSpace(pair.Value)))
                throw new InvalidDataException("The receiver returned invalid file tokens.");
            var total = approval.Files.Keys.Sum(id => files[id].Size);
            long sent = 0;
            foreach (var (id, fileToken) in approval.Files)
            {
                token.ThrowIfCancellationRequested();
                var metadata = files[id];
                var message = $"Sending {metadata.FileName} to {peer.Alias}";
                progress.Report(new(message, sent, total, true));
                using var idle = CancellationTokenSource.CreateLinkedTokenSource(token);
                idle.CancelAfter(TimeSpan.FromMinutes(2));
                long last = 0;
                using HttpContent body = text != null ? new ByteArrayContent(Encoding.UTF8.GetBytes(text))
                    : new FileBody(sources[id], metadata.Size, count =>
                {
                    sent += count;
                    if (Environment.TickCount64 - last < 100 && sent != total) return;
                    last = Environment.TickCount64;
                    idle.CancelAfter(TimeSpan.FromMinutes(2));
                    progress.Report(new(message, sent, total, true));
                });
                body.Headers.ContentType = new("application/octet-stream");
                var route = $"{Api}upload?sessionId={session}&fileId={id}&token={Uri.EscapeDataString(fileToken)}";
                using var uploaded = await client.PostAsync(route, body, idle.Token).ConfigureAwait(false);
                CheckResponse(uploaded);
            }
            return approval.Files.Count;
        }
        catch
        {
            using var cleanup = new CancellationTokenSource(TimeSpan.FromSeconds(3));
            try
            {
                using var cancelled = await client.PostAsync($"{Api}cancel?sessionId={session}", null,
                    cleanup.Token).ConfigureAwait(false);
            }
            catch (Exception ex) when (ex is HttpRequestException or OperationCanceledException) { }
            throw;
        }
    }

    private static void CheckResponse(HttpResponseMessage response)
    {
        if (response.IsSuccessStatusCode) return;
        throw new HttpRequestException(response.StatusCode switch
        {
            HttpStatusCode.Unauthorized => "The receiver needs a valid PIN.",
            HttpStatusCode.TooManyRequests => "Too many attempts. Wait a minute before trying again.",
            HttpStatusCode.UnprocessableEntity => "The receiver reported a checksum mismatch. Send the file again.",
            HttpStatusCode.Forbidden => "The receiver declined or cancelled the transfer.",
            HttpStatusCode.Conflict => "The receiver is busy. Try again after its current transfer.",
            _ => $"The receiver returned HTTP {(int)response.StatusCode}."
        }, null, response.StatusCode);
    }

    private sealed class FileBody(FileInfo source, long size, Action<int> advance) : HttpContent
    {
        protected override bool TryComputeLength(out long length)
        {
            length = size;
            return true;
        }

        protected override Task SerializeToStreamAsync(Stream stream, TransportContext? context) =>
            SerializeToStreamAsync(stream, context, CancellationToken.None);

        protected override async Task SerializeToStreamAsync(Stream stream, TransportContext? context,
            CancellationToken token)
        {
            await using var input = new FileStream(source.FullName, FileMode.Open, FileAccess.Read,
                FileShare.Read, 65536, FileOptions.Asynchronous | FileOptions.SequentialScan);
            if (input.Length != size || File.GetLastWriteTimeUtc(source.FullName) != source.LastWriteTimeUtc)
                throw new IOException("The file changed after selection. Select it again.");
            var buffer = new byte[65536];
            int count;
            while ((count = await input.ReadAsync(buffer, token).ConfigureAwait(false)) != 0)
            {
                await stream.WriteAsync(buffer.AsMemory(0, count), token).ConfigureAwait(false);
                advance(count);
            }
        }
    }
}
