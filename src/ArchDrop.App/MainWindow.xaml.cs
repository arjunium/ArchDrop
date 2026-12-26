using ArchDrop.Core.Discovery;
using ArchDrop.Core;
using System.Net;
using System.Text;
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
    private static readonly string SettingsPath = Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "ArchDrop", "settings.json");
    private AppSettings _settings = new(Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), "Downloads", "ArchDrop"));
    private bool _configuring;
    private bool _dialogOpen;
    private bool _invalidSettings;
    private string _networkStatus = "";
    public DiscoveryViewModel Model { get; } = new();

    public MainWindow()
    {
        InitializeComponent();
        AppWindow.SetIcon(Path.Combine(AppContext.BaseDirectory, "Assets", "ArchDrop.ico"));
        ExtendsContentIntoTitleBar = true;
        SetTitleBar(TitleRegion);
        var bar = AppWindow.TitleBar;
        bar.PreferredHeightOption = Microsoft.UI.Windowing.TitleBarHeightOption.Tall;
        bar.ButtonBackgroundColor = Microsoft.UI.Colors.Transparent;
        bar.ButtonInactiveBackgroundColor = Microsoft.UI.Colors.Transparent;
        bar.ButtonForegroundColor = Microsoft.UI.Colors.White;
        bar.ButtonHoverBackgroundColor = Windows.UI.Color.FromArgb(255, 42, 43, 55);
        bar.ButtonHoverForegroundColor = Microsoft.UI.Colors.White;
        AppWindow.Resize(new Windows.Graphics.SizeInt32(920, 630));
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
        _configuring = true;
        try
        {
            var downloads = new Guid("374DE290-123F-4565-9164-39C4925E467B");
            Marshal.ThrowExceptionForHR(SHGetKnownFolderPath(in downloads, 0, IntPtr.Zero, out var path));
            _settings = AppSettings.Load(SettingsPath, Path.Combine(path, "ArchDrop"));
        }
        catch (Exception ex)
        {
            _invalidSettings = true;
            Model.Status = $"Receiving paused. Review and save Settings. {ex.Message}";
            _configuring = false;
            return;
        }
        try { await StartServiceAsync(_settings); }
        catch (Exception ex) { Model.Status = $"Check port {_settings.Port} and Wi-Fi in Settings. {ex.Message}"; }
        finally { _configuring = false; }
    }

    private async Task StartServiceAsync(AppSettings settings)
    {
        var queue = DispatcherQueue;
        Model.Ready = false;
        Model.Devices.Clear();
        if (_service != null)
        {
            var previous = _service;
            _service = null;
            await previous.DisposeAsync();
        }
        var receiver = new Receiver(settings.Folder,
            (offer, token) => ConfirmAsync(queue, offer, token), settings.PinHash);
        receiver.Progress += status => queue.TryEnqueue(() =>
        {
            if (_receiver == receiver) Model.UpdateTransfer(status, settings.Folder);
        });
        _receiver = receiver;
        var service = new DiscoveryService(receiver, settings);
        _service = service;
        service.Found += (ip, peer) => queue.TryEnqueue(() =>
        {
            if (_service == service) Model.Show(peer, ip);
        });
        service.Error += message => queue.TryEnqueue(() =>
        {
            if (_service == service) Model.Status = message;
        });
        try
        {
            var addresses = await service.StartAsync();
            var alias = settings.Alias == "ArchDrop" ? "" : $"{settings.Alias}  ·  ";
            Model.Status = _networkStatus = $"{alias}{addresses}  ·  Port {settings.Port}";
            Model.TransferMessage = settings.PinHash == null ? "Incoming transfers require approval."
                : "Incoming transfers require a PIN and approval.";
            Model.ShowFolder = Directory.Exists(settings.Folder) ? Visibility.Visible : Visibility.Collapsed;
            Model.Ready = true;
        }
        catch
        {
            _service = null;
            await service.DisposeAsync();
            throw;
        }
    }

    private async void SettingsClicked(object sender, RoutedEventArgs args)
    {
        if (_configuring || _dialogOpen) return;
        if (Model.Sending || _receiver?.Busy == true)
        {
            Model.Status = "Finish the current transfer before changing settings.";
            return;
        }
        _configuring = true;
        try
        {
            var dialog = new SettingsDialog(this, _settings);
            if (await dialog.ShowAsync() != ContentDialogResult.Primary) return;
            var next = dialog.Value;
            try
            {
                await StartServiceAsync(next);
                next.Save(SettingsPath);
                _settings = next;
                _invalidSettings = false;
            }
            catch (Exception ex)
            {
                if (!_invalidSettings) await StartServiceAsync(_settings);
                else if (_service != null)
                {
                    await _service.DisposeAsync();
                    _service = null;
                    Model.Ready = false;
                }
                Model.Status = $"Settings not saved. Check the folder and port. {ex.Message}";
            }
        }
        catch (Exception ex) { Model.Status = $"Could not apply settings: {ex.Message}"; }
        finally { _configuring = false; }
    }

    private async Task<ContentDialogResult> ShowAsync(ContentDialog dialog)
    {
        if (_dialogOpen || _configuring) return ContentDialogResult.None;
        _dialogOpen = true;
        try
        {
            dialog.XamlRoot = Content.XamlRoot;
            dialog.RequestedTheme = ElementTheme.Dark;
            dialog.Style = (Style)Application.Current.Resources["DarkDialog"];
            return await dialog.ShowAsync();
        }
        finally { _dialogOpen = false; }
    }

    private async void ComposeText(object sender, RoutedEventArgs args)
    {
        var box = new TextBox
        {
            Text = Model.Message ?? "", AcceptsReturn = true, TextWrapping = TextWrapping.Wrap,
            PlaceholderText = "Type or paste a message", MinHeight = 150, MaxHeight = 280,
            MaxLength = Sender.MaxTextBytes
        };
        var dialog = new ContentDialog
        {
            Title = "Share text", Content = box, PrimaryButtonText = "Use text", CloseButtonText = "Cancel"
        };
        void Validate() => dialog.IsPrimaryButtonEnabled = !string.IsNullOrWhiteSpace(box.Text)
            && Encoding.UTF8.GetByteCount(box.Text) <= Sender.MaxTextBytes;
        box.Header = "Message (up to 16 KiB)";
        box.TextChanged += (_, _) => Validate();
        Validate();
        if (await ShowAsync(dialog) != ContentDialogResult.Primary) return;
        Model.Paths = [];
        Model.Message = box.Text;
        Model.SendMessage = "The recipient can preview the text before accepting.";
    }

    private async void AddByIp(object sender, RoutedEventArgs args)
    {
        if (_service == null || !Model.Ready) return;
        var ip = new TextBox { Header = "Private IPv4 address", PlaceholderText = "192.168.1.4" };
        var port = new TextBox { Header = "LocalSend port", Text = _settings.Port.ToString(), MaxLength = 5 };
        var dialog = new ContentDialog
        {
            Title = "Add by IP", PrimaryButtonText = "Find device", CloseButtonText = "Cancel",
            Content = new StackPanel { Spacing = 12, Children = { ip, port } }
        };
        if (await ShowAsync(dialog) != ContentDialogResult.Primary) return;
        if (!IPAddress.TryParse(ip.Text.Trim(), out var address) || !int.TryParse(port.Text, out var number)
            || number is < 1 or > 65535)
        {
            Model.Status = "Enter a private IPv4 address and a port from 1 to 65535.";
            return;
        }
        Model.Status = $"Looking for {address}…";
        try
        {
            var device = await _service.FindAsync(address, number);
            Model.Show(device, address);
            Model.Status = $"Found {device.Alias} at {address}.";
        }
        catch (TimeoutException) { Model.Status = $"No reply from {address}. Check Wi-Fi, port and LocalSend."; }
        catch (OperationCanceledException) { }
        catch (Exception ex) { Model.Status = ex.Message; }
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
                if (token.IsCancellationRequested || _configuring || _dialogOpen) return;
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
                            IsTextSelectionEnabled = true,
                            Text = offer.Message != null ? $"{offer.Address}  ·  Text\n\n{offer.Message}" :
                                $"{offer.Address}  ·  {offer.Files.Length} file(s)  ·  {offer.Total:N0} bytes\n\n" +
                                $"Save to {_settings.Folder}\n\n{names}"
                        }
                    },
                    PrimaryButtonText = "Accept",
                    CloseButtonText = "Reject",
                    DefaultButton = ContentDialogButton.Close
                };
                using var registration = token.Register(() => queue.TryEnqueue(() => dialog.Hide()));
                result.TrySetResult(await ShowAsync(dialog) == ContentDialogResult.Primary);
            }
            catch (Exception ex) { Model.TransferMessage = $"Could not show request: {ex.Message}"; }
            finally { result.TrySetResult(false); }
        })) result.TrySetResult(false);
        return result.Task.WaitAsync(token);
    }

    private void CancelTransfer(object sender, RoutedEventArgs args) => _receiver?.Cancel();

    private async void ChooseFiles(object sender, RoutedEventArgs args)
    {
        try { await PickFilesAsync(); }
        catch (Exception ex) { Model.SendMessage = $"Could not select files: {ex.Message}"; }
    }

    private async Task<bool> PickFilesAsync()
    {
        var picker = new FileOpenPicker();
        WinRT.Interop.InitializeWithWindow.Initialize(picker, WinRT.Interop.WindowNative.GetWindowHandle(this));
        picker.FileTypeFilter.Add("*");
        var files = await picker.PickMultipleFilesAsync();
        if (files.Count == 0 || Model.Sending) return false;
        SelectFiles(files);
        return Model.Paths.Length > 0;
    }

    private async void SendBluetooth(object sender, RoutedEventArgs args)
    {
        if (Model.Sending) return;
        if (Model.Message != null)
        {
            Model.SendMessage = "Bluetooth sends files only. Choose files or send this text over Wi-Fi.";
            return;
        }
        try
        {
            if (Model.Paths.Length == 0 && !await PickFilesAsync()) return;
            BluetoothTransfer.Open(Model.Paths);
            Model.SendMessage = "Choose a device in Windows Bluetooth File Transfer. Windows tracks the transfer.";
        }
        catch (FileNotFoundException ex) { Model.SendMessage = ex.Message; }
        catch (Exception ex)
        {
            Model.SendMessage = $"Could not open Bluetooth File Transfer. Check Bluetooth and pairing in Windows Settings. ({ex.HResult:X8})";
        }
    }

    private void FilesOver(object sender, DragEventArgs args)
    {
        if (!Model.Sending && args.DataView.Contains(StandardDataFormats.StorageItems))
        {
            args.AcceptedOperation = DataPackageOperation.Copy;
            DropHighlight.Visibility = Visibility.Visible;
        }
    }

    private void FilesLeave(object sender, DragEventArgs args) => DropHighlight.Visibility = Visibility.Collapsed;

    private async void FilesDropped(object sender, DragEventArgs args)
    {
        DropHighlight.Visibility = Visibility.Collapsed;
        if (Model.Sending || !args.DataView.Contains(StandardDataFormats.StorageItems)) return;
        var deferral = args.GetDeferral();
        try { SelectFiles(await args.DataView.GetStorageItemsAsync()); }
        catch (Exception ex) { Model.SendMessage = $"Could not read dropped files: {ex.Message}"; }
        finally { deferral.Complete(); }
    }

    private void SelectFiles(IReadOnlyList<IStorageItem> items)
    {
        if (Model.Sending) return;
        Model.Message = null;
        if (items.Count is < 1 or > 1000 || items.Any(item => item is not StorageFile || string.IsNullOrEmpty(item.Path)))
        {
            Model.Paths = [];
            Model.SendMessage = "Choose up to 1,000 individual files. Folders are not supported.";
            return;
        }
        Model.Paths = items.Select(item => item.Path).ToArray();
        Model.SendMessage = "Choose Bluetooth or click Send beside a nearby device.";
    }

    private void ClearSelection(object sender, RoutedEventArgs args)
    {
        Model.Paths = [];
        Model.Message = null;
        Model.SendMessage = DiscoveryViewModel.SendHint;
    }

    private async void SendFiles(object sender, RoutedEventArgs args)
    {
        if (_service == null || _configuring || !Model.CanSend || sender is not Button { DataContext: NearbyDevice target }) return;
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
            var message = Model.Message;
            string? pin = null;
            while (true)
            {
                try
                {
                    var count = await _service.Sender.SendAsync(target.Ip, target.Peer, paths, progress,
                        cancel.Token, pin, message);
                    Model.SendMessage = message != null ? $"Text sent to {target.Alias}."
                        : count == 0 ? "The receiver requested no files."
                        : $"Sent {count} of {paths.Length} to {target.Alias}.";
                    if (count == paths.Length) Model.Paths = [];
                    Model.Message = null;
                    break;
                }
                catch (HttpRequestException ex) when (ex.StatusCode == HttpStatusCode.Unauthorized)
                {
                    var box = new PasswordBox { Header = pin == null ? "Receiver PIN" : "Incorrect PIN. Try again.", MaxLength = 64 };
                    var prompt = new ContentDialog { Title = target.Alias, Content = box,
                        PrimaryButtonText = "Continue", CloseButtonText = "Cancel", IsPrimaryButtonEnabled = false };
                    box.PasswordChanged += (_, _) => prompt.IsPrimaryButtonEnabled = box.Password.Length > 0;
                    if (await ShowAsync(prompt) != ContentDialogResult.Primary)
                    {
                        Model.SendMessage = "Send cancelled.";
                        break;
                    }
                    pin = box.Password;
                }
            }
        }
        catch (OperationCanceledException)
        {
            Model.SendMessage = cancel.IsCancellationRequested ? "Send cancelled." : "The receiver timed out.";
        }
        catch (HttpRequestException ex) when (ex.StatusCode == null)
        {
            Model.SendMessage = ex.HttpRequestError switch
            {
                HttpRequestError.SecureConnectionError => "Certificate or TLS check failed. Refresh and verify the device.",
                HttpRequestError.ConnectionError => "Device unreachable. Check Wi-Fi and open LocalSend on the receiver.",
                _ => $"Connection interrupted: {ex.GetBaseException().Message}"
            };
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
        try
        {
            if (Directory.Exists(_settings.Folder))
                Process.Start(new ProcessStartInfo(_settings.Folder) { UseShellExecute = true });
            else Model.TransferMessage = "Download folder unavailable. Choose a folder in Settings.";
        }
        catch (Exception ex) { Model.TransferMessage = $"Could not open folder: {ex.Message}"; }
    }

    private void CopyText(object sender, RoutedEventArgs args)
    {
        if (Model.ReceivedText == null) return;
        try
        {
            var data = new DataPackage();
            data.SetText(Model.ReceivedText);
            Clipboard.SetContent(data);
            if (_receiver?.Busy != true) Model.TransferMessage = "Text copied.";
        }
        catch (Exception ex) { Model.Status = $"Could not copy text: {ex.Message}"; }
    }

    private void DismissText(object sender, RoutedEventArgs args) => Model.ReceivedText = null;

    private async void Refresh(object sender, RoutedEventArgs args)
    {
        if (_configuring || _invalidSettings) return;
        if (Model.Ready && _service != null)
        {
            Model.Status = _networkStatus;
            Model.Devices.Clear();
            _service.Announce();
            return;
        }
        _configuring = true;
        try { await StartServiceAsync(_settings); }
        catch (Exception ex) { Model.Status = $"Discovery unavailable. Check the port and Wi-Fi. {ex.Message}"; }
        finally { _configuring = false; }
    }
}
