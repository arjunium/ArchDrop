using ArchDrop.Core.Discovery;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using ArchDrop.Core.Transfers;
using System.Runtime.InteropServices;
using System.Diagnostics;
using Windows.ApplicationModel.DataTransfer;
using Windows.Storage;
using Windows.Storage.Pickers;

namespace ArchDrop.App;

public sealed partial class MainWindow : Window
{
    private DiscoveryService? _service;
    private Receiver? _receiver;
    private CancellationTokenSource? _send;
    private string _folder = "";
    public DiscoveryViewModel Model { get; } = new();

    public MainWindow()
    {
        InitializeComponent();
        AppWindow.Resize(new Windows.Graphics.SizeInt32(840, 700));
        ((FrameworkElement)Content).Loaded += Start;
        Closed += async (_, _) =>
        {
            _send?.Cancel();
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
            _service.Found += (ip, peer) => queue.TryEnqueue(() => Model.Show(peer, ip));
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

    private async void ChooseFiles(object sender, RoutedEventArgs args)
    {
        try
        {
            var picker = new FileOpenPicker();
            WinRT.Interop.InitializeWithWindow.Initialize(picker, WinRT.Interop.WindowNative.GetWindowHandle(this));
            picker.FileTypeFilter.Add("*");
            var files = await picker.PickMultipleFilesAsync();
            if (files.Count > 0) SelectFiles(files);
        }
        catch (Exception ex) { Model.SendMessage = $"Could not select files: {ex.Message}"; }
    }

    private void FilesOver(object sender, DragEventArgs args)
    {
        if (!Model.Sending && args.DataView.Contains(StandardDataFormats.StorageItems))
            args.AcceptedOperation = DataPackageOperation.Copy;
    }

    private async void FilesDropped(object sender, DragEventArgs args)
    {
        if (Model.Sending || !args.DataView.Contains(StandardDataFormats.StorageItems)) return;
        var deferral = args.GetDeferral();
        try { SelectFiles(await args.DataView.GetStorageItemsAsync()); }
        catch (Exception ex) { Model.SendMessage = $"Could not read dropped files: {ex.Message}"; }
        finally { deferral.Complete(); }
    }

    private void SelectFiles(IReadOnlyList<IStorageItem> items)
    {
        if (Model.Sending) return;
        if (items.Count is < 1 or > 1000 || items.Any(item => item is not StorageFile || string.IsNullOrEmpty(item.Path)))
        {
            Model.Paths = [];
            Model.SendMessage = "Choose up to 1,000 individual files. Folders are not supported.";
            return;
        }
        Model.Paths = items.Select(item => item.Path).ToArray();
        Model.SendMessage = "Click Send beside the receiving device.";
    }

    private void ClearSelection(object sender, RoutedEventArgs args)
    {
        Model.Paths = [];
        Model.SendMessage = "Select files, then send them to a nearby device.";
    }

    private async void SendFiles(object sender, RoutedEventArgs args)
    {
        if (_service == null || !Model.CanSend || sender is not Button { DataContext: NearbyDevice target }) return;
        using var cancel = new CancellationTokenSource();
        _send = cancel;
        Model.Sending = true;
        Model.SendPercent = 0;
        var progress = new Progress<TransferStatus>(status =>
        {
            if (_send == cancel) Model.UpdateSend(status);
        });
        try
        {
            var paths = Model.Paths;
            var count = await _service.Sender.SendAsync(target.Ip, target.Peer, paths, progress, cancel.Token);
            Model.SendMessage = count == 0 ? "The receiver requested no files."
                : $"Sent {count} of {paths.Length} to {target.Alias}.";
            if (count == paths.Length) Model.Paths = [];
        }
        catch (OperationCanceledException)
        {
            Model.SendMessage = cancel.IsCancellationRequested ? "Send cancelled." : "The receiver timed out.";
        }
        catch (HttpRequestException ex) when (ex.StatusCode == null)
        {
            Model.SendMessage = "Connection failed. Refresh and verify the receiving device before trying again.";
        }
        catch (Exception ex) { Model.SendMessage = $"Send failed: {ex.Message}"; }
        finally
        {
            _send = null;
            Model.Sending = false;
        }
    }

    private void CancelSend(object sender, RoutedEventArgs args) => _send?.Cancel();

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
