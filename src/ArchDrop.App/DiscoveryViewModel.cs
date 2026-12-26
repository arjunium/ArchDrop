using System.Collections.ObjectModel;
using CommunityToolkit.Mvvm.ComponentModel;
using Microsoft.UI.Xaml;

namespace ArchDrop.App;

public sealed record NearbyDevice(string Alias, string Address);

public partial class DiscoveryViewModel : ObservableObject
{
    [ObservableProperty]
    public partial string Status { get; set; } = "Starting discovery…";

    [ObservableProperty]
    public partial bool Ready { get; set; }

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
