# Silvra (银映) — Project Specification

Status: **FROZEN for Step One** (2026-11-24). Changes after this point need the owner's explicit approval.
Cross-device contracts (config file, remote control) live in [PROTOCOL.md](PROTOCOL.md) and are equally binding.

Keywords: **MUST** / **MUST NOT** are non-negotiable. **SHOULD** is the default unless a recorded reason says otherwise.

---

## 0. Directory layout

| Path | Purpose | Rule |
|---|---|---|
| `NasPosterTV/` | Original v1 source | **Frozen backup. Never modified.** |
| `NasPosterTV-1.1.0.apk` | Original v1 build | **Frozen backup. Never modified.** |
| `tv-legacy/` | Silvra TV Legacy (minSdk 19) | Exact copy of `NasPosterTV/` made 2026-11-24, upgraded **incrementally** |
| `tv-modern/` | Silvra TV (minSdk 28) | New project |
| `mobile-app/` | Silvra mobile app (minSdk 28) | New project |
| `apk-builds/` | Final release APKs only | Exactly the three files in section 1 |
| `silvra-core/` | Shared Kotlin library of `tv-modern` and `mobile-app` (added in Step Three, as allowed below) | minSdk 28; read-only towards libraries; never used by `tv-legacy` |
| `PROJECT_SPEC.md`, `PROTOCOL.md` | This spec and the cross-device contracts | Root level |

Each app is its own Gradle project (own `settings.gradle`, own wrapper). The apps share **no Gradle module**; they share only the contracts in PROTOCOL.md. (A shared Kotlin module between `tv-modern` and `mobile-app` is allowed later only if both stay minSdk 28; `tv-legacy` never depends on it.)

---

## 1. Naming, identity and versions

| | mobile-app | tv-modern | tv-legacy |
|---|---|---|---|
| English name | **Silvra** | **Silvra TV** | **Silvra TV Legacy** |
| Chinese name | **银映** | **银映 TV** | **银映 TV 旧版** |
| Output APK | `Silvra-Mobile.apk` | `Silvra-TV-Modern.apk` | `Silvra-TV-Legacy-Android4.4.apk` |
| applicationId | `xyz.sam1112220.silvra` | `xyz.sam1112220.silvra.tv` | `xyz.sam1112220.silvra.tv.legacy` |
| Java/Kotlin namespace | `xyz.sam1112220.silvra` | `xyz.sam1112220.silvra.tv` | `com.nasposter.tv` (unchanged, see 2.1) |
| minSdk | 28 | 28 | 19 |
| Initial versionName / versionCode | 1.0.0 / 1 | 1.0.0 / 1 | 2.0.0 / 3 (successor of NasPosterTV 1.1.0 / 2) |
| Language / UI | Kotlin, Jetpack Compose, Material 3 | Kotlin, Compose for TV (`androidx.tv:tv-material`) + Material 3 | Java 8, framework widgets (as v1) |

- **Launcher names**: `app_name` in `res/values/strings.xml` (English) and `res/values-zh/strings.xml` (Chinese). The system picks the label from the device language. `values-zh` covers zh-CN, zh-TW and zh-HK; no other locales are required for v1.
- **Why a new applicationId for Legacy**: installing it never overwrites the v1 app or inherits v1's stored settings (v1 stored `fetchMetadata=true`), so a fresh install is a true clean baseline (section 7). v1 and Legacy can be installed side by side.
- **About** (section 9) shows the exact localized app name plus `versionName` read at runtime from `PackageManager` (never a hard-coded string).
- **Signing**: one release keystore for the suite, stored outside the project folders (path supplied by the owner at build time). It is never committed or copied into the repo. Until it exists, builds use the debug key and are labelled as such.
- **Build env** (from v1 README): JDK 17 (`JAVA_HOME`), Gradle wrapper per project. Release APKs are copied and renamed into `apk-builds/`.

---

## 2. tv-legacy — incremental upgrade of NasPosterTV

### 2.1 Rules

