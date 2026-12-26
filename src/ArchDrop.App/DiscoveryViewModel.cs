using System.Collections.ObjectModel;
using CommunityToolkit.Mvvm.ComponentModel;
using Microsoft.UI.Xaml;
using ArchDrop.Core.Transfers;
using ArchDrop.Core.Discovery;
using System.Net;

namespace ArchDrop.App;

public sealed record NearbyDevice(Device Peer, IPAddress Ip, DiscoveryViewModel Owner)
{
    public string Alias => Peer.Alias;
    public string Address => Ip.ToString();
    public string Icon => Peer.DeviceType == "mobile" ? "\uE8EA" : "\uE7F8";
    public override string ToString() => $"{Alias} ({Address})";
}

public partial class DiscoveryViewModel : ObservableObject
{
    [ObservableProperty]
    public partial string Status { get; set; } = "Starting discovery…";

    [ObservableProperty]
    [NotifyPropertyChangedFor(nameof(Online))]
    public partial bool Ready { get; set; }

    public Visibility Online => Ready ? Visibility.Visible : Visibility.Collapsed;

    [ObservableProperty]
    [NotifyPropertyChangedFor(nameof(CanSend))]
    [NotifyPropertyChangedFor(nameof(ClearVisibility))]
    [NotifyPropertyChangedFor(nameof(ChooseVisibility))]
    [NotifyPropertyChangedFor(nameof(SendVisibility))]
    public partial bool Sending { get; set; }

    [ObservableProperty]
    [NotifyPropertyChangedFor(nameof(CanSend))]
    [NotifyPropertyChangedFor(nameof(ClearVisibility))]
    [NotifyPropertyChangedFor(nameof(Selection))]
    public partial string? Message { get; set; }

    [ObservableProperty]
    [NotifyPropertyChangedFor(nameof(CanSend))]
    [NotifyPropertyChangedFor(nameof(ClearVisibility))]
    [NotifyPropertyChangedFor(nameof(Selection))]
    public partial string[] Paths { get; set; } = [];

    public bool CanSend => !Sending && (Paths.Length != 0 || Message != null);
    public Visibility ClearVisibility => CanSend ? Visibility.Visible : Visibility.Collapsed;
    public Visibility ChooseVisibility => Sending ? Visibility.Collapsed : Visibility.Visible;
    public Visibility SendVisibility => Sending ? Visibility.Visible : Visibility.Collapsed;
    public string Selection => Message != null ? $"Text · {Message.Length:N0} characters" : Paths.Length switch
    {
        0 => "Drop files here",
        1 => Path.GetFileName(Paths[0]),
        _ => $"{Paths.Length} files selected"
    };

    public const string SendHint = "Share files or text with a nearby device.";
    [ObservableProperty]
    public partial string SendMessage { get; set; } = SendHint;

    [ObservableProperty]
    public partial double SendPercent { get; set; }

    public void UpdateSend(TransferStatus status)
    {
        SendPercent = status.Total == 0 ? 0 : 100d * status.Bytes / status.Total;
        SendMessage = status.Total == 0 ? status.Message : $"{status.Message} · {SendPercent:0}%";
    }

    [ObservableProperty]
    public partial string TransferMessage { get; set; } = "Incoming files require your approval.";

    [ObservableProperty]
    public partial double Percent { get; set; }

    [ObservableProperty]
    public partial Visibility Transferring { get; set; } = Visibility.Collapsed;

    [ObservableProperty]
    public partial Visibility ShowFolder { get; set; } = Visibility.Collapsed;

    [ObservableProperty]
    [NotifyPropertyChangedFor(nameof(TextVisibility))]
    public partial string? ReceivedText { get; set; }

    public Visibility TextVisibility => ReceivedText == null ? Visibility.Collapsed : Visibility.Visible;

    public void UpdateTransfer(TransferStatus status, string folder)
    {
        Percent = status.Total == 0 ? 0 : 100d * status.Bytes / status.Total;
        TransferMessage = status.Active ? $"{status.Message} · {Percent:0}%" : status.Message;
        Transferring = status.Active ? Visibility.Visible : Visibility.Collapsed;
        if (status.ReceivedText != null) ReceivedText = status.ReceivedText;
        ShowFolder = !status.Active && Directory.Exists(folder) ? Visibility.Visible : Visibility.Collapsed;
    }

    public ObservableCollection<NearbyDevice> Devices { get; } = [];
    public Visibility Empty => Devices.Count == 0 ? Visibility.Visible : Visibility.Collapsed;

    public DiscoveryViewModel() =>
        Devices.CollectionChanged += (_, _) =>
        {
            OnPropertyChanged(nameof(Empty));
            OnPropertyChanged(nameof(DeviceCount));
        };

    public string DeviceCount => Devices.Count.ToString();

    public void Show(Device peer, IPAddress address)
    {
        var previous = Devices.FirstOrDefault(d => d.Ip.Equals(address));
        if (previous == null) Devices.Add(new(peer, address, this));
        else if (previous.Peer != peer) Devices[Devices.IndexOf(previous)] = new(peer, address, this);
    }
}
