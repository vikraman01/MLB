# MLB — MLTB Android Port

A standalone Android adaptation of [Mirror-Leech Telegram Bot (MLTB)](https://github.com/anasty17/mirror-leech-telegram-bot).

## Project direction

This project is a **direct port/adaptation**, not a remote controller for a separately hosted MLTB bot. The Android device is intended to run the transfer engine locally. No VPS, Docker host, or user-managed application server is part of the design.

MLTB is a Python application built around a Telegram bot process and several external Linux services. The port therefore keeps compatible Python modules where possible and replaces server-only infrastructure with Android-native services or Android-compatible libraries.

## Runtime architecture

- Kotlin + Jetpack Compose for the Android UI.
- Chaquopy embeds CPython in the APK.
- Kurigram (the Pyrogram-compatible client used by current MLTB) is the initial Telegram MTProto adapter.
- Android Keystore-backed AES-GCM encryption for imported session JSON.
- Android foreground service will own long-running transfers; WorkManager is reserved for deferrable/retryable work.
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

## Porting rules

1. Preserve upstream Python business logic when it does not depend on a server process or unsupported system executable.
2. Keep the app single-user: Android UI actions call the local Python engine directly instead of sending bot commands to a remote bot.
3. Replace fixed paths, shell scripts, daemon assumptions, and server-side process managers with Android-compatible implementations.
4. Never silently expose an unported feature as functional. Features remain marked unavailable until their Android backend is implemented and tested.
5. Retain the upstream MIT license and attribution for reused code.

## Current implementation status

- [x] Native Android project shell and navigation.
- [x] Import JSON session and encrypt it using Android Keystore.
- [x] Embed CPython using Chaquopy.
- [x] Add Kurigram as the Telegram client dependency.
- [x] Add a local Python bridge which authenticates a Pyrogram/Kurigram session and retrieves the account profile.
- [ ] Port MLTB task/listener/status abstractions to a local task engine.
- [ ] Port Telegram message resolution and Telegram downloads.
- [ ] Port Telegram uploads, split handling, and progress reporting.
- [ ] Add Android foreground transfer service and persistent task storage.
- [ ] Port direct URL and yt-dlp downloads.
- [ ] Port Google Drive and rclone-compatible remote operations.
- [ ] Evaluate native Android replacements for aria2, qBittorrent, SABnzbd, JDownloader, FFmpeg, and archive tools.

**The current milestone only validates the embedded Python runtime and Telegram session. It is not yet a working mirror/leech engine, and the transfer buttons remain placeholders.** APK build and on-device Telegram authentication still need CI/device verification.

## Build

Open the repository in Android Studio and sync Gradle.

Requirements: JDK 17, Android SDK 35, Android Gradle Plugin 8.7.3, Gradle 8.9.

Build the debug APK with the Gradle wrapper after one is added, or use an installed compatible Gradle distribution:

```bash
gradle assembleDebug
```

Chaquopy documentation: https://chaquo.com/chaquopy/doc/current/android.html

## Upstream

- Source: https://github.com/anasty17/mirror-leech-telegram-bot
- License: MIT; the upstream license is retained in `UPSTREAM_MLTB_LICENSE`.
