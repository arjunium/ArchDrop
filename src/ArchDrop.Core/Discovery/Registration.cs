using System.Net;
using System.Net.Http.Json;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using Microsoft.AspNetCore.Builder;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Http;
using Microsoft.Extensions.Logging;

namespace ArchDrop.Core.Discovery;

public static class Registration
{
    private const string Route = "/api/localsend/v2/register";

    public static WebApplication CreateServer(Device local, X509Certificate2 certificate,
        Action<IPAddress, Device> found, IPAddress address)
    {
        var builder = WebApplication.CreateSlimBuilder();
        builder.Logging.ClearProviders();
        builder.WebHost.ConfigureKestrel(options =>
        {
            options.Limits.MaxRequestBodySize = 16384;
            options.Listen(address, local.Port, endpoint => endpoint.UseHttps(certificate));
        });
        var app = builder.Build();
        app.MapPost(Route, (HttpContext context, Device peer) =>
        {
            if (!peer.IsPeer(local.Fingerprint) || context.Connection.RemoteIpAddress is not { } ip)
                return Results.BadRequest();

            // A registration body is discovery metadata, never proof of the caller's identity.
            found(ip, peer);
            return Results.Ok(new { local.Alias, local.Version, local.DeviceModel,
                local.DeviceType, local.Fingerprint });
        });
        return app;
    }

    internal static HttpClient CreateClient(IPAddress address, Device peer, TimeSpan timeout,
        X509Certificate2 identity)
    {
        var handler = new HttpClientHandler
        {
            UseProxy = false,
            UseCookies = false,
            AllowAutoRedirect = false,
            ServerCertificateCustomValidationCallback = (_, cert, _, _) =>
                cert != null && peer.Fingerprint.Equals(cert.GetCertHashString(HashAlgorithmName.SHA256),
                    StringComparison.OrdinalIgnoreCase)
        };
        // LocalSend requests the same client certificate we announce and serve.
        handler.ClientCertificates.Add(identity);
        return new HttpClient(handler)
        {
            BaseAddress = new UriBuilder("https", address.ToString(), peer.Port).Uri,
            Timeout = timeout,
            MaxResponseContentBufferSize = 2 * 1024 * 1024
        };
    }

    public static async Task<bool> ReplyAsync(X509Certificate2 identity, IPAddress address, Device peer,
        CancellationToken token, AppSettings? settings = null)
    {
        var local = Device.Desktop(identity.GetCertHashString(HashAlgorithmName.SHA256), settings);
        if (!peer.IsPeer(local.Fingerprint) || peer.Announce != true) return false;
        using var client = CreateClient(address, peer, TimeSpan.FromSeconds(3), identity);
        try
        {
            using var response = await client.PostAsJsonAsync(Route, local, token);
            return response.IsSuccessStatusCode;
        }
        catch (HttpRequestException) { return false; }
        catch (OperationCanceledException) when (!token.IsCancellationRequested) { return false; }
    }
}
