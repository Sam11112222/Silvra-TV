# Silvra TV (银映 TV)

[简体中文](README.md) | **English**

Android TV app for Android 9.0+ (minSdk 28). Package `xyz.sam1112220.silvra.tv`. Latest APK:
[Releases](https://github.com/Sam11112222/Silvra-TV/releases/latest).

`silvra-core/` is the shared Kotlin library (SMB / AList access, scanning, config file, players, remote protocol,
updater). The same module lives in the Silvra repository too; keep the two copies in sync when changing it.

## What it does

- Home (tvOS / VidHub style): the focused title's artwork fills the screen under layered gradient scrims, its full
  overview (title, year · rating · genre · type, 4K / Dolby Vision / Atmos / 5.1 badges, a 3–4 line synopsis) sits
  centred above one poster shelf with every movie and show — last watched first, then by watch history, then newest
  added. OK plays at once (resume point / last or first episode); long-press OK or Menu opens the detail and episode
  page; ▲ goes to the frosted navigation bar, ▼ back to the same poster.
- Libraries: SMB shares, and AList servers while the AList toggle is on. **Read only**: posters come from the folder
  (`poster.jpg`, `folder.jpg`, `<name>-poster.jpg`…), widescreen art from `fanart.jpg` / `backdrop.jpg` /
  `<name>-fanart.jpg` (the poster, shown sharp on the right, when there is none), else a placeholder; nothing is ever
  written to SMB or AList.
- Each folder is its own programme (no cross-folder grouping); unknown files show their raw file name.
- Settings: movie poster API (with the "Read directory config" toggle), feature and compatibility toggles, About.

## Toggles (all OFF after installing)

Poster API (text info only) · Read directory config · AList server · Phone remote control · FFmpeg software audio
decoding · Forced software video decoding · Audio passthrough · Multi-threaded download acceleration. A toggle that is off starts nothing: no remote server,
mDNS or foreground service, no AList client, no TMDB calls, no FFmpeg extension classes, no LibVLC native libraries.

## Playback

- Media3 1.3.1 with hardware video. With FFmpeg audio on, `org.jellyfin.media3:media3-ffmpeg-decoder:1.3.1+2`
  (`EXTENSION_RENDERER_MODE_ON`) decodes DTS, DTS-HD MA, TrueHD, AC3, E-AC3, MLP, FLAC, Opus to PCM. Checked from the
  AAR: decoders `dca`, `truehd`, `mlp`, `ac3`, `eac3`, `flac`, `opus` present, minSdk 21. Its video renderer is an
  experimental stub in this version, so:
- Software video (MPEG-2, VC-1, Hi10P…): `org.videolan.android:libvlc-all:3.6.5`, used when forced, or automatically
  at the same position when the TV has no hardware decoder and a software toggle is on.
- 5.1/7.1 → stereo: matrix downmix with dialogue boost, loudness leveller and soft limiter (`StereoDownmixProcessor`).
  Passthrough sends bitstreams to the receiver when it supports them.
- Live audio and subtitle switching; external subtitles pushed from the phone.

Not yet verified on a real TV: run the codec sample matrix (PROJECT_SPEC §8.5).

## Multi-threaded download acceleration (Settings → Multi-threaded playback acceleration)

When on, online HTTP/HTTPS videos (AList `/d/` links, direct links pushed from the phone) play through a local
127.0.0.1 proxy that fetches them over 1–64 independent HTTP/1.1 connections and hands the chunks to the player in
order. A `Range: bytes=0-0` probe comes first (no range support: direct playback); read-ahead is capped at 32–64 MB;
seeks cancel the old requests; 429 / 503 / timeouts back off exponentially. Set the thread count with the remote:
select "Concurrent threads", press OK, change it with ◀ ▶, then OK or Back; or pick a preset (2 / 4 / 8 / 12 / 16 /
32). Only online HTTP/HTTPS links are affected (SMB is skipped); very high thread counts can load the server or
trigger rate limiting. When off, the proxy is not used at all.

## Cloudflare Preferred IP (with the AList toggle on)

AList / OpenList sources can be marked "Behind Cloudflare Proxy (Orange Cloud)"; Settings → Cloudflare Preferred IP
then finds (or takes) a Cloudflare anycast IP for them. Same engine as the phone app (`silvra-core` `net/`): a custom
OkHttp `Dns` for the marked hostnames only, ExoPlayer on that client, LibVLC through the local proxy. Nothing is loaded
or tested until a server is marked or the screen is opened; Back stops a running scan.

## Remote receiver (PROTOCOL.md §2)

`_silvra-remote._tcp` with TXT records (`proto`, `app`, `ver`, `id`, `ws`), HTTP `POST /jsonrpc` and WebSocket
`/jsonrpc/ws` on port 47800 (47801–47809 if busy), 6-digit pairing, local-network clients only. Foreground service of
type `connectedDevice`. To let the phone start playback while Silvra TV is in the background, grant "Display over
other apps"; on TVs without that screen run once:

```powershell
adb shell appops set xyz.sam1112220.silvra.tv SYSTEM_ALERT_WINDOW allow
```

## Build

Requirements: JDK 17, Android SDK platform 34 (`local.properties` with `sdk.dir=…`, or `ANDROID_HOME`).

```powershell
$env:JAVA_HOME = "C:\path\to\jdk-17"
.\gradlew.bat :core:testDebugUnitTest :app:testDebugUnitTest :app:assembleRelease
```

Output: `app/build/outputs/apk/release/Silvra-TV-Modern-v<version>-release.apk`.

## Signing

Updates install only over an app signed with the same key. Release builds read `keystore.properties`
(gitignored; copy [`keystore.properties.example`](keystore.properties.example)) and use the keystore it points to.
Keep the `.jks` file and its password outside the repository and backed up: losing them means users must uninstall
before they can install a new build. Without `keystore.properties`, release builds fall back to the local debug key so a
fresh clone still builds (such APKs cannot update a released app).

## In-app updates (GitHub Releases)

Settings → **检查更新** (Check for updates) shows the installed version (`当前版本: vX.Y.Z`) and checks this
repository's latest release; the app also checks silently once per session at start-up. When `tag_name` is newer than
the installed `versionName`, it offers **立即更新** / **稍后再说** (Update now / Later), downloads the `.apk` asset with
live progress (`正在下载更新... XX%`), checks that it is a complete APK of this app with a higher `versionCode`, and
opens the system installer (FileProvider `content://` URI; on Android 8+ it first opens "install unknown apps" for this
app). Every dialog is fully usable with the D-pad.

The source is set in [`app/src/main/java/xyz/sam1112220/silvra/tv/UpdateConfig.kt`](app/src/main/java/xyz/sam1112220/silvra/tv/UpdateConfig.kt):
`GITHUB_OWNER`, `GITHUB_REPO`, and optional `API_MIRROR` / `DOWNLOAD_MIRROR` prefixes for networks that cannot reach
GitHub directly. The repository must stay **public** so the API works without a token.

### Publishing a release

1. Bump `appVersionName` **and** `appVersionCode` at the top of `app/build.gradle.kts` (Android only installs a
   higher `versionCode`; the updater compares the tag with `versionName`).
2. Build with the release key (see *Signing*): `.\gradlew.bat assembleRelease`.
3. Create the release with the APK as an asset; the tag must be `v` + `versionName`:

```powershell
gh release create v1.0.1 "app/build/outputs/apk/release/Silvra-TV-Modern-v1.0.1-release.apk" --repo Sam11112222/Silvra-TV --title "v1.0.1" --notes "What changed"
```

The release notes become the **更新日志** (release notes) shown in the app. Drafts and pre-releases are ignored by the
updater.

## Install on a device

```powershell
adb connect <device-ip>:5555
adb install -r "Silvra-TV-Modern-v1.0.0-release.apk"
```

## Related repositories

- [Silvra](https://github.com/Sam11112222/Silvra) — phone app (Android 9+): library manager, poster backfill, TV remote.
- [Silvra-TV](https://github.com/Sam11112222/Silvra-TV) — Android TV app (Android 9+).
- [Silvra-TV-Legacy](https://github.com/Sam11112222/Silvra-TV-Legacy) — Android TV app for Android 4.4+.

Suite contracts: [`docs/PROJECT_SPEC.md`](docs/PROJECT_SPEC.md) and [`docs/PROTOCOL.md`](docs/PROTOCOL.md).
