# MLB Manager (Android)

An Android companion app for https://github.com/anasty17/mirror-leech-telegram-bot.

## Project direction

This is a native Android controller, not a second copy of the Python download engine. The MLTB bot continues to run on its existing host. The Android app provides a mobile interface for sending commands and viewing task/status messages.

### Architecture decisions

- Standalone Android APK; no additional application server.
- Telegram user-account MTProto connection (Telethon integration planned).
- Session imported at runtime from JSON; never bundle a session string in the APK.
- Encrypt the imported session at rest using a key protected by Android Keystore.
- Keep MLTB's existing Python bot and download engines on the bot host.

## Current status

The repository contains the initial Kotlin + Jetpack Compose Android project shell:
- Transfer, Tasks, and Settings navigation.
- Initial transfer action layout.
- Session import entry point placeholder.

The Telegram transport and task parsing are not connected yet. Buttons are UI scaffolding and do not start real MLTB jobs in this initial commit.

## Planned implementation phases

1. Add secure JSON session import and Android Keystore-backed storage.
2. Integrate Telethon through an embedded Python runtime and implement login/session validation.
3. Add a command client for MLTB commands such as mirror, leech, clone, status, cancel, ytdl, and others.
4. Parse bot replies and inline keyboard callbacks for quality selection, file selection, and destination selection.
5. Build live task cards with progress, speed, ETA, and supported cancellation controls.
6. Add settings for default destination, upload options, and task preferences.

## Build

Open the repository in Android Studio and sync Gradle.

Requirements: JDK 17, Android SDK 35, Android Gradle Plugin 8.7.3.

Build the debug APK with the Gradle wrapper command: ./gradlew assembleDebug

## Upstream capabilities

MLTB supports direct links, torrents, Google Drive, Telegram, rclone remotes, yt-dlp, Gallery-dl, JDownloader, Usenet, queueing, archives, RSS, and task status monitoring. The mobile controller will expose these progressively through the bot's existing command and reply workflows.

## License

The upstream project is licensed under MIT. This Android application is a separate companion project; retain upstream attribution when reusing upstream code or assets.
