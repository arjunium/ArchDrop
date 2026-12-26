using ArchDrop.Core.Discovery;
using Microsoft.UI.Xaml;

namespace ArchDrop.App;

public sealed partial class MainWindow : Window
{
    private DiscoveryService? _service;
    public DiscoveryViewModel Model { get; } = new();

    public MainWindow()
    {
        InitializeComponent();
        AppWindow.Resize(new Windows.Graphics.SizeInt32(760, 560));
        ((FrameworkElement)Content).Loaded += Start;
        Closed += async (_, _) =>
        {
            if (_service != null) await _service.DisposeAsync();
        };
    }

    private async void Start(object sender, RoutedEventArgs args)
    {
        ((FrameworkElement)Content).Loaded -= Start;
        var queue = DispatcherQueue;
        try
        {
            _service = new DiscoveryService();
            _service.Found += (ip, peer) => queue.TryEnqueue(() => Model.Show(peer.Alias, ip.ToString()));
            _service.Error += message => queue.TryEnqueue(() => Model.Status = message);
            var addresses = await _service.StartAsync();
            Model.Status = $"Discoverable as ArchDrop  ·  {addresses}";
            Model.Ready = true;
        }
        catch (Exception ex)
        {
            Model.Status = $"Discovery unavailable: {ex.Message}";
        }
    }

    private void Refresh(object sender, RoutedEventArgs args)
    {
        Model.Devices.Clear();
        _service?.Announce();
    }
}