- Upgrade **in place** on the copied v1 code. No rewrite. Keep the v1 package `com.nasposter.tv`, class structure, simple UI (poster `GridView`, detail screen, setup screen, player overlay) and remote-control interactions (OK = play/pause, ◀▶ seek, ▲ progress, ▼ audio track, Back saves position).
- Keep v1's proven pieces as they are: jcifs-ng SMB client (`SmbSource`), library scanner, `StreamProxy` (localhost HTTP range proxy feeding `VideoView`), `MediaProbe` + `CodecRules` decoder check, `ImageLoader`, `Positions` resume.
- Rename app to Silvra TV Legacy / 银映 TV 旧版 (`app_name` in both string files; `applicationId` per section 1).
- No AndroidX UI, no Compose, no image/QR libraries. Memory is the constraint on Android 4.4.2.

### 2.2 Mandatory removal: v1 poster download + write-back

v1 downloads missing posters from TMDB and writes them (and `index.json`) back to the SMB share. This is the crash source and MUST be removed completely. Poster handling becomes **strictly read-only**. Concretely (paths relative to `tv-legacy/app/src/main/java/com/nasposter/tv/`):

| Location | v1 behaviour | Required change |
|---|---|---|
| `NasConfig.java:20` and `:32` | `fetchMetadata` defaults to **true** | Replaced by the poster-API toggle, default **false** |
| `MainActivity.java:339-419` (`startMetadata`, `MetaTask`) | Starts the TMDB fetch after every scan | Never fetches poster images; runs only when the poster-API toggle is on, and then only text metadata |
| `MetadataFetcher.java:92-145` (`fetchMissing`) → `:169-191` (`saveMatch`), esp. `:183-189` | `tmdb.poster(...)` downloads the JPEG, `store.savePoster(...)` writes it | Poster download and `savePoster` call removed |
| `MetadataStore.java:95-113` (`save`), `:159-163` (`savePoster`), `:211-247` (`writeNas`: `mkdirs`, `.part` write, rename, `.bak` delete) | Creates `.nasposter/` and writes `index.json` + `*.jpg` onto the share | All SMB write paths removed. The class keeps only read-only loading |
| `DetailActivity.java:59-61, 129-243` ("Fix info" → `choose` → `saveMatch` + `store.save()`) | Manual re-match downloads a poster and writes the share | No SMB writes. Kept only behind the poster-API toggle, text metadata stored in app-private storage |
| `SetupActivity.java:104-113` | Live TMDB key test on every save | Only when the poster-API toggle is on |
| `App.java:12` (`Net.init`) | TLS/root-CA setup at every start | Only when a module that needs HTTPS is enabled (zero-init rule, 7.3) |

Read-only poster sources kept for Legacy (in priority order): image next to the video or in the folder (v1 `DIR_POSTERS` list, `<name>-poster.jpg`, `<name>.jpg`, …), then any poster already present in a v1 `.nasposter/` folder (read only, via `index.json`), then the plain-tile placeholder with the title.

### 2.3 Legacy playback

- Baseline (default): v1 path unchanged — `StreamProxy` → `VideoView`/`MediaPlayer` with the TV's hardware decoders.
- Optional software engine (sections 8 and 7): loaded only when "FFmpeg software audio decoding" or "Forced software video decoding" is on.
- HTTP(S) streams (AList, or URLs pushed from the phone): `VideoView.setVideoURI(Uri, Map headers)` is not public on API 19, so `StreamProxy` is extended to accept `http(s)` upstreams as well as `smb://`, forwarding the required request headers and range requests and following redirects; `VideoView` always plays the `127.0.0.1` proxy URL. This proxy code path is part of the AList / remote modules and stays unused while those toggles are off.
- External subtitles on the baseline path are drawn by a small in-app overlay (SRT/VTT parsed in Java, cues shown in a `TextView` over the video; ASS/SSA reduced to plain text). `MediaPlayer.addTimedTextSource` is not relied on.

---

## 3. Media sources: SMB and AList only

All three apps mount exactly two source kinds. Nothing else.

