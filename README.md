# MLB — MLTB Android Port

A standalone Android adaptation of [Mirror-Leech Telegram Bot (MLTB)](https://github.com/anasty17/mirror-leech-telegram-bot).

## Project direction

This project is a **direct port/adaptation**, not a remote controller for a separately hosted MLTB bot. The Android device runs the transfer engine locally. No VPS, Docker host, or user-managed application server is part of the design.

MLTB is a Python application built around a Telegram bot process and several external Linux services. The port keeps compatible Python logic where possible and replaces server-only infrastructure with Android-native services or Android-compatible libraries.

## Runtime architecture

- Kotlin + Jetpack Compose for the Android UI.
- Chaquopy embeds CPython in the APK.
- Kurigram 2.2.28 (the Pyrogram-compatible client used by current MLTB) is the Telegram MTProto adapter. Its pure-Python PyAES dependency is vendored from the upstream MIT-licensed source because Chaquopy's binary-only package resolver cannot install the upstream source-only PyAES release.
- Android Keystore-backed AES-GCM encryption protects imported session JSON.
- A SQLite-backed local task store records queued, running, successful, failed, and cancelled transfers.
- A serial Android dataSync foreground service owns long-running transfers and updates its notification.
- The Python bridge streams HTTP(S) downloads and uses Pyrogram-compatible progress callbacks for Telegram transfers.
- App-private storage and Android's Storage Access Framework replace fixed server paths.

## Session format

The direct MLTB port uses the **Pyrogram/Kurigram session format**, because upstream MLTB's Telegram manager imports `pyrogram.Client`. The JSON file should contain:

```json
{
  "api_id": 123456,
  "api_hash": "your_api_hash",
  "session_string": "your_pyrogram_or_kurigram_session_string"
}
```

The equivalent upstream keys `TELEGRAM_API`, `TELEGRAM_HASH`, and `USER_SESSION_STRING` are also accepted. Session JSON is encrypted on-device and is not bundled into the APK.

A Telethon StringSession is **not interchangeable** with a Pyrogram/Kurigram session string. If the only available session is Telethon, it must be exported/generated in the Pyrogram/Kurigram format before using this direct port.

## Implemented milestones

- [x] Native Android project shell and navigation.
- [x] Import JSON session and encrypt it using Android Keystore.
- [x] Embed CPython using Chaquopy and add Kurigram.
- [x] Authenticate an imported Pyrogram/Kurigram session and display the account.
- [x] Download media from public and private Telegram message links.
- [x] Download direct HTTP(S) URLs without requiring a Telegram login.
- [x] Queue multiple HTTP(S) URLs by entering one link per line.
- [x] Resume interrupted direct HTTP(S) downloads with validated HTTP Range requests.
- [x] Upload a selected local file to Telegram Saved Messages.
- [x] Split uploads larger than 1800 MiB into numbered Telegram messages.
- [x] Persist transfer tasks and their statuses in a local SQLite database.
- [x] Process transfers sequentially in an Android foreground service.
- [x] Show byte progress in the task list and foreground notification.
- [x] Cancel queued transfers and request cancellation of an active transfer.
- [x] Retry failed or cancelled transfers.
- [x] Clear completed, failed, and cancelled task history without deleting active work.
- [x] Validate session JSON before encrypting it and remove its Android Keystore key on logout.
- [x] Re-queue interrupted running tasks when Android recreates the transfer service.
- [x] Correct Android SDK package installation in GitHub Actions and cancel redundant CI runs.

## Current limitations / next milestones

- [ ] Pause/resume active transfers from the queue UI.
- [ ] More resilient retry with backoff and network-aware scheduling.
- [ ] yt-dlp media extraction and native FFmpeg integration.
- [ ] Google Drive and other cloud storage adapters.
- [ ] Torrent and Usenet clients.
- [ ] Archive extraction, joining, and other processing utilities.
- [ ] Device testing for session import, background restrictions, large files, network changes, and cancellation.

The queue and status history are stored locally. Direct HTTP(S) downloads keep a validated `.part` file and can resume with HTTP Range when the server supports it; Telegram media transfers and uploads restart from the beginning after process interruption. A selected upload file is copied to persistent app-private storage under `files/queued_uploads` on a background IO worker, so large files do not block the UI and Android cache cleanup does not silently remove queued upload sources. The staged copy is deleted after a successful Telegram upload, but retained after a failed or cancelled upload so it can be retried. Any remaining staged files are removed when the app's data is cleared or the app is uninstalled.

**This is an incremental Android port, not yet a complete replacement for MLTB.** External Linux services such as aria2, qBittorrent, rclone, SABnzbd, and JDownloader cannot simply be copied into Android; each needs a compatible Android implementation and dedicated testing.

## Build

Open the repository in Android Studio and sync Gradle.

Requirements: JDK 17, Python 3.13, Android SDK 35, Android Gradle Plugin 8.7.3, Gradle 8.9. Chaquopy uses Python 3.13 on the build machine to install and package Python requirements.

Build the debug APK with an installed compatible Gradle distribution:

```bash
gradle --no-daemon assembleDebug
```

GitHub Actions builds the debug APK and publishes it as the `MLB-Manager-debug` workflow artifact after a successful build.

Chaquopy documentation: https://chaquo.com/chaquopy/doc/current/android.html

## Porting rules

1. Preserve upstream Python business logic where it does not depend on a server process or unsupported system executable.
2. Keep the app single-user: Android UI actions call the local Python engine directly instead of sending bot commands to a remote bot.
3. Replace fixed paths, shell scripts, daemon assumptions, and server-side process managers with Android-compatible implementations.
4. Never silently expose an unported feature as functional. Features remain marked unavailable until their Android backend is implemented and tested.
5. Retain the upstream MIT license and attribution for reused code.

## Upstream

- Source: https://github.com/anasty17/mirror-leech-telegram-bot
- License: MIT; the upstream license is retained in `UPSTREAM_MLTB_LICENSE`.
