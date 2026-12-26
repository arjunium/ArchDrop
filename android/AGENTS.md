# ArchDrop for Android

Build a native Android file sharing app compatible with LocalSend v2 and
ArchDrop for Windows. These instructions apply to the Android project.

Read `../PROTOCOL.md` first. It is the source of truth. Never invent endpoints
or fields.

## Stack

Use Kotlin, Jetpack Compose, Material 3, coroutines, Ktor server for HTTPS,
and OkHttp for the client. Check current library versions and compatibility
before using them.

## Requirements

- When targeting SDK 37+, request `ACCESS_LOCAL_NETWORK` on supported Android
  versions and handle denial gracefully.
- Hold a Wi-Fi multicast lock during discovery and release it when discovery stops.
- Use a foreground service for transfers.
- Use MediaStore or the Storage Access Framework for files.
- Support the Android Share menu.
- Verify the peer's HTTPS certificate against its announced SHA-256 fingerprint.
  Never accept arbitrary certificates.
- Never save incoming files without explicit user approval. Block unsafe file
  names, including absolute paths and path traversal. Never overwrite files.
- Stream files and validate the session ID, file token and sender IP on upload.

## Milestones

1. Empty app that builds and launches on a real phone.
2. Discovery with LocalSend and ArchDrop for Windows.
3. Receive files with approval and safe storage.
4. Send files, including from the Share menu.
5. Background operation, settings and PIN.
6. Signed release APK.

Wait for the user's "go" before starting implementation. Work on one milestone
at a time. Build and test the Android project, provide real-phone test steps,
then stop for confirmation before continuing. Keep Windows work intact.