1. **SMB** (SMB1 fallback to SMB 3.1.1): host, share, optional sub-folder, optional domain/user/password, guest allowed. Legacy keeps jcifs-ng 2.1.10. Modern apps SHOULD use jcifs-ng too (one proven SMB stack across the suite); smbj is the fallback only if a blocker is found.
2. **AList URL** (AList v3 and API-compatible forks such as OpenList): base URL (http or https), optional AList username/password or token (AList's own server credentials, the same kind of credential as an SMB password — not a Silvra account), optional root path inside AList.

Hard boundary:
- All cloud drives (123Pan / 123云盘 and any other) are reached **only through the user's own AList server**. The apps MUST NOT include any third-party cloud-drive SDK, native cloud-drive API, OAuth flow or separate cloud-drive login.
- AList access uses only AList's standard HTTP API (`/api/fs/list`, `/api/fs/get`, `/api/fs/search`, `/api/fs/mkdir`, `/api/fs/rename`, `/api/fs/put`, `/api/fs/remove`, `/api/fs/move`, `/api/fs/copy`, `/api/auth/login`) or AList's WebDAV endpoint (`/dav/`).
- **Playback link**: always AList's own download path `/d/<path>?sign=<data.sign from /api/fs/get>` (no `sign` parameter when the server has signing off). Never a cloud drive's `raw_url`: those expire within minutes (e.g. 123Pan) and break pause/seek. If a `/d/` link later returns 401/403, refresh it with `/api/fs/get` once and retry. Clients never forge signatures.
- **AList adapter rules** (all apps): check both the HTTP status and the JSON `code` (success = `200`). A `message` containing "object not found" / "not found" (AList returns this as code 500, often with HTTP 200) maps to *file not found*, which is never shown as an error where a missing file is normal (e.g. the config file). `/api/fs/put` sends the destination in a `File-Path` header **URL-encoded as UTF-8**, `Content-Type: application/octet-stream`, `Content-Length`, and `As-Task: false` so the call returns only after the file exists; if the server still answers with a task, poll the upload task until done before any rename. `/api/fs/rename` takes `{"path": <full path>, "name": <bare new filename>}`.
- **mobile-app** may browse, create folders, upload, modify (overwrite), rename, move and delete inside the AList virtual filesystem. **TV apps** only list and read.
- **Friendly errors, never a crash**: AList returns errors as JSON `{code, message}` (often with HTTP 200). Any rate limit (HTTP/JSON 429, "rate limit", "too many requests", 频繁), read-only/forbidden (403, "read only", "not allowed", "permission"), auth (401), storage-offline/5xx, timeout or malformed response from AList or from the underlying drive MUST map to a short localized message (e.g. "123云盘 is limiting requests. Try again in a minute.") shown as a non-blocking snackbar/toast or inline row. Every network call is wrapped; no exception may reach the UI thread uncaught.

---

## 4. No login; settings; unified plain-text config file

- None of the apps has user accounts, sign-up or login. All API settings live in each app's **Settings**.
- **Mobile OOBE** on first launch: welcome → add media source(s) (SMB/AList, with connection test) → choose the movie directory per source → optional APIs (poster API, AI API, subtitle providers) → first scan and parse → generate and upload the config file. Every API step is skippable.
- The config file (filename, schema and fallback rules in **PROTOCOL.md §1**) is **plain-text UTF-8 JSON, unencrypted in v1**, uploaded to the root of each connected movie directory. It holds both:
  1. the API configuration section, and
  2. the folder-and-filename keyed episode metadata cache (season, episode, special/SP flag, clean display title).
- Upload failure (read-only share, AList 403/429, offline) MUST be **non-blocking**: a notice, a local copy kept in app storage, retry on next change or launch.
- Readers: mobile-app always; tv-modern and tv-legacy **only when their "Read directory config" toggle is on** (default off).
- **Deleted, missing, truncated or malformed file**: no app may crash. Each falls back to scanning the current folder directly (films, videos, series). Mobile re-parses and regenerates the file. TVs never write it.

---

## 5. Posters: responsibility split

| | mobile-app | tv-modern | tv-legacy |
|---|---|---|---|
| Fetch missing posters from poster API | **Yes** | **No** | **No** |
| Sanitise filename and upload poster to SMB/AList | **Yes** | **No** | **No** |
| Display posters already in the directory | Yes | Yes (read-only) | Yes (read-only) |
| Missing poster | Fetch (if API configured) else placeholder | Default placeholder | Default placeholder (v1 title tile) |

- Mobile poster upload target: `poster.jpg` inside the programme/movie folder; for a movie that shares its folder with other movies, `<video base name>-poster.jpg` next to the video (both names are already recognised by the v1 scanner). Names are sanitised: remove `\ / : * ? " < > |` and control chars, trim trailing dots/spaces, avoid Windows reserved names (`CON`, `NUL`, `COM1`…), cap at 200 UTF-8 bytes, NFC-normalise. Existing images are never overwritten unless the user chooses "Replace poster".
- Uploads are atomic (temp name, then rename) and non-blocking; failures produce the friendly notices of section 3.
- **TV poster-API toggle (default off)**: when the owner enables it, the TV may look up **text metadata only** (title, year, plot, rating, genres) for display, cached in app-private storage. TVs never download, cache, write or upload poster images from the API.

---

## 6. Folder-based episode recognition and optional AI

- No clustering or guessing across folders. The user puts every episode of one series/variety show in one folder. **All videos in a folder are episodes of that folder's programme**; a folder with a single video (or with `Season N` children for series) follows the v1 movie/series layout.
- Per file, extract: season number, episode number, special/SP flag (SP, OVA, OAD, 特别篇, 番外, 花絮, `Specials`/`Season 0`), optional part (CD1/CD2), and a clean display title. Results go into the config file (PROTOCOL.md §1).
- **Unrecognised → show the raw filename.** Never invent numbers.
- **Mobile Settings → AI parsing (optional)**: OpenAI-compatible API — Base URL, API Key, optional model name (default left to the provider if empty). Built-in system prompt (shipped in code, not user-editable in v1) that:
  - gets the folder name plus a batch of up to 100 filenames,
  - requires a single JSON object `{"items":[{"file":…,"season":int|null,"episode":int|null,"special":bool,"specialLabel":str|null,"part":int|null,"title":str|null,"confidence":0-1}]}`, no prose,
  - forbids guessing (null when unsure) and requires echoing filenames byte-for-byte.
  Requests use `response_format: {"type":"json_object"}` when the endpoint accepts it, otherwise strict prompt + tolerant parsing. The response is validated against the schema; invalid/missing items fall back to local rules for that file only; timeout 30 s; failures are silent (local rules apply) with one notice per session.
- **Local rules (default when AI is unconfigured)**: the v1 `TitleParser` patterns (S01E02, 1x02, 第N集/话/期, EP02, [02], leading 01) extended with: Chinese numerals (第十二集), 第N季, `S01 E02`, `E02-E03` double episodes (first number + part), dated variety episodes (`20241102`, `2024.11.02`, `期`) ordered by date, SP/OVA/特别篇 detection, CD/Part numbers, junk-token stripping. Each rule is unit-tested with Chinese and English samples.
- TVs never run AI parsing. With "Read directory config" off they use their own local rules; with it on they use the file's entries and fall back to local rules for files it does not list.

---

## 7. TV feature toggles (tv-legacy and tv-modern only)

The toggle system exists **only in the two TV apps**. mobile-app has no feature toggles.

### 7.1 Default states on a fresh install

| Feature | tv-legacy | tv-modern | Default |
|---|---|---|---|
| SMB browsing | ✔ | ✔ | **ON** (baseline) |
| Read-only display of existing directory posters | ✔ | ✔ | **ON** (baseline) |
| Native system video playback | ✔ (`VideoView`/`MediaPlayer`) | ✔ (Media3 ExoPlayer, MediaCodec renderers only, extensions off) | **ON** (baseline) |
| Poster API (text metadata) | ✔ | ✔ | **OFF** |
| Read directory config (unified JSON) | ✔ | ✔ | **OFF** |
| AList mounting | ✔ | ✔ | **OFF** |
| Mobile remote control service (Kore-style) | ✔ | ✔ | **OFF** |
| FFmpeg software audio decoding | ✔ | ✔ | **OFF** |
| Forced software video decoding | ✔ | ✔ | **OFF** |
| Audio passthrough | — | ✔ | **OFF** |

Baseline features are the v1 features and are not toggles. Every feature added later is also **OFF by default**.

### 7.2 Behaviour

- Toggles live in Settings, are stored in `SharedPreferences` (`features` file), read synchronously at startup, and take effect on the next relevant action (the remote service starts/stops immediately; player engine changes apply to the next playback).
- Enabling "Read directory config" or "Poster API" shows one line saying what it does. No other confirmation dialogs.

### 7.3 Zero-initialisation rule

When a toggle is off, its module MUST do **nothing**: no class loading of the module's entry points, no `System.loadLibrary`, no threads, no executors, no sockets, no NSD/mDNS registration, no broadcast receivers, no `Application.onCreate` work, no `ContentProvider`/`androidx.startup` initializers. Implementation rules:
- Each optional module is reached only through one gate class (`Features.isOn(X)` then a lazy holder); no static initialisers in shared classes reference module classes.
- Native libraries (LibVLC / FFmpeg) are loaded only inside the engine's lazy factory on first playback with the toggle on.
- Media3 `DefaultRenderersFactory` uses `EXTENSION_RENDERER_MODE_OFF` unless a software toggle is on, so no extension class is loaded reflectively.
- No AndroidX Startup / auto-initialising libraries in manifests of optional modules (remove merged providers via `tools:node="remove"` where needed).
- Legacy verification: with all toggles off, heap and thread count after start MUST NOT exceed v1 1.1.0 on the same TV (measured with `adb shell dumpsys meminfo` and thread list).

### 7.4 No safe mode

No safe-mode, crash counters or automatic circuit-breakers. Reinstalling restores the clean baseline. (Ordinary error handling — try/catch, friendly messages — is still required everywhere.)

---

## 8. Playback and full-format audio/video decoding

### 8.1 Required formats (all three apps, once the software toggles are on for TVs; always available on mobile)

Audio with sound: **DTS, DTS-HD MA, Dolby TrueHD, Atmos, AC3, E-AC3, MLP, FLAC, Opus** (plus AAC, MP3, Vorbis, PCM, ALAC). Atmos plays as its TrueHD/E-AC3 channel bed (object metadata is not rendered without passthrough). Video: hardware first; anything the hardware cannot decode (e.g. **MPEG-2**, VC-1, Hi10P on old SoCs) falls back to software.

### 8.2 Engines (prebuilt Maven artifacts only)

**Never compile FFmpeg C/C++ (no NDK/CMake build of FFmpeg).** Only prebuilt AARs from Maven Central / Google Maven.

| App | Primary | Fallback (only if dependency conflict or format gap is proven) |
|---|---|---|
| mobile-app, tv-modern (minSdk 28) | **Audio**: `androidx.media3` ExoPlayer + prebuilt FFmpeg audio extension `org.jellyfin.media3:media3-ffmpeg-decoder` (version prefix MUST equal the Media3 version; audio-only) or `io.github.anilbeesetti:nextlib-media3ext`; `DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON` when software audio is enabled (mobile: always). **Software video**: nextlib's FFmpeg video renderer **only if** its prebuilt decoder list covers MPEG-2 and VC-1; otherwise a second engine, `org.videolan.android:libvlc-all` 3.x, used per file (see 8.3) | `org.videolan.android:libvlc-all` 3.x for everything |
| tv-legacy (minSdk 19) | `org.videolan.android:libvlc-all` 3.x — the newest 3.x release whose AAR manifest declares `minSdkVersion ≤ 19` (newer 3.x lines may require API 21; the gate below decides the exact version); ABI-filtered to `armeabi-v7a` (+ `arm64-v8a`, `x86` only if a target TV needs it) | None assumed. An ExoPlayer 2.x prebuilt FFmpeg audio extension is used only if the gate proves one exists for API 19; if not, LibVLC is mandatory |

Media3's own prebuilt software video decoders cover only VP9/AV1; the Jellyfin FFmpeg artifact is audio-only. So MPEG-2/VC-1/Hi10P software video on the modern apps comes from nextlib (if verified) or LibVLC — never from the Jellyfin artifact.

Rationale for Legacy: LibVLC covers both FFmpeg software audio and software video (MPEG-2) in one prebuilt package and stays fully unloaded while both toggles are off. The v1 `VideoView` path remains the default.

**Dependency gate before adopting any engine version**: confirm on Maven Central that the artifact exists, read its AAR `AndroidManifest.xml` minSdk, confirm the decoder list includes every codec in 8.1 (DTS/`dca`, `truehd`, `mlp`, `ac3`, `eac3`, `flac`, `opus`), and run the codec sample matrix (8.5). Record the chosen version and evidence in the app README.

### 8.3 Routing

- Video: hardware MediaCodec first; software when the device has no decoder for the codec/profile, or always when "Forced software video decoding" is on. Modern apps decide per file before playback (from the container's track formats against `MediaCodecList`): hardware-decodable → Media3; not decodable, or forced-software on → the verified software-video engine (nextlib FFmpeg video renderer or LibVLC). A Media3 `DecoderInitializationException` at start also retries once on the software engine.
- Audio: platform decoder if the device supports the track; otherwise FFmpeg → PCM (`EXTENSION_RENDERER_MODE_ON` puts FFmpeg after the platform decoders). Passthrough (tv-modern only, toggle) sends AC3/E-AC3/DTS/TrueHD bitstreams to HDMI only when `AudioCapabilities` reports support; otherwise decode to PCM. With passthrough off, the sink is forced to PCM.
- Legacy with software toggles on: plays through LibVLC (with `--codec`/hardware-decoding options set from the forced-software toggle); with both off, the v1 path.

### 8.4 Downmix, loudness and dialogue

When a 5.1/7.1 track is output as 2.0:
- Downmix matrix (ITU-R BS.775 style): L' = L + 0.707·C + 0.707·Ls (+0.707·Lb), R' symmetric, LFE dropped by default; then normalised so no sample clips.
- **Dialogue boost**: centre weight raised (user setting: Off / Low ≈ +3 dB / High ≈ +6 dB, default Low on mobile and tv-modern).
- **Loudness normalisation**: short-term RMS-based gain toward ≈ −16 LUFS-equivalent with a look-ahead peak limiter (no pumping on quiet scenes), on by default for downmixed output.
- Media3: implemented as a custom `AudioProcessor` chain in `DefaultAudioSink` (channel mixing + gain + limiter). LibVLC (Legacy): VLC's stereo downmix plus `normvol` / `compressor` audio filters and a speech-band `MediaPlayer.Equalizer` preset for dialogue boost.

### 8.5 Live track switching and verification

- Multi-track audio and subtitle switching during playback without restarting the stream (Media3 `TrackSelectionOverride`; LibVLC `setAudioTrack`/`setSpuTrack`; v1 `MediaPlayer.selectTrack` kept for the baseline path).
- Codec sample matrix (short clips): DTS 5.1, DTS-HD MA 7.1, TrueHD 7.1, TrueHD Atmos, AC3 5.1, E-AC3 Atmos, MLP, FLAC 5.1, Opus, MPEG-2 1080i, H.264 Hi10P, HEVC Main10, multi-audio MKV with ASS/PGS/SRT subs. Each app must play every clip with sound and correct downmix before release.

---

## 9. About section (mandatory, bottom of Settings in all three apps)

Exact content:

```
<localized app name>  <versionName>
Developer: Sam (Sam1112220)
Personal Blog: https://blog.sam1112220.xyz
Sam1112220的个人空间 - 哔哩哔哩: https://b23.tv/TxObfuq
```

- The Bilibili link's display label is exactly **`Sam1112220的个人空间 - 哔哩哔哩`** (same in English and Chinese UIs). Field captions ("Developer", "Personal Blog") are localized; the values are not.
- **mobile-app**: a Material 3 card. Tapping a link opens it (`ACTION_VIEW`; the b23.tv link opens the Bilibili app if installed, else the browser). Long-press or a copy icon copies the URL to the clipboard with a confirmation snackbar.
- **tv-modern**: focusable rows with visible D-pad focus; opening a link is wrapped in `try/catch (ActivityNotFoundException | SecurityException)` → toast "No browser installed" plus the URL shown on screen.
- **tv-legacy**: plain text only, no image or QR libraries. Link-opening intent wrapped in `catch (Throwable t)` → brief toast, never a crash.

---

## 10. Device roles and visual design

### 10.1 TV apps (both)
Lightweight: smooth browsing and playback. Settings contain **only**: media sources (SMB, plus AList when its toggle is on), poster API section (with the "Read directory config" toggle), feature toggles, About. **Not on TV**: subtitle search, library-wide search, AI parsing, file management. (Legacy keeps v1's existing in-wall title filter, which is a v1 baseline interaction, not library-wide search.)

### 10.2 mobile-app (all heavy features)
- Library across all SMB and AList sources, VidHub-like layout (poster wall home, continue watching, movies / series / variety tabs, detail page with episode list and season picker) in **Material Design 3** (dynamic color on Android 12+, light/dark).
- **Library-wide search** across every source: instant search over the cached index (titles, original titles, filenames, folder names, pinyin initials for Chinese), plus AList `/api/fs/search` when the server's index is enabled.
- **Subtitle engine** (automatic and manual, multi-source, better than VidHub):
  - Sources: embedded tracks; sidecar files in the folder (`.srt .ass .ssa .vtt .sub/.idx .sup`, with language suffix matching); OpenSubtitles.com REST API (hash + query search, user's own API key); SubDL API (user key); Assrt/射手 API (user token). Each provider is optional and configured in Settings; a disabled/failed provider never blocks others.
  - Ranking: file hash match → TMDB/IMDb id + season/episode → release-name similarity (group, source, resolution, duration) → preferred languages (default 简体中文, 中英双语, English) → format (ASS > SRT) → downloads/rating.
  - Automatic: on playback start, pick the best match if no suitable embedded/sidecar track exists. Manual: list with source, language, score; preview first lines; select.
  - Processing: charset detection (UTF-8/GBK/GB18030/Big5/UTF-16) → UTF-8; simplified↔traditional conversion option; bilingual merge option; timing offset adjustment saved per file; optional "save next to video" upload as `<video base>.<lang>.<ext>` (sanitised, non-blocking).
- **Poster fetching and upload** (section 5), **AI/local episode parsing** (section 6), **AList/SMB file management** (section 3).
- **TV remote** section modelled on Kore for Kodi: device list with auto-discovery and manual IP/port + connection test; now-playing card; play/pause, seek bar, ±10/±30 s, volume, previous/next episode, audio and subtitle track pickers; D-pad pad (up/down/left/right/OK/back/home/menu/info); "Play on TV" from any movie/episode. Protocol in **PROTOCOL.md §2**.

### 10.3 Visual design
- **mobile-app**: closely mirrors VidHub's layout and information hierarchy, in Google Material Design 3 styling (own Silvra brand colour, no VidHub assets, icons or artwork).
- **tv-modern**: polished, contemporary; VidHub-style poster wall (large hero/backdrop for the focused title, rows of posters, scale+glow focus) built with Material Design for TV components; 10-foot typography; full D-pad focus management.
- **tv-legacy**: keeps the original simple NasPosterTV look.

---

## 11. Engineering standards (all apps)

- Strict UTF-8 for all file I/O, JSON, network bodies and subprocesses; SMB/AList paths with spaces and non-ASCII (Chinese) names handled and NFC-normalised for keys.
- No crash paths: every network/SMB/AList/JSON/decoder call is wrapped; background work never touches views; dialogs shown only while the activity is alive.
- No placeholder stubs or TODOs in delivered code; no secrets in code or repo; API keys only in Settings (and in the plain-text config file by the owner's explicit v1 decision).
- Release builds: R8 enabled on modern apps with keep rules for Media3 extensions/LibVLC/JSON models; Legacy stays unminified unless measured safe.
- Tests: unit tests for title/episode parsing, config file parse/fallback, filename sanitising, AList error mapping, JSON-RPC encoding; the codec matrix (8.5) on real devices.
- Step order after this one: (2) tv-legacy upgrade, (3) mobile-app, (4) tv-modern, (5) integration (config file + remote) and release APKs — unless the owner chooses otherwise.

---

## 12. Open points for the owner (do not block Step One)

1. TV "Poster API": this spec reads it as **text metadata only** (no poster images ever fetched on TV), to honour "strictly read-only for posters". Confirm.
2. The config file stores API keys (poster, AI, subtitle) in plain text on the share, as requested for v1. Confirm that subtitle-provider keys belong there too.
3. New applicationIds (section 1) instead of keeping `com.nasposter.tv` for Legacy. Confirm.
4. The remote service uses a one-time pairing code (PROTOCOL.md §2.3) so other devices on the LAN cannot start playback; it is not an account. Confirm or drop.
