using System.Net;
using System.Security.Cryptography;
using System.Text.Json;
using ArchDrop.Core.Discovery;
using Microsoft.AspNetCore.Builder;
using Microsoft.AspNetCore.Http;
using Microsoft.AspNetCore.Http.Features;
using Microsoft.AspNetCore.Routing;

namespace ArchDrop.Core.Transfers;

public sealed record Offer(string Alias, IPAddress Address, IncomingFile[] Files, long Total)
{
    public string? Message => Files is [{ FileType: "text/plain", Preview: { } text, Sha256: null }]
        && Total <= Sender.MaxTextBytes && System.Text.Encoding.UTF8.GetByteCount(text) == Total ? text : null;
}
public sealed record TransferStatus(string Message, long Bytes, long Total, bool Active, string? ReceivedText = null);

public sealed class Receiver(string folder, Func<Offer, CancellationToken, Task<bool>> confirm,
    string? pinHash = null)
{
    private sealed record Preparation(Device Info, Dictionary<string, IncomingFile> Files);
    private sealed class Session(Offer offer)
    {
        public Offer Offer { get; } = offer;
        public string Id { get; } = Convert.ToHexString(RandomNumberGenerator.GetBytes(32));
        public Dictionary<string, string> Tokens { get; } = offer.Files.ToDictionary(f => f.Id,
            _ => Convert.ToHexString(RandomNumberGenerator.GetBytes(32)));
        public Dictionary<string, IncomingFile> Pending { get; } = offer.Files.ToDictionary(f => f.Id);
        public CancellationTokenSource Stop { get; } = new();
        public bool Accepted;
        public int Completed;
        public long Bytes;
        public long LastUpdate;
    }

    private readonly object _gate = new();
    private Session? _current;
    private readonly Dictionary<IPAddress, (long Until, int Attempts)> _attempts = [];
    public bool Busy { get { lock (_gate) return _current != null; } }
    private static readonly TimeSpan Timeout = TimeSpan.FromMinutes(2);
    public event Action<TransferStatus>? Progress;

    public void Map(IEndpointRouteBuilder app)
    {
        var routes = app.MapGroup("/api/localsend/v2");
        routes.MapPost("/prepare-upload", (Delegate)PrepareAsync);
        routes.MapPost("/upload", UploadAsync);
        routes.MapPost("/cancel", CancelRemote);
    }

    private async Task<IResult> PrepareAsync(HttpContext context)
    {
        if (context.Connection.RemoteIpAddress is not { } ip) return Results.BadRequest();
        var limit = context.Features.Get<IHttpMaxRequestBodySizeFeature>();
        if (limit != null) limit.MaxRequestBodySize = 2 * 1024 * 1024;
        if (pinHash != null)
        {
            var pin = context.Request.Query["pin"].ToString();
            if (pin.Length == 0) return Results.Unauthorized();
            lock (_attempts)
            {
                var now = Environment.TickCount64;
                foreach (var key in _attempts.Where(p => p.Value.Until <= now).Select(p => p.Key).ToArray())
                    _attempts.Remove(key);
                if (!_attempts.TryGetValue(ip, out var entry)) entry = (now + 60000, 0);
                if (entry.Attempts >= 5) return Results.StatusCode(429);
                _attempts[ip] = (entry.Until, entry.Attempts + 1);
            }
            if (!AppSettings.MatchesPin(pin, pinHash)) return Results.Unauthorized();
            lock (_attempts) _attempts.Remove(ip);
        }
        Preparation? request;
        try
        {
            request = await JsonSerializer.DeserializeAsync<Preparation>(context.Request.Body,
                JsonSerializerOptions.Web, context.RequestAborted);
        }
        catch (JsonException) { return Results.BadRequest(); }
        if (request?.Files is not { Count: > 0 and <= 1000 } files ||
            request.Info?.Alias is not { Length: > 0 and <= 128 } alias || alias.Any(char.IsControl) ||
            request.Info.Version?.StartsWith("2.", StringComparison.Ordinal) != true)
            return Results.BadRequest();
        long total = 0;
        foreach (var (id, file) in files)
        {
            if (file == null || !file.IsValid(id) || file.Size > long.MaxValue - total)
                return Results.BadRequest();
            total += file.Size;
        }

        Session session;
        CancellationToken stop;
        lock (_gate)
        {
            if (_current != null) return Results.Conflict();
            session = new Session(new(alias, ip, files.Values.ToArray(), total));
            stop = session.Stop.Token;
            _current = session;
        }

        using var prompt = CancellationTokenSource.CreateLinkedTokenSource(context.RequestAborted, stop);
        prompt.CancelAfter(Timeout);
        try
        {
            if (!await confirm(session.Offer, prompt.Token) || prompt.IsCancellationRequested)
                return Results.StatusCode(403);
            lock (_gate)
            {
                if (_current != session) return Results.StatusCode(403);
                if (session.Offer.Message is { } text)
                {
                    Finish(session, $"Received text from {alias}.", text);
                    return Results.NoContent();
                }
                session.Accepted = true;
                session.Stop.Token.Register(() => Finish(session, "Transfer timed out."));
                session.Stop.CancelAfter(Timeout);
                Report(session);
                return Results.Ok(new { sessionId = session.Id, files = session.Tokens });
            }
        }
        catch (OperationCanceledException) { return Results.StatusCode(403); }
        finally
        {
            if (!session.Accepted) Finish(session, "Transfer declined.");
        }
    }

    private async Task<IResult> UploadAsync(HttpContext context, string sessionId, string fileId, string token)
    {
        Session session;
        IncomingFile file;
        CancellationTokenSource upload;
        lock (_gate)
        {
            if (_current is not { Accepted: true } active || sessionId != active.Id ||
                !active.Offer.Address.Equals(context.Connection.RemoteIpAddress) ||
                !active.Tokens.TryGetValue(fileId, out var expected) || token != expected)
                return Results.StatusCode(403);
            if (!active.Pending.Remove(fileId, out var pending)) return Results.Conflict();
            session = active;
            file = pending;
            upload = CancellationTokenSource.CreateLinkedTokenSource(context.RequestAborted, session.Stop.Token);
        }

        string? temporary = null;
        try
        {
            if (context.Request.ContentLength is long length && length != file.Size)
                throw new InvalidDataException();
            var limit = context.Features.Get<IHttpMaxRequestBodySizeFeature>();
            if (limit != null)
            {
                // Kestrel counts HTTP/1.1 chunk framing. A one-byte chunk uses six
                // wire bytes ("1\r\nx\r\n"). CopyAsync enforces the exact decoded size.
                const long extra = 16384;
                limit.MaxRequestBodySize = context.Request.Headers.TransferEncoding.Count == 0
                    ? file.Size
                    : Math.Min(file.Size, (long.MaxValue - extra) / 6) * 6 + extra;
            }
            Directory.CreateDirectory(folder);
            var path = Path.Combine(folder, $".{Guid.NewGuid():N}.part");
            await using (var output = new FileStream(path, FileMode.CreateNew, FileAccess.Write,
                FileShare.None, 65536, FileOptions.Asynchronous | FileOptions.SequentialScan))
            {
                temporary = path;
                if (!await file.CopyAsync(context.Request.Body, output, n => Advance(session, n), upload.Token))
                {
                    Finish(session, "Checksum mismatch. The file was discarded.");
                    return Results.UnprocessableEntity();
                }
            }
            lock (_gate)
            {
                upload.Token.ThrowIfCancellationRequested();
                if (_current != session) return Results.StatusCode(403);
                var name = file.Publish(temporary, folder);
                temporary = null;
                if (++session.Completed == session.Offer.Files.Length)
                    Finish(session, session.Completed == 1 ? $"Saved {name}" : $"Saved {session.Completed} files");
                else Report(session);
            }
            return Results.Ok();
        }
        catch (OperationCanceledException)
        {
            Finish(session, "Transfer interrupted.");
            return Results.StatusCode(403);
        }
        catch (Exception ex) when (ex is InvalidDataException or BadHttpRequestException)
        {
            Finish(session, "The file size did not match the offer.");
            return Results.BadRequest();
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            Finish(session, "Transfer failed. Check the connection, folder permissions and available space.");
            return Results.StatusCode(500);
        }
        finally
        {
            upload.Dispose();
            if (temporary != null)
            {
                try { File.Delete(temporary); }
                catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
                {
                    Progress?.Invoke(new($"Could not remove incomplete file {Path.GetFileName(temporary)}.",
                        session.Bytes, session.Offer.Total, false));
                }
            }
        }
    }

    private void Advance(Session session, int count)
    {
        lock (_gate)
        {
            if (_current != session) return;
            session.Bytes += count;
            if (Environment.TickCount64 - session.LastUpdate < 100) return;
            session.LastUpdate = Environment.TickCount64;
            session.Stop.CancelAfter(Timeout);
            Report(session);
        }
    }

    private void Report(Session session) => Progress?.Invoke(new(
        $"Receiving from {session.Offer.Alias} · {session.Completed} of {session.Offer.Files.Length} saved",
        session.Bytes, session.Offer.Total, true));

    private IResult CancelRemote(HttpContext context, string sessionId)
    {
        lock (_gate)
        {
            if (_current is not { } session || session.Id != sessionId ||
                !session.Offer.Address.Equals(context.Connection.RemoteIpAddress)) return Results.StatusCode(403);
            Finish(session, "Sender cancelled the transfer.");
            return Results.Ok();
        }
    }

    public void Cancel()
    {
        lock (_gate)
            if (_current != null) Finish(_current, "Transfer cancelled.");
    }

    private void Finish(Session session, string message, string? text = null)
    {
        lock (_gate)
        {
            if (_current != session) return;
            _current = null;
            session.Stop.Cancel();
            session.Stop.Dispose();
            Progress?.Invoke(new(message, session.Bytes, session.Offer.Total, false, text));
        }
    }
}
