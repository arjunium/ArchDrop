# ArchDrop: a LocalSend-compatible file sharing app for Windows

## Goal
A native Windows app that sends and receives files on the local network and works with the official LocalSend apps. No cloud, accounts or telemetry.

## Stack
- C#, .NET 10, WinUI 3 (Windows App SDK), MVVM with CommunityToolkit.Mvvm
- Unpackaged app (`WindowsPackageType=None`) so `dotnet run` works
- HTTPS server: Kestrel (`Microsoft.AspNetCore.App`). Client: `HttpClient`
- Tests: xUnit

## Layout
- `src/ArchDrop.Core`: protocol, discovery, transfer, settings. No UI code.
- `src/ArchDrop.App`: WinUI 3 UI
- `tests/ArchDrop.Core.Tests`

## Protocol
`PROTOCOL.md` (LocalSend v2) is the source of truth. Read it before any networking code. Never invent endpoints or fields. Ignore the `v3` draft.
- UDP multicast 224.0.0.167:53317, HTTPS on TCP 53317
- In HTTPS mode the fingerprint is the SHA-256 of the certificate
- Join multicast on every active IPv4 network interface

## Security rules
- Generate a self-signed certificate on first run and reuse it
- When connecting to a peer, accept its certificate only if its SHA-256 matches the fingerprint it announced. Never accept all certificates.
- Nothing is saved until the user accepts the transfer
- Treat file names as untrusted: block path traversal, absolute paths and reserved Windows names. Never overwrite; rename instead.
- Check session ID, file token and sender IP on every upload
- Stream files to disk; never load a whole file into memory

## Features (v1)
Device list, send by file picker or drag and drop, send text, accept/reject dialog, progress, cancel, PIN, settings (alias, download folder, port), add device by IP address, light and dark theme.

Out of scope: browser download mode, internet transfer, other platforms.

## Milestones
1. Solution builds and shows an empty window
2. Discovery: phone and PC see each other
3. Receive files from a phone
4. Send files to a phone
5. Settings, PIN, errors, polish
6. Release build and installer

## How to work
- Do one milestone at a time, then stop and tell me how to test it
- Run `dotnet build` and `dotnet test` before saying something is done
- Check package versions and templates actually exist; don't guess
- Commit after I confirm a milestone works
- Ask before deleting files or changing the stack
- Use your own name and icon, not LocalSend's branding
