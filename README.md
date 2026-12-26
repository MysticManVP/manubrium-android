# Manubrium for Android

A native Jellyfin client for phones, tablets and Android TV: the companion to
[Manubrium for desktop](https://github.com/MysticManVP/manubrium). Kotlin, Jetpack Compose and Media3.
Needs Android 8 or newer and Jellyfin server 10.9 or newer.

## Install

Get the APK from [Releases](https://github.com/MysticManVP/manubrium-android/releases/latest), open it on your phone and allow the install.
The app tells you in Settings when there is a newer version.

## Build

Needs JDK 17 or newer and the Android SDK (platform 37.2, build tools 37.0.0). Put the SDK's path in `local.properties`:

```
sdk.dir=/path/to/Android/sdk
```

```
./gradlew :app:assembleDebug        # app-debug.apk
./gradlew :app:testDebugUnitTest    # unit tests
./gradlew :app:assembleRelease      # optimized; see signing below
```

In a synced folder (OneDrive, Dropbox), send build output elsewhere with `manubrium.buildDir=C:/some/folder` in `local.properties`.

For a release, make a key once with `keytool`, keep it safe, and describe it in `keystore.properties`, or in a file
elsewhere that `manubrium.signing=` in `local.properties` points to
(`storeFile`, `storePassword`, `keyAlias`, `keyPassword`). Without one, the release is left unsigned; add `-Ptryout` to sign it with the debug key, for trying it out on your own device only. Neither file is ever committed. Android only
installs an update signed with the same key.

## How it plays

1. **Direct Play**: the original file, untouched
2. **Direct Stream**: the same file when only the container differs
3. **Transcode**: HLS, only when the server says this device can't decode the file

If direct play fails in the decoder, it switches to a transcode at the same position on its own. Changing the
audio track or subtitles keeps direct play. DTS and TrueHD are decoded in the app when there is no receiver to take them.
ASS subtitles are drawn with their own fonts and positions (libass), PGS and VobSub as the original images.

## Downloads

The original file, or a smaller version your server makes: the menu shows bitrate and size for each. Shows can be
downloaded by season, with or without what you have watched. A smaller version comes in 3-second pieces (HLS) that
are joined into one `.ts` file, so it can be paused and goes on where it was. It keeps one sound track, and text
subtitles as separate files. The server's own rules for downloading and converting always apply.

## Asking for movies and shows

On servers with the [Manubrium Requests](https://github.com/MysticManVP/jellyfin-plugin-manubrium-requests) plugin,
people who may request get an **Add** tab: popular titles, search and season picking. The app only talks to
Jellyfin; the plugin passes requests on to Seerr, which stays off the internet. Pictures there come from TMDB
(`image.tmdb.org`), which sees your IP address.

## Where things are

| | |
|---|---|
| Contracts between features | `core/Features.kt`, connected in `core/Graph.kt` |
| Jellyfin API and models | `core/JellyfinApi.kt`, `core/Models.kt` |
| Accounts, socket, downloads, watch together, remote control | `data/` |
| Playback engine and media session | `player/` |
| Player screen, gestures, seek bar | `ui/player/` |
| Screens | `ui/screens/`, shell in `ui/AppRoot.kt` |
| Widget, shortcuts, TV rows, alerts | `platform/` |

## License

[GPL-3.0](LICENSE)
