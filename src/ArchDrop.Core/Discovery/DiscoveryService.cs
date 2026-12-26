using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Text.Json;
using Microsoft.AspNetCore.Builder;
using ArchDrop.Core.Transfers;

namespace ArchDrop.Core.Discovery;

public sealed class DiscoveryService : IAsyncDisposable
{
    private static readonly IPAddress Group = IPAddress.Parse("224.0.0.167");
    private readonly CancellationTokenSource _stop = new();
    private readonly UdpClient _udp = new(AddressFamily.InterNetwork);
    private readonly List<IPAddress> _interfaces = [];
    private readonly object _sendLock = new();
    private readonly X509Certificate2 _certificate = Identity.Load();
    private readonly Device _local;
    private readonly AppSettings? _settings;
    private readonly WebApplication _server;
    private Task? _listener;

    public event Action<IPAddress, Device>? Found;
    public event Action<string>? Error;
    public Sender Sender { get; }

    public DiscoveryService(Receiver receiver, AppSettings? settings = null)
    {
        _settings = settings;
        _local = Device.Desktop(_certificate.GetCertHashString(HashAlgorithmName.SHA256), settings);
        Sender = new Sender(_certificate, settings);
        _server = Registration.CreateServer(_local, _certificate,
            (ip, peer) => Found?.Invoke(ip, peer), IPAddress.Any);
        receiver.Map(_server);
    }

    public async Task<string> StartAsync()
    {
        await _server.StartAsync(_stop.Token);
        _udp.Client.SetSocketOption(SocketOptionLevel.Socket, SocketOptionName.ReuseAddress, true);
        _udp.Client.Bind(new IPEndPoint(IPAddress.Any, _local.Port));
        foreach (var adapter in NetworkInterface.GetAllNetworkInterfaces())
        {
            if (adapter.OperationalStatus != OperationalStatus.Up || !adapter.SupportsMulticast ||
                adapter.NetworkInterfaceType == NetworkInterfaceType.Loopback ||
                !adapter.Supports(NetworkInterfaceComponent.IPv4)) continue;
            var ip = adapter.GetIPProperties().UnicastAddresses.FirstOrDefault(a =>
                a.Address.AddressFamily == AddressFamily.InterNetwork)?.Address;
            if (ip == null) continue;
            try
            {
                _udp.JoinMulticastGroup(Group, ip);
                _interfaces.Add(ip);
            }
            catch (SocketException) { /* Other adapters can still be usable. */ }
        }
        if (_interfaces.Count == 0)
            throw new InvalidOperationException("No multicast network available. Connect to Wi-Fi and reopen ArchDrop.");

        _listener = ListenAsync(_stop.Token);
        Announce();
        return string.Join("  ·  ", _interfaces);
    }

    public void Announce() => Send(true);

    public async Task<Device> FindAsync(IPAddress address, int port)
    {
        var bytes = address.GetAddressBytes();
        if (address.AddressFamily != AddressFamily.InterNetwork || _interfaces.Contains(address) ||
            !(bytes[0] == 10 || bytes[0] == 172 && bytes[1] is >= 16 and <= 31 ||
              bytes[0] == 192 && bytes[1] == 168 || bytes[0] == 169 && bytes[1] == 254))
            throw new ArgumentException("Enter another device’s private IPv4 address.");

        var reply = new TaskCompletionSource<Device>(TaskCreationOptions.RunContinuationsAsynchronously);
        void Match(IPAddress ip, Device peer)
        {
            if (address.Equals(ip) && peer.Port == port) reply.TrySetResult(peer);
        }
        Found += Match;
        try
        {
            var announcement = JsonSerializer.SerializeToUtf8Bytes(_local with { Announce = true },
                JsonSerializerOptions.Web);
            lock (_sendLock) _udp.Send(announcement, new IPEndPoint(address, port));
            return await reply.Task.WaitAsync(TimeSpan.FromSeconds(6), _stop.Token);
        }
        finally { Found -= Match; }
    }

    private void Send(bool announce)
    {
        var bytes = JsonSerializer.SerializeToUtf8Bytes(_local with { Announce = announce },
            JsonSerializerOptions.Web);
        lock (_sendLock)
        {
            var sent = false;
            foreach (var ip in _interfaces)
            {
                try
                {
                    _udp.Client.SetSocketOption(SocketOptionLevel.IP, SocketOptionName.MulticastInterface,
                        ip.GetAddressBytes());
                    _udp.Send(bytes, new IPEndPoint(Group, _local.Port));
                    sent = true;
                }
                catch (SocketException) { }
            }
            if (!sent) Error?.Invoke("Could not announce ArchDrop. Check your network connection.");
        }
    }

    private async Task ListenAsync(CancellationToken token)
    {
        try
        {
            while (!token.IsCancellationRequested)
            {
                var packet = await _udp.ReceiveAsync(token).ConfigureAwait(false);
                if (packet.Buffer.Length > 16384) continue;
                Device? peer;
                try { peer = JsonSerializer.Deserialize<Device>(packet.Buffer, JsonSerializerOptions.Web); }
                catch (JsonException) { continue; }
                if (peer == null || !peer.IsPeer(_local.Fingerprint)) continue;
                var address = packet.RemoteEndPoint.Address;
                Found?.Invoke(address, peer);
                if (peer.Announce == true &&
                    !await Registration.ReplyAsync(_certificate, address, peer, token, _settings).ConfigureAwait(false))
                    Send(false);
            }
        }
        catch (OperationCanceledException) when (token.IsCancellationRequested) { }
        catch (SocketException ex) { Error?.Invoke(ex.Message); }
    }

    public async ValueTask DisposeAsync()
    {
        await _stop.CancelAsync();
        if (_listener != null) await _listener;
        _udp.Dispose();
        await _server.StopAsync();
        await _server.DisposeAsync();
        _certificate.Dispose();
        _stop.Dispose();
    }
}
