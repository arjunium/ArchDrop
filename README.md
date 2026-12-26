<p align="center">
  <img src="docs/archdrop.png" width="88" alt="archdrop icon">
</p>

<h1 align="center">archdrop</h1>

<p align="center">
  Share files and text between Windows and nearby LocalSend devices.<br>
  Send files over Bluetooth when Wi-Fi is unavailable.
</p>

<p align="center">
  <a href="https://github.com/arjunium/ArchDrop/releases/latest/download/ArchDrop-Setup-x64.exe"><strong>Download for Windows x64</strong></a>
  · <a href="https://github.com/arjunium/ArchDrop/releases/download/v1.0.3-android/ArchDrop-1.0.3.apk"><strong>Download for Android</strong></a>
  · <a href="https://github.com/arjunium/ArchDrop/releases">Release notes and checksums</a>
</p>

## Install

### Android

Install `ArchDrop-1.0.3.apk` on Android 8.0 or later, allow local network access when prompted, and open the app. It shares files and text with archdrop for Windows and official LocalSend v2 apps on the same Wi-Fi. Signing-key backup and release instructions are in [android/RELEASE.md](android/RELEASE.md).

### Windows

Run `ArchDrop-Setup-x64.exe` on 64-bit Windows 10 (build 19041 or later) or Windows 11. The installer includes .NET and the Windows App SDK. It installs for the current user and adds a Start menu shortcut.

The installer is unsigned. Windows may display an unknown-publisher warning. You can compare the output of the following PowerShell command with the SHA-256 checksum on the release page:

```powershell
Get-FileHash .\ArchDrop-Setup-x64.exe -Algorithm SHA256
```

## Share over Wi-Fi

1. Connect both devices to the same trusted local network. Open ArchDrop on Windows and [LocalSend](https://localsend.org/) on the other device.
2. Drop files into ArchDrop, click **Choose files**, or select **Text** to compose a message.
3. Click **Send** beside the receiving device and approve the request there.

To receive files, select your PC in LocalSend and approve the request in ArchDrop. The default destination is **Downloads → ArchDrop**. Settings lets you change the device name, destination, network port, and optional six-digit receiving PIN. The PIN is an additional check; approval is still required.

If a device is missing, click **Refresh** or use **Add by IP** with its private IPv4 address. Both devices should use the same port (default `53317`). Allow ArchDrop through Windows Firewall on trusted private networks. Guest Wi-Fi isolation can block discovery and transfers.

## Share over Bluetooth

Pair the receiving device in Windows Settings. Click **Bluetooth** in ArchDrop, select files if needed, and choose a recipient in Windows Bluetooth File Transfer. Windows manages progress and cancellation. The receiver must support Bluetooth file transfers; LocalSend is optional for this route.

## How it works

ArchDrop is an independent WinUI 3 client implementing the [LocalSend v2 protocol](https://github.com/localsend/protocol/blob/62bd3406ec80d62f2ed46269cdc06c4dcc391083/README.md). It uses IPv4 discovery and HTTPS for local transfers. Outgoing connections check the certificate against the advertised fingerprint. Check the recipient before sending: nearby devices supply their own names and fingerprints.

Files stream to disk after approval. A duplicate name gets a numeric suffix. Inline text messages are limited to 16 KiB of UTF-8 and can be previewed by the receiver. ArchDrop has no cloud service, account requirement, or telemetry.

## Build from source

Use Windows x64 with the [.NET 10 SDK](https://dotnet.microsoft.com/download/dotnet/10.0). From the repository root:

```powershell
dotnet build
dotnet test
dotnet run --project src/ArchDrop.App
```

The development build uses Windows App Runtime 2.7.2. For a self-contained release with the runtime bundled, run:

```powershell
powershell.exe -NoProfile -File .\packaging\Build-Installer.ps1
```

The packaging script downloads a hash-checked Inno Setup compiler from NuGet unless you supply `-Compiler` with the path to `ISCC.exe`. The installer is written to `artifacts\ArchDrop-Setup-x64.exe`.

| Directory | Contents |
| --- | --- |
| `src/ArchDrop.App` | Native Windows UI and Bluetooth integration |
| `src/ArchDrop.Core` | Discovery, transfers, certificate handling, and settings |
| `tests/ArchDrop.Core.Tests` | xUnit tests, including local HTTPS integration tests |
| `packaging` | Inno Setup installer and icon generation scripts |

ArchDrop is independent of the LocalSend project. The Windows installer is built with [Inno Setup](https://jrsoftware.org/isinfo.php).
