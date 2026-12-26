using ArchDrop.Core;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Windows.Storage.Pickers;

namespace ArchDrop.App;

public sealed partial class SettingsDialog : ContentDialog
{
    private readonly Window _owner;
    public AppSettings Value { get; private set; }

    public SettingsDialog(Window owner, AppSettings settings)
    {
        _owner = owner;
        Value = settings;
        InitializeComponent();
        XamlRoot = owner.Content.XamlRoot;
        AliasBox.Text = settings.Alias;
        FolderBox.Text = settings.Folder;
        PortBox.Text = settings.Port.ToString();
        PinToggle.IsOn = settings.PinHash != null;
        PinBox.PlaceholderText = settings.PinHash == null ? "Enter a PIN" : "Leave blank to keep current PIN";
        PinBox.Visibility = PinToggle.IsOn ? Visibility.Visible : Visibility.Collapsed;
    }

    private void PinToggled(object sender, RoutedEventArgs args) =>
        PinBox.Visibility = PinToggle.IsOn ? Visibility.Visible : Visibility.Collapsed;

    private async void Browse(object sender, RoutedEventArgs args)
    {
        try
        {
            var picker = new FolderPicker();
            WinRT.Interop.InitializeWithWindow.Initialize(picker, WinRT.Interop.WindowNative.GetWindowHandle(_owner));
            picker.FileTypeFilter.Add("*");
            if (await picker.PickSingleFolderAsync() is { } folder) FolderBox.Text = folder.Path;
        }
        catch (Exception ex) { ShowError(ex.Message); }
    }

    private void ShowError(string message)
    {
        ErrorText.Text = message;
        ErrorText.Visibility = Visibility.Visible;
        ErrorText.StartBringIntoView();
    }

    private void ValidateSettings(ContentDialog sender, ContentDialogButtonClickEventArgs args)
    {
        try
        {
            int.TryParse(PortBox.Text, out var port);
            string? hash = null;
            if (PinToggle.IsOn)
                hash = PinBox.Password.Length == 0 && Value.PinHash != null
                    ? Value.PinHash : AppSettings.HashPin(PinBox.Password);
            var next = new AppSettings(FolderBox.Text, AliasBox.Text.Trim(), port, "Dark", hash);
            next.Validate();
            Value = next;
        }
        catch (Exception ex)
        {
            ShowError(ex.Message);
            args.Cancel = true;
        }
    }
}
