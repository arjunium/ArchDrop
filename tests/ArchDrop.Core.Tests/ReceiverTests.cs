using System.Net;
using System.Net.Http.Json;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using ArchDrop.Core.Discovery;
using ArchDrop.Core.Transfers;
using Microsoft.AspNetCore.Builder;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Server.Kestrel.Https;
using Microsoft.Extensions.Logging;
using Xunit;

namespace ArchDrop.Core.Tests;

public sealed class ReceiverTests : IAsyncLifetime
{
    private const string Api = "/api/localsend/v2/";
    private readonly string _folder = Path.Combine(Path.GetTempPath(), "ArchDrop-tests-" + Guid.NewGuid());
    private readonly Device _phone = new("Phone", "2.0", new string('A', 64), 53317, "https");
    private readonly X509Certificate2 _cert;
    private readonly HttpClient _client;
    private readonly Receiver _receiver;
    private readonly WebApplication _server;
    private bool _accept = true;
    private int _prompts;
    private record Reply(string SessionId, Dictionary<string, string> Files)
    {
        public string Route(string id) => $"{Api}upload?sessionId={SessionId}&fileId={id}&token={Files[id]}";
    }

    public ReceiverTests()
    {
        _cert = DiscoveryTests.TestIdentity();
        var fingerprint = _cert.GetCertHashString(HashAlgorithmName.SHA256);
        _server = Registration.CreateServer(Device.Desktop(fingerprint) with { Port = 0 },
            _cert, (_, _) => { }, IPAddress.Loopback);
        _receiver = new Receiver(_folder, (_, _) =>
        {
            _prompts++;
            return Task.FromResult(_accept);
        });
        _server.Use(async (context, next) =>
        {
            var actual = context.Connection.RemoteIpAddress;
            try
            {
                if (context.Request.Headers.ContainsKey("Test-Other-Sender"))
                    context.Connection.RemoteIpAddress = IPAddress.Parse("192.0.2.7");
                await next();
            }
            finally { context.Connection.RemoteIpAddress = actual; }
        });
        _receiver.Map(_server);
        _client = new HttpClient(new HttpClientHandler
        {
            ServerCertificateCustomValidationCallback = (_, cert, _, _) =>
                cert?.GetCertHashString(HashAlgorithmName.SHA256) == fingerprint
        });
    }

    public async Task InitializeAsync()
    {
        await _server.StartAsync();
        _client.BaseAddress = new Uri(_server.Urls.Single());
    }

    public async Task DisposeAsync()
    {
        _receiver.Cancel();
        _client.Dispose();
        await _server.DisposeAsync();
        _cert.Dispose();
        if (Directory.Exists(_folder)) Directory.Delete(_folder, recursive: true);
    }

    private Task<HttpResponseMessage> Prepare(params IncomingFile[] files) =>
        _client.PostAsJsonAsync(Api + "prepare-upload", new { info = _phone, files = files.ToDictionary(f => f.Id) });

    private async Task<Reply> Accept(params IncomingFile[] files)
    {
        using var response = await Prepare(files);
        response.EnsureSuccessStatusCode();
        return (await response.Content.ReadFromJsonAsync<Reply>())!;
    }

    private Device Target => Device.Desktop(_cert.GetCertHashString(HashAlgorithmName.SHA256))
        with { Port = _client.BaseAddress!.Port };

    private sealed class InlineProgress(Action<TransferStatus> notify) : IProgress<TransferStatus>
    {
        public void Report(TransferStatus value) => notify(value);
    }

    [Fact]
    public async Task SenderStreamsSelectedFilesOverPinnedHttps()
    {
        var source = Directory.CreateDirectory(Path.Combine(_folder, "source"));
        var photo = Path.Combine(source.FullName, "test photo.jpg");
        var empty = Path.Combine(source.FullName, "empty.txt");
        var data = RandomNumberGenerator.GetBytes(540160);
        await File.WriteAllBytesAsync(photo, data);
        await File.WriteAllBytesAsync(empty, []);
        var updates = new List<TransferStatus>();
        using var identity = DiscoveryTests.TestIdentity();
        var count = await new Sender(identity).SendAsync(IPAddress.Loopback, Target, [photo, empty],
            new InlineProgress(updates.Add), CancellationToken.None);
        Assert.Equal(2, count);
        Assert.Equal(1, _prompts);
        Assert.Equal(data, await File.ReadAllBytesAsync(Path.Combine(_folder, "test photo.jpg")));
        Assert.Empty(await File.ReadAllBytesAsync(Path.Combine(_folder, "empty.txt")));
        Assert.Contains(updates, status => status.Bytes == data.Length && status.Total == data.Length);
    }

