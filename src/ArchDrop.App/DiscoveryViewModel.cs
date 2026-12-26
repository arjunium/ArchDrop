using System.Collections.ObjectModel;
using CommunityToolkit.Mvvm.ComponentModel;
using Microsoft.UI.Xaml;
using ArchDrop.Core.Transfers;

namespace ArchDrop.App;

public sealed record NearbyDevice(string Alias, string Address);

public partial class DiscoveryViewModel : ObservableObject
{
    [ObservableProperty]
    public partial string Status { get; set; } = "Starting discovery…";

    [ObservableProperty]
    public partial bool Ready { get; set; }

    [ObservableProperty]
    public partial string TransferMessage { get; set; } = "Incoming files require your approval.";

    [ObservableProperty]
    public partial double Percent { get; set; }

    [ObservableProperty]
    public partial Visibility Transferring { get; set; } = Visibility.Collapsed;

    [ObservableProperty]
    public partial Visibility ShowFolder { get; set; } = Visibility.Collapsed;

    public void UpdateTransfer(TransferStatus status, string folder)
    {
        Percent = status.Total == 0 ? 0 : 100d * status.Bytes / status.Total;
        TransferMessage = status.Active ? $"{status.Message} · {Percent:0}%" : status.Message;
        Transferring = status.Active ? Visibility.Visible : Visibility.Collapsed;
        ShowFolder = !status.Active && Directory.Exists(folder) ? Visibility.Visible : Visibility.Collapsed;
    }

    public ObservableCollection<NearbyDevice> Devices { get; } = [];
    public Visibility Empty => Devices.Count == 0 ? Visibility.Visible : Visibility.Collapsed;

    public DiscoveryViewModel() =>
        Devices.CollectionChanged += (_, _) => OnPropertyChanged(nameof(Empty));

    public void Show(string alias, string address)
    {
        var previous = Devices.FirstOrDefault(d => d.Address == address);
        if (previous == null) Devices.Add(new(alias, address));
        else if (previous.Alias != alias) Devices[Devices.IndexOf(previous)] = new(alias, address);
    }
}
