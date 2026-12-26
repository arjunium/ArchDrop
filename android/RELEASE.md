# ArchDrop Android releases

The release package is `app.archdrop.mobile`. The development package is
`app.archdrop.android`. They have separate settings, permissions, and LocalSend
identities. The first debug builds also used the launcher label **ArchDrop**;
check **App info** for version **1.0.0** to identify the first release.

## Protect the signing key

Future updates require the same private key. The original PKCS#12 keystore is
`%LOCALAPPDATA%\ArchDrop\AndroidSigning\archdrop-release.p12`. The random password
in `password.dpapi` is encrypted for the current Windows user. Copying these two
files alone is **not a portable backup**.

Before changing computers or reinstalling Windows, make a portable backup.
In PowerShell at the repository root, replace `E:` with a secure offline drive:

```powershell
.\android\release.ps1 -BackupTo 'E:\ArchDrop-release-backup.p12'
```

Choose a unique, strong password when prompted, then enter it again to verify
the backup. Keep the password in a password manager separate from the drive.
The original keystore is unchanged. Keep private keys out of Git, app artifacts,
chat, and public downloads. Share only the signed APK and checksum.

## Build and verify

Use Windows PowerShell with Java on PATH and the Android SDK installed
(platform 37.1 and Build Tools 37.0.0). Set `ANDROID_HOME` or configure
`android/local.properties` with `sdk.dir`. For each update, increase
`versionCode` and set `versionName` in `app/build.gradle.kts`.

```powershell
.\android\release.ps1
```

To sign using a portable backup on a different Windows account, run:

```powershell
.\android\release.ps1 -KeyStore 'E:\ArchDrop-release-backup.p12'
```

The script runs the shared JVM tests and release lint, aligns the APK, signs it,
and checks the certificate, package ID, and non-debuggable flag. It writes
`artifacts\ArchDrop-<version>.apk` and the matching `.apk.sha256` checksum.
The release certificate SHA-256 is
`b7dbc1398e9b6aaa3985e3eccbae561fab65638fc933dcde3420de1f5818e02c`.
This is distinct from the APK checksum and the per-device HTTPS fingerprint.

## Real-phone check

Install the APK on Android 8.0 or newer. With USB debugging authorized:

```powershell
adb install -r .\artifacts\ArchDrop-1.0.3.apk
adb shell am start -W -n app.archdrop.mobile/app.archdrop.android.MainActivity
```

Open ArchDrop Windows or LocalSend on the same Wi-Fi. Check discovery,
reject one request, then approve a small transfer in each direction. Verify
the saved files. To check background requests, start listening in Settings
and allow notifications. Stop listening when finished.