    [Fact]
    public async Task SenderStopsOnWrongCertificateOrRejectedOffer()
    {
        var path = Path.Combine(Directory.CreateDirectory(_folder).FullName, "test.txt");
        await File.WriteAllTextAsync(path, "private");
        using var identity = DiscoveryTests.TestIdentity();
        var sender = new Sender(identity);
        var progress = new Progress<TransferStatus>();
        var wrong = Target with { Fingerprint = new string('C', 64) };
        await Assert.ThrowsAsync<HttpRequestException>(() => sender.SendAsync(IPAddress.Loopback,
            wrong, [path], progress, CancellationToken.None));
        Assert.Equal(0, _prompts);
        _accept = false;
        var rejection = await Assert.ThrowsAsync<HttpRequestException>(() => sender.SendAsync(
            IPAddress.Loopback, Target, [path], progress, CancellationToken.None));
        Assert.Equal(HttpStatusCode.Forbidden, rejection.StatusCode);
        Assert.Single(Directory.GetFiles(_folder));
    }

    [Fact]
    public async Task SenderCancellationReleasesApprovedSession()
    {
        var path = Path.Combine(Directory.CreateDirectory(_folder).FullName, "test.txt");
        await File.WriteAllTextAsync(path, "test");
        using var cancel = new CancellationTokenSource();
        var progress = new InlineProgress(status =>
        {
            if (status.Total > 0) cancel.Cancel();
        });
        using var identity = DiscoveryTests.TestIdentity();
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => new Sender(identity).SendAsync(
            IPAddress.Loopback, Target, [path], progress, cancel.Token));
        Assert.Single(Directory.GetFiles(_folder));
        await Accept(new IncomingFile("a", "another.txt", 1));
    }

    [Fact]
    public async Task RegistrationAndUploadsPresentTheAnnouncedClientCertificate()
    {
        using var identity = DiscoveryTests.TestIdentity();
        var expected = identity.GetCertHashString(HashAlgorithmName.SHA256);
        var builder = WebApplication.CreateSlimBuilder();
        builder.WebHost.ConfigureKestrel(options => options.Listen(IPAddress.Loopback, 0, endpoint =>
            endpoint.UseHttps(https =>
            {
                https.ServerCertificate = _cert;
                https.ClientCertificateMode = ClientCertificateMode.RequireCertificate;
                https.ClientCertificateValidation = (cert, _, _) =>
                    cert.GetCertHashString(HashAlgorithmName.SHA256) == expected;
            })));
        await using var phone = builder.Build();
        phone.MapPost(Api + "register", (Device device) => device.Fingerprint == expected
            ? Microsoft.AspNetCore.Http.Results.Ok() : Microsoft.AspNetCore.Http.Results.BadRequest());
        _receiver.Map(phone);
        await phone.StartAsync();
        var target = Target with { Port = new Uri(phone.Urls.Single()).Port, Announce = true };
        Assert.True(await Registration.ReplyAsync(identity, IPAddress.Loopback, target, CancellationToken.None));
        var path = Path.Combine(Directory.CreateDirectory(_folder).FullName, "client.txt");
        await File.WriteAllTextAsync(path, "test");
        Assert.Equal(1, await new Sender(identity).SendAsync(IPAddress.Loopback, target, [path],
            new Progress<TransferStatus>(), CancellationToken.None));
        Assert.Equal("test", await File.ReadAllTextAsync(Path.Combine(_folder, "client (1).txt")));
        await phone.StopAsync();
    }

    [Fact]
    public async Task PinnedTextTransferRequiresPinAndConsentAndWritesNothing()
    {
        using var identity = DiscoveryTests.TestIdentity();
        var sender = new Sender(identity, new AppSettings(_folder, "Studio", 53000));
        var builder = WebApplication.CreateSlimBuilder();
        builder.Logging.ClearProviders();
        builder.WebHost.ConfigureKestrel(options => options.Listen(IPAddress.Loopback, 0,
            endpoint => endpoint.UseHttps(_cert)));
        await using var phone = builder.Build();
        var prompts = new List<Offer>();
        var receiver = new Receiver(_folder, (offer, _) =>
        {
            prompts.Add(offer);
            return Task.FromResult(_accept);
        }, AppSettings.HashPin("012345"));
        string? received = null;
        receiver.Progress += status => received = status.ReceivedText;
        receiver.Map(phone);
        await phone.StartAsync();
        var target = Target with { Port = new Uri(phone.Urls.Single()).Port };
        const string message = "Café ☕\nこんにちは";
        Task<int> Send(string? pin) => sender.SendAsync(IPAddress.Loopback, target, [],
            new Progress<TransferStatus>(), CancellationToken.None, pin, message);
        async Task Expect(string? pin, HttpStatusCode status)
        {
            var ex = await Assert.ThrowsAsync<HttpRequestException>(() => Send(pin));
            Assert.Equal(status, ex.StatusCode);
        }
        await Expect(null, HttpStatusCode.Unauthorized);
        await Expect("111111", HttpStatusCode.Unauthorized);
        Assert.Empty(prompts);
        _accept = false;
        await Expect("012345", HttpStatusCode.Forbidden);
        Assert.Null(received);
        _accept = true;
        Assert.Equal(1, await Send("012345"));
        Assert.Equal(message, received);
        Assert.Equal(2, prompts.Count);
        Assert.Equal(message, prompts.Last().Message);
        Assert.Equal("Studio", prompts.Last().Alias);
        for (var i = 0; i < 5; i++) await Expect("123456", HttpStatusCode.Unauthorized);
        await Expect("012345", HttpStatusCode.TooManyRequests);
        Assert.Equal(2, prompts.Count);
        Assert.False(Directory.Exists(_folder));
        await phone.StopAsync();
    }

    [Fact]
    public async Task TextLimitUsesUtf8BytesBeforeConnecting()
    {
        using var identity = DiscoveryTests.TestIdentity();
        await Assert.ThrowsAsync<InvalidDataException>(() => new Sender(identity).SendAsync(
            IPAddress.Loopback, Target, [], new Progress<TransferStatus>(), CancellationToken.None,
            text: new string('é', 9000)));
        Assert.Equal(0, _prompts);
    }

    [Fact]
    public async Task InvalidNamesAreRejectedBeforePrompting()
    {
        foreach (var name in new[] { @"..\bad", "../bad", @"C:\bad", "/root", @"\\host\share",
            "file:stream", "CON.txt", "com¹.log", "lpt2 .txt", "NUL", "file.", "dir/file", "a\u202Etxt" })
            Assert.Equal(HttpStatusCode.BadRequest, (await Prepare(new IncomingFile("a", name, 1))).StatusCode);
        Assert.Equal(0, _prompts);
        Assert.False(Directory.Exists(_folder));
    }

    [Fact]
    public async Task RejectionAndCancellationSaveNothing()
    {
        var file = new IncomingFile("a", "photo.jpg", 3);
        _accept = false;
        Assert.Equal(HttpStatusCode.Forbidden, (await Prepare(file)).StatusCode);
        _accept = true;
        var reply = await Accept(file);
        Assert.Equal(HttpStatusCode.Conflict, (await Prepare(file)).StatusCode);
        Assert.Equal(HttpStatusCode.Forbidden, (await _client.PostAsync(Api + "cancel?sessionId=bad", null)).StatusCode);
        Assert.Equal(HttpStatusCode.OK, (await _client.PostAsync(Api + "cancel?sessionId=" + reply.SessionId, null)).StatusCode);
        Assert.Equal(HttpStatusCode.Forbidden, (await _client.PostAsync(reply.Route("a"), new StringContent("abc"))).StatusCode);
        Assert.False(Directory.Exists(_folder));
    }

    [Fact]
    public async Task ParallelUploadsRequireTheirOwnTokensAndNeverOverwrite()
    {
        var data = RandomNumberGenerator.GetBytes(200000);
        var hash = Convert.ToHexString(SHA256.HashData(data));
        var reply = await Accept(new IncomingFile("a", "photo.jpg", data.Length, hash),
            new IncomingFile("b", "photo.jpg", 0));
        Assert.False(Directory.Exists(_folder));
        var route = reply.Route("a");
        foreach (var bad in new[] { route.Replace(reply.SessionId, "bad"), route.Replace(reply.Files["a"], reply.Files["b"]) })
            Assert.Equal(HttpStatusCode.Forbidden, (await _client.PostAsync(bad, null)).StatusCode);
        using var wrongSender = new HttpRequestMessage(HttpMethod.Post, route);
        wrongSender.Headers.Add("Test-Other-Sender", "true");
        Assert.Equal(HttpStatusCode.Forbidden, (await _client.SendAsync(wrongSender)).StatusCode);
        Directory.CreateDirectory(_folder);
        var original = Path.Combine(_folder, "photo.jpg");
        await File.WriteAllTextAsync(original, "original");
        var results = await Task.WhenAll(_client.PostAsync(route, new ByteArrayContent(data)),
            _client.PostAsync(reply.Route("b"), new ByteArrayContent([])));
        Assert.All(results, response => Assert.Equal(HttpStatusCode.OK, response.StatusCode));
        Assert.Equal("original", await File.ReadAllTextAsync(original));
        var saved = Directory.GetFiles(_folder, "photo (*).jpg").Select(File.ReadAllBytes).OrderBy(b => b.Length).ToArray();
        Assert.Equal(2, saved.Length);
        Assert.Empty(saved[0]);
        Assert.Equal(data, saved[1]);
        Assert.Equal(HttpStatusCode.Forbidden, (await _client.PostAsync(route, null)).StatusCode);
    }

    [Fact]
    public async Task ChunkedUploadCountsOnlyFileBytes()
    {
        var data = RandomNumberGenerator.GetBytes(540160);
        var file = new IncomingFile("a", "screenshot.png", data.Length,
            Convert.ToHexString(SHA256.HashData(data)));
        var reply = await Accept(file);
        using var request = new HttpRequestMessage(HttpMethod.Post, reply.Route("a"))
        {
            Version = HttpVersion.Version11,
            Content = new StreamContent(new MemoryStream(data), 16384)
        };
        request.Headers.TransferEncodingChunked = true;
        using var response = await _client.SendAsync(request);
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        Assert.Equal(data, await File.ReadAllBytesAsync(Path.Combine(_folder, file.FileName)));
    }

    [Theory]
    [InlineData(2)]
    [InlineData(4)]
    public async Task ChunkedUploadRejectsWrongPayloadLength(int length)
    {
        var reply = await Accept(new IncomingFile("a", "size.bin", 3));
        using var request = new HttpRequestMessage(HttpMethod.Post, reply.Route("a"))
        {
            Content = new ByteArrayContent(new byte[length])
        };
        request.Headers.TransferEncodingChunked = true;
        using var response = await _client.SendAsync(request);
        Assert.Equal(HttpStatusCode.BadRequest, response.StatusCode);
        Assert.Empty(Directory.GetFiles(_folder));
    }

    [Fact]
    public async Task CorruptAndIncompleteUploadsLeaveNoFiles()
    {
        var file = new IncomingFile("a", "bad.bin", 3, new string('0', 64));
        var reply = await Accept(file);
        Assert.Equal(HttpStatusCode.UnprocessableEntity,
            (await _client.PostAsync(reply.Route("a"), new StringContent("abc"))).StatusCode);
        reply = await Accept(file);
        Assert.Equal(HttpStatusCode.BadRequest,
            (await _client.PostAsync(reply.Route("a"), new StringContent("ab"))).StatusCode);
        Assert.Empty(Directory.GetFiles(_folder));
    }

    [Fact]
    public async Task LocalCancellationDuringStreamingDiscardsPartialFile()
    {
        var reply = await Accept(new IncomingFile("a", "large.bin", 400000));
        _receiver.Progress += status =>
        {
            if (status.Active && status.Bytes > 0) _receiver.Cancel();
        };
        using var response = await _client.PostAsync(reply.Route("a"), new ByteArrayContent(new byte[400000]));
        Assert.Equal(HttpStatusCode.Forbidden, response.StatusCode);
        Assert.Empty(Directory.GetFiles(_folder));
    }
}
