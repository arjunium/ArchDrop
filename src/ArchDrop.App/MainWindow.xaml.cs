using ArchDrop.Core.Discovery;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using ArchDrop.Core.Transfers;
using System.Runtime.InteropServices;
using System.Diagnostics;

namespace ArchDrop.App;

public sealed partial class MainWindow : Window
{
    private DiscoveryService? _service;
    private Receiver? _receiver;
    private string _folder = "";
    public DiscoveryViewModel Model { get; } = new();

    public MainWindow()
    {
        InitializeComponent();
        AppWindow.Resize(new Windows.Graphics.SizeInt32(760, 560));
        ((FrameworkElement)Content).Loaded += Start;
        Closed += async (_, _) =>
        {
            _receiver?.Cancel();
            if (_service != null) await _service.DisposeAsync();
        };
    }

    private async void Start(object sender, RoutedEventArgs args)
    {
        ((FrameworkElement)Content).Loaded -= Start;
        var queue = DispatcherQueue;
        try
        {
            var downloads = new Guid("374DE290-123F-4565-9164-39C4925E467B");
            Marshal.ThrowExceptionForHR(SHGetKnownFolderPath(in downloads, 0, IntPtr.Zero, out var path));
            _folder = Path.Combine(path, "ArchDrop");
            _receiver = new Receiver(_folder, (offer, token) => ConfirmAsync(queue, offer, token));
            _receiver.Progress += status => queue.TryEnqueue(() => Model.UpdateTransfer(status, _folder));
            _service = new DiscoveryService(_receiver);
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

    [DllImport("shell32.dll", ExactSpelling = true)]
    private static extern int SHGetKnownFolderPath(in Guid id, uint flags, IntPtr token,
        [MarshalAs(UnmanagedType.LPWStr)] out string path);

    private Task<bool> ConfirmAsync(Microsoft.UI.Dispatching.DispatcherQueue queue, Offer offer, CancellationToken token)
    {
        var result = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
        if (!queue.TryEnqueue(async () =>
        {
            try
            {
                if (token.IsCancellationRequested) return;
                var names = string.Join("\n", offer.Files.Select(f => $"{f.FileName}  ·  {f.Size:N0} bytes"));
                var dialog = new ContentDialog
                {
                    XamlRoot = Content.XamlRoot,
                    Title = $"Receive from {offer.Alias}?",
                    Content = new ScrollViewer
                    {
                        MaxHeight = 240,
                        Content = new TextBlock
                        {
                            TextWrapping = TextWrapping.Wrap,
                            Text = $"{offer.Address}  ·  {offer.Files.Length} file(s)  ·  {offer.Total:N0} bytes\n\n" +
                                $"Save to {_folder}\n\n{names}"
                        }
                    },
                    PrimaryButtonText = "Accept",
                    CloseButtonText = "Reject",
                    DefaultButton = ContentDialogButton.Close
                };
                using var registration = token.Register(() => queue.TryEnqueue(() => dialog.Hide()));
                result.TrySetResult(await dialog.ShowAsync() == ContentDialogResult.Primary);
            }
            catch (Exception ex) { Model.TransferMessage = $"Could not show request: {ex.Message}"; }
            finally { result.TrySetResult(false); }
        })) result.TrySetResult(false);
        return result.Task.WaitAsync(token);
    }

    private void CancelTransfer(object sender, RoutedEventArgs args) => _receiver?.Cancel();

    private void OpenFolder(object sender, RoutedEventArgs args)
    {
        if (Directory.Exists(_folder))
            Process.Start(new ProcessStartInfo(_folder) { UseShellExecute = true });
    }

    private void Refresh(object sender, RoutedEventArgs args)
    {
        Model.Devices.Clear();
        _service?.Announce();
    }
}
