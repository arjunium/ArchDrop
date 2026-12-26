using System.Net;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Text.Json;
using ArchDrop.Core.Discovery;
using Xunit;

namespace ArchDrop.Core.Tests;

public class DiscoveryTests
{
    [Fact]
    public void OnlyMulticastMessagesIncludeAnnounce()
    {
        var device = Device.Desktop(new string('A', 64));
        var body = JsonSerializer.SerializeToElement(device, JsonSerializerOptions.Web);
        Assert.False(body.TryGetProperty("announce", out _));
        Assert.Equal(53317, body.GetProperty("port").GetInt32());
        Assert.Equal("https", body.GetProperty("protocol").GetString());
        var announcement = JsonSerializer.SerializeToElement(device with { Announce = true },
            JsonSerializerOptions.Web);
        Assert.True(announcement.GetProperty("announce").GetBoolean());
    }

    internal static X509Certificate2 TestIdentity()
    {
        using var key = RSA.Create(2048);
        var request = new CertificateRequest("CN=Test", key, HashAlgorithmName.SHA256,
            RSASignaturePadding.Pkcs1);
        using var generated = request.CreateSelfSigned(DateTimeOffset.UtcNow.AddMinutes(-1),
            DateTimeOffset.UtcNow.AddHours(1));
        // Windows Schannel needs a key container for the duration of the TLS test.
        return X509CertificateLoader.LoadPkcs12(generated.Export(X509ContentType.Pfx), null);
    }

    [Fact]
    public async Task RegistrationRequiresAnAnnouncementAndMatchingCertificate()
    {
        using var cert = TestIdentity();
        using var sender = TestIdentity();
        var desktop = Device.Desktop(cert.GetCertHashString(HashAlgorithmName.SHA256));
        var local = Device.Desktop(sender.GetCertHashString(HashAlgorithmName.SHA256));
        var received = new List<Device>();
        await using var server = Registration.CreateServer(desktop with { Port = 0 }, cert,
            (_, device) => received.Add(device), IPAddress.Loopback);
        await server.StartAsync();
        var announcement = desktop with { Announce = true, Port = new Uri(server.Urls.Single()).Port };
        async Task<bool> Respond(Device target) =>
            await Registration.ReplyAsync(sender, IPAddress.Loopback, target, CancellationToken.None);

        Assert.False(await Respond(announcement with { Announce = false }));
        Assert.False(await Respond(announcement with { Fingerprint = local.Fingerprint }));
        Assert.False(await Respond(announcement with { Fingerprint = new string('C', 64) }));
        Assert.Empty(received);
        Assert.True(await Respond(announcement));
        Assert.Equal(local, Assert.Single(received));
        await server.StopAsync();
    }
}
