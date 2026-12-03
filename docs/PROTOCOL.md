# Silvra (银映) — Cross-Device Protocol

Status: **FROZEN for Step One** (2026-11-24). Companion to [PROJECT_SPEC.md](PROJECT_SPEC.md).

Two contracts:
1. **Unified library config file** — a plain-text JSON file in each movie directory (written by the mobile app, optionally read by the TV apps).
2. **LAN remote control** — the mobile app controls the TV apps, modelled on Kore controlling Kodi.

Protocol version for both: **1**. All text is UTF-8. JSON follows RFC 8259.

---

## 1. Unified library config file

### 1.1 Location and name

- Filename: **`silvra-library.json`**
- Location: the **root of each connected movie directory** (the folder chosen as the library root of an SMB or AList source). One file per library root. A sub-folder never has its own file.
- Encoding: UTF-8, no BOM written (readers MUST accept and skip a BOM). Unencrypted plain text (v1 decision). Pretty-printed with 2-space indent so it can be edited by hand.
- Size cap: readers MUST refuse files larger than **16 MiB** (treated as malformed, 1.6).
- All scanners (all three apps) MUST ignore `silvra-library.json`, `silvra-library.json.*.tmp`, `silvra-library.json.bak` and `silvra-library.json.corrupt` when listing videos.

### 1.2 Who reads and writes

| App | Reads | Writes |
|---|---|---|
| mobile-app | Always | **Only writer.** Creates, updates, regenerates |
| tv-modern | Only when the "Read directory config" toggle is ON (default OFF) | Never |
| tv-legacy | Only when the "Read directory config" toggle is ON (default OFF) | Never |

### 1.3 Top-level schema

```json
{
  "format": "silvra-library",
  "schemaVersion": 1,
  "minReaderVersion": 1,
  "generator": { "app": "Silvra", "version": "1.0.0", "device": "Pixel 8" },
  "updatedAt": "2026-11-24T09:30:00Z",
  "api": { ... },
  "folders": { ... }
}
```

| Field | Type | Req. | Meaning |
|---|---|---|---|
| `format` | string | yes | Always `"silvra-library"`. Anything else → malformed |
| `schemaVersion` | int | yes | Version the writer used. v1 writes `1` |
| `minReaderVersion` | int | yes | Lowest reader version that can use the file safely. A reader whose supported version is lower MUST ignore the whole file (1.6) |
| `generator` | object | no | Writer app/version/device; informational |
| `updatedAt` | string | yes | ISO-8601 UTC timestamp of the last write |
| `api` | object | no | API configuration (1.4). Missing → no API settings shared |
| `folders` | object | no | Episode/metadata cache (1.5). Missing → nothing cached |

Unknown fields at any level MUST be ignored by readers and MUST be preserved by the mobile app when it rewrites the file (forward compatibility).

### 1.4 `api` section

```json
"api": {
  "poster": {
    "provider": "tmdb",
    "apiKey": "<TMDB v3 key or v4 read token>",
    "language": "zh-CN",
    "baseUrl": "https://api.themoviedb.org/3",
    "imageBaseUrl": "https://image.tmdb.org/t/p/"
  },
  "ai": {
    "baseUrl": "https://api.example.com/v1",
    "apiKey": "<key>",
    "model": ""
  },
  "subtitles": {
    "preferredLanguages": ["zh-Hans", "zh-Hant", "en"],
    "opensubtitles": { "apiKey": "<key>" },
    "subdl": { "apiKey": "<key>" },
    "assrt": { "token": "<token>" }
  }
}
```

Rules:
- Every key inside `api` is optional; an empty string means "not configured".
- `poster.provider` v1 value: `"tmdb"`. `baseUrl`/`imageBaseUrl` may point to a user's TMDB-compatible proxy.
- `ai` is an OpenAI-compatible endpoint: `baseUrl` is the API root (requests go to `<baseUrl>/chat/completions`); `model` empty = provider default.
- **Never written to this file**: SMB passwords, AList passwords/tokens, subtitle-provider passwords, any Silvra device pairing token. Only API keys/tokens listed above.
- TV use: when both "Read directory config" and "Poster API" are ON on a TV and the TV's own poster key is empty, the TV MAY use `api.poster` for **text metadata lookups only** (PROJECT_SPEC §5). TVs ignore `api.ai` and `api.subtitles`.

### 1.5 `folders` section — episode metadata cache

Keyed by **folder path**, then by **filename**.

```json
"folders": {
  "": {
    "kind": "collection",
    "files": {
      "Inception.2010.1080p.BluRay.x264.mkv": {
        "displayTitle": "Inception", "year": 2010,
        "season": null, "episode": null, "special": false,
        "recognized": true, "parsedBy": "local", "size": 9876543210
      }
    }
  },
  "Movies/Inception (2010)": {
    "kind": "movie",
    "title": "盗梦空间",
    "originalTitle": "Inception",
    "year": 2010,
    "tmdb": { "id": 27205, "type": "movie" },
    "poster": "poster.jpg",
    "parsedBy": "local",
    "updatedAt": "2026-11-24T09:30:00Z",
    "files": {
      "Inception.2010.2160p.UHD.BluRay.mkv": {
        "displayTitle": "盗梦空间", "season": null, "episode": null, "special": false,
        "recognized": true, "parsedBy": "local", "size": 61234567890,
        "mtime": "2026-10-01T12:00:00Z"
      }
    }
  },
  "Shows/漫长的季节": {
    "kind": "series",
    "title": "漫长的季节",
    "year": 2023,
    "tmdb": { "id": 222766, "type": "tv" },
    "poster": "poster.jpg",
    "parsedBy": "ai",
    "updatedAt": "2026-11-24T09:30:00Z",
    "files": {
      "漫长的季节.S01E01.2160p.WEB-DL.mkv": {
        "season": 1, "episode": 1, "special": false,
        "episodeTitle": null, "displayTitle": "漫长的季节",
        "recognized": true, "parsedBy": "ai", "confidence": 0.98,
        "size": 4123456789, "mtime": "2026-10-02T08:00:00Z"
      },
      "漫长的季节.特别篇.mkv": {
        "season": 0, "episode": null, "special": true, "specialLabel": "特别篇",
        "displayTitle": "漫长的季节 特别篇",
        "recognized": true, "parsedBy": "local", "size": 1234567890
      },
      "random_upload_final_v2.mkv": {
        "recognized": false, "displayTitle": "random_upload_final_v2.mkv",
        "parsedBy": "local", "size": 345678901
      }
    }
  },
  "Variety/某综艺/Season 2": {
    "kind": "variety",
    "parent": "Variety/某综艺",
    "title": "某综艺",
    "files": {
      "某综艺.20241102.第1期.mp4": {
        "season": 2, "episode": 1, "airDate": "2024-11-02", "special": false,
        "displayTitle": "某综艺", "recognized": true, "parsedBy": "local", "size": 2345678901
      }
    }
  }
}
```

**Key rules**
- Folder key: path of the folder **relative to the library root**, `/` separators, no leading or trailing `/`, Unicode **NFC**, case preserved exactly as the server lists it. The root folder itself is `""`. Example: SMB `smb://nas/Media/Shows/漫长的季节/` with root `smb://nas/Media/` → `"Shows/漫长的季节"`.
- File key: the filename exactly as the server lists it (case preserved), NFC, no path.
- Matching: exact NFC string match first; if not found, a case-insensitive match (SMB shares are usually case-insensitive) is allowed; never fuzzy.
- Only folders that directly contain videos get an entry. A season sub-folder (`Season 1`, `第一季`, `Specials`) gets its own entry with `parent` = the programme folder key.

**Folder entry fields**

| Field | Type | Req. | Meaning |
|---|---|---|---|
| `kind` | string | yes | `movie` \| `series` \| `variety` \| `collection` (folder of unrelated movies, e.g. the root) \| `unknown` |
| `title` | string | no | Clean programme/movie title |
| `originalTitle` | string | no | Original-language title |
| `year` | int | no | Release / first-air year |
| `tmdb` | object | no | `{ "id": int, "type": "movie" \| "tv" }` |
| `poster` | string | no | Filename of the poster **in this folder** (read-only for TVs) |
| `parent` | string | no | Folder key of the programme folder (season sub-folders only) |
| `parsedBy` | string | no | `ai` \| `local` \| `user` |
| `locked` | bool | no | `true` = user-edited; mobile never overwrites it on re-parse |
| `updatedAt` | string | no | ISO-8601 UTC |
| `files` | object | yes | File entries keyed by filename |

**File entry fields**

| Field | Type | Req. | Meaning |
|---|---|---|---|
| `recognized` | bool | yes | `false` → apps MUST display the raw filename; numeric fields are ignored |
| `displayTitle` | string | yes | Clean title without release junk. For unrecognised files = raw filename. Max 512 chars |
| `season` | int \| null | no | 0–999; `0` = specials season; null = none/unknown |
| `episode` | int \| null | no | 0–9999; null = none/unknown |
| `episodeEnd` | int \| null | no | Last episode of a multi-episode file (`E01-E02` → episode 1, episodeEnd 2) |
| `special` | bool | no | SP / OVA / OAD / 特别篇 / 番外 etc. Default false |
| `specialLabel` | string \| null | no | Original label, e.g. `"SP1"`, `"OVA"`, `"特别篇"` |
| `part` | int \| null | no | CD1/CD2/Part 2 number |
| `episodeTitle` | string \| null | no | The episode's own title, if known |
| `airDate` | string \| null | no | `YYYY-MM-DD` for dated variety episodes |
| `year` | int \| null | no | For movie files in a `collection` folder |
| `parsedBy` | string | no | `ai` \| `local` \| `user` |
| `confidence` | number | no | 0–1, AI only |
| `locked` | bool | no | User-edited; never overwritten by re-parse |
| `size` | int | recommended | File size in bytes at parse time (staleness check, 1.6) |
| `mtime` | string | no | Modification time at parse time (advisory only) |

**Display rule** (all apps): episode label is built locally in the UI language from `season`/`episode`/`episodeEnd`/`special`/`specialLabel`/`airDate` (e.g. `S01E02`, `第 2 集`, `SP1`, `2024-11-02`), followed by `episodeTitle` if present. Movies show `displayTitle`. `recognized:false` → raw filename only.

**Ordering** within a programme: season ascending (season 0 / specials last), then episode, then `airDate`, then `part`, then filename (locale collation).

### 1.6 Validation and crash-free fallback (all readers)

Reading MUST never crash, block the UI, or delete anything. Steps:

1. **Read** with a 10 s timeout and the 16 MiB cap, off the main thread.
2. **File missing** (`STATUS_OBJECT_NAME_NOT_FOUND`, AList "object not found", HTTP 404) → silent fallback: scan the current folder directly (films, videos, series) using local rules.
3. **Whole-file rejection** → same silent fallback scan, one log line, no dialog. Triggers: unreadable (I/O error, timeout, permission), > 16 MiB, not valid UTF-8 JSON, top level not an object, `format` ≠ `"silvra-library"`, `schemaVersion`/`minReaderVersion` missing or not integers, `minReaderVersion` > reader's version.
4. **Per-entry validation**: a folder or file entry with a wrong type, out-of-range number, or missing `recognized`/`displayTitle` is ignored **on its own**; the rest of the file is used.
5. **Staleness**: if a file entry has `size` and it differs from the size on the server, the entry is ignored for that file (local rules apply).
6. **Coverage**: videos on the server with no entry → local rules; entries for files that no longer exist → ignored.
7. **Unrecognised everywhere** → raw filename.
8. TVs keep the last successfully parsed copy in app-private cache only for speed; the server copy always wins when readable. TVs never write, rename or delete the server file.

**Mobile-only recovery and writing**

- Missing file → re-scan, parse (AI if configured, else local), generate and upload.
- Malformed file → keep the original as `silvra-library.json.corrupt` (replacing an older `.corrupt`), then regenerate. Never discard user edits silently.
- `minReaderVersion` > mobile's version → do **not** overwrite; show "This library was written by a newer Silvra; update the app".
- Atomic write:
  1. Delete any leftover `silvra-library.json.bak` and stale `*.tmp` from earlier attempts (neither SMB rename nor AList `/api/fs/rename` overwrites an existing target).
  2. Upload to `silvra-library.json.<random>.tmp` and confirm it exists with the expected size (AList: `As-Task: false`, see PROJECT_SPEC §3).
  3. Rename the current `silvra-library.json` to `silvra-library.json.bak`.
  4. Rename the tmp file to `silvra-library.json`. On SMB `STATUS_DELETE_PENDING` / `STATUS_OBJECT_NAME_COLLISION`, retry up to 3 times (250 ms, 500 ms, 1 s).
  5. Delete `.bak`. If step 4 finally fails, rename `.bak` back.
  - SMB via jcifs-ng; AList via `/api/fs/put` + `/api/fs/rename` + `/api/fs/remove`, or WebDAV `PUT` + `MOVE` with `Overwrite: T`.
  - The mobile app keeps the full current document in app-private storage before step 2, so even if every rename and restore fails the next trigger re-uploads it; readers in the meantime simply fall back to scanning (1.6). Nothing is ever lost.
- Merge before write: re-read the current server file; per folder keep the entry with the newer `updatedAt`; `locked` entries always survive; unknown fields preserved. Last writer wins only per folder entry.
- Write triggers: after OOBE, after a scan/parse that changed entries, after a user edit, after API settings change. Debounced to at most one write per 30 s.
- Upload failure (read-only share, AList 403/429, offline) → non-blocking notice, local copy kept, retried on the next trigger or launch.

---

## 2. LAN remote control protocol (Kore-style)

### 2.1 Roles

- **Server**: tv-modern and tv-legacy, only while their "Mobile remote control service" toggle is ON (default OFF). With the toggle OFF there is no socket, thread or mDNS registration at all (PROJECT_SPEC §7.3).
- **Client**: mobile-app, "TV Remote" section.
- Method names and parameter shapes follow **current Kodi JSON-RPC (Kodi 18+, as used by Kore)** wherever the meaning is the same. Silvra-only additions use the `Silvra.` namespace or extra optional fields.
- Service lifetime: the server runs while the toggle is on and the TV app process is alive; there is no boot auto-start in v1. On tv-modern it runs as a foreground service (`android:foregroundServiceType="connectedDevice"` with `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_CONNECTED_DEVICE` and `CHANGE_NETWORK_STATE` permissions, low-priority ongoing notification) so Android 8+ does not stop it and Android 14+ accepts it. tv-legacy (Android 4.4) uses a plain started service.

### 2.2 Discovery and connection

**Auto-discovery (mDNS / DNS-SD / ZeroConf)**
- Service type: **`_silvra-remote._tcp`** (domain `local.`). TVs register via Android `NsdManager` (service registration is API 16+, works on 4.4); the phone discovers and resolves via `NsdManager`.
- Instance name: the TV's friendly name, e.g. `Silvra TV (Living Room)`.
- After resolving host and port, the phone **always** calls `Silvra.GetInfo`; that response is the authoritative identity (app, version, device id, protocol). TXT records are only a hint.
- TXT records (optional): `NsdServiceInfo.setAttribute` exists only from API 21, so **tv-modern** publishes them and **tv-legacy publishes none** (it must not call `setAttribute`). The phone MUST work with or without TXT records.

| Key | Example | Meaning |
|---|---|---|
| `proto` | `1` | Protocol version |
| `app` | `tv` / `tv-legacy` | Which TV app |
| `ver` | `1.0.0` | App versionName |
| `id` | `7f3c…` | Stable random device id (UUID, generated on first enable) |
| `ws` | `/jsonrpc/ws` | WebSocket path |

- Port: default **47800**. If busy, the TV tries 47801–47809 and advertises the port it got.
- Kodi's own `_xbmc-jsonrpc-h._tcp` is **not** advertised (Silvra is not a full Kodi server).

**Manual entry**: IP address + port (default 47800) + "Test connection". The test calls `JSONRPC.Ping` (expects `"pong"`) then `Silvra.GetInfo`, and reports one of: OK (shows app name/version), unreachable (timeout 3 s), not Silvra (wrong response), service disabled (connection refused — "turn on the remote service in Silvra TV settings").

**Saved devices**: the phone stores `{id, name, host, port, token}`; on launch it tries the last device, matching by `id` if the IP changed.

### 2.3 Pairing (no accounts)

Prevents other devices on the LAN from starting playback; it is not a login.
1. Client calls `Silvra.Pair` with `{ "clientId": "<uuid>", "clientName": "Sam's Pixel" }` → TV shows a **6-digit code** on screen for 120 s and returns `{ "status": "code_required" }`.
2. Client calls `Silvra.Pair` again with `{ "clientId", "clientName", "code": "123456" }` → `{ "status": "paired", "token": "<32-byte random, base64url>" }`.
3. Every later request carries the token: HTTP header `Authorization: Bearer <token>`; on WebSocket, the first message MUST be `Silvra.Auth { "token": … }`.
- 5 wrong codes → pairing locked for 60 s (`-32009`). TV Settings has "Forget paired phones".
- Methods allowed without a token: `JSONRPC.Ping`, `JSONRPC.Version`, `Silvra.GetInfo`, `Silvra.Pair`.

### 2.4 Transport

- **HTTP**: `POST http://<tv>:<port>/jsonrpc`, `Content-Type: application/json; charset=utf-8`, body = one JSON-RPC 2.0 request; response = JSON-RPC 2.0 response. Request body cap 2 MiB. Used for commands and the connection test.
- **WebSocket**: `ws://<tv>:<port>/jsonrpc/ws` on the same port. Carries the same JSON-RPC requests/responses **and** server notifications (the role Kodi's TCP port 9090 plays for Kore). One text frame = one JSON-RPC message. Client sends a WebSocket ping every 15 s; reconnect with backoff 1 s → 2 s → 5 s → 10 s (max).
- Plain HTTP/WS on the LAN only (no TLS in v1). The TV binds to all IPv4 interfaces and rejects requests whose source address is not private/link-local (RFC 1918, 169.254/16, loopback).
- Implementation note (non-normative): a small pure-Java HTTP + WebSocket server that runs on API 19 (e.g. NanoHTTPD 2.3.1 with its websocket module) for both TVs.

### 2.5 JSON-RPC envelope

Request: `{ "jsonrpc": "2.0", "id": 17, "method": "Player.PlayPause", "params": { "playerid": 1 } }`
Response: `{ "jsonrpc": "2.0", "id": 17, "result": { "speed": 0 } }`
Notification (server → client, no `id`): `{ "jsonrpc": "2.0", "method": "Player.OnPause", "params": { "data": { … }, "sender": "silvra" } }`

`playerid` is always `1` (one video player). It may be omitted.

### 2.6 Methods

#### Session / info

| Method | Params | Result |
|---|---|---|
| `JSONRPC.Ping` | — | `"pong"` |
| `JSONRPC.Version` | — | `{ "version": { "major": 1, "minor": 0, "patch": 0 } }` (Silvra protocol version) |
| `Silvra.GetInfo` | — | `{ "app": "tv"\|"tv-legacy", "appName": "Silvra TV", "version": "1.0.0", "deviceId": "…", "deviceName": "…", "proto": 1, "paired": bool, "features": { "alist": bool, "ffmpegAudio": bool, "softwareVideo": bool, "passthrough": bool, "readDirectoryConfig": bool } }` |
| `Silvra.Pair` | see 2.3 | see 2.3 |
| `Silvra.Auth` | `{ "token" }` | `"OK"` (WebSocket only) |

#### Launch playback from the phone

**`Player.Open`** — tap a movie or a specific episode on the phone → plays immediately on the TV.

```json
{
  "jsonrpc": "2.0", "id": 1, "method": "Player.Open",
  "params": {
    "item": {
      "queue": [
        {
          "stream": {
            "url": "http://192.168.1.10:5244/d/Shows/%E6%BC%AB%E9%95%BF%E7%9A%84%E5%AD%A3%E8%8A%82/E01.mkv?sign=<sign-from-fs-get>",
            "headers": { "User-Agent": "Silvra/1.0" }
          },
          "title": "漫长的季节",
          "episodeLabel": "S01E01",
          "posterUrl": "http://192.168.1.10:5244/d/Shows/%E6%BC%AB%E9%95%BF%E7%9A%84%E5%AD%A3%E8%8A%82/poster.jpg?sign=<sign-from-fs-get>",
          "durationMs": 3600000,
          "subtitles": [
            { "url": "http://192.168.1.10:5244/d/Shows/%E6%BC%AB%E9%95%BF%E7%9A%84%E5%AD%A3%E8%8A%82/E01.zh-Hans.ass?sign=<sign-from-fs-get>",
              "format": "ass", "lang": "zh-Hans", "label": "简体中文", "default": true },
            { "data": "1\n00:00:01,000 --> 00:00:03,000\nHello\n", "format": "srt", "lang": "en", "label": "English" }
          ]
        },
        { "stream": { "url": "smb://nas/Media/Shows/漫长的季节/E02.mkv" }, "title": "漫长的季节", "episodeLabel": "S01E02" }
      ],
      "position": 0
    },
    "options": { "resume": 754000, "preferredAudioLanguage": "zh", "subtitle": "default" }
  }
}
```

| Field | Req. | Meaning |
|---|---|---|
| `item.queue[]` | yes | 1..500 items. A movie = 1 item; an episode = the programme's ordered episodes so `Player.GoTo` works |
| `item.position` | no | Index in `queue` to start (default 0) |
| `queue[].stream.url` | yes | Playable URL. Allowed schemes: `http`, `https`, `smb` only; anything else → `-32004` |
| `queue[].stream.headers` | no | Extra HTTP request headers (http/https only) |
| `queue[].title`, `episodeLabel`, `posterUrl`, `durationMs` | no | For the TV's overlay / now-playing |
| `queue[].subtitles[]` | no | External subtitles. Each has **either** `url` (http/https/smb) **or** `data` (inline UTF-8 text, ≤ 1 MiB), plus `format` (`srt`\|`ass`\|`ssa`\|`vtt`), `lang` (BCP-47), `label`, `default` |
| `options.resume` | no | `false` = from start; `true` = TV's own saved position; integer = start at ms |
| `options.preferredAudioLanguage` | no | BCP-47 / ISO-639 code |
| `options.subtitle` | no | `"default"` \| `"off"` \| index in `subtitles` |

Stream URL rules:
- **AList**: the phone sends AList's download path `/d/<path>?sign=<data.sign from /api/fs/get>`, **never** a cloud-drive `raw_url` (those expire within minutes, e.g. 123Pan). Plays on the TV without the TV's AList toggle (it is plain HTTP). Legacy plays http(s) through its `StreamProxy` so request headers survive (PROJECT_SPEC §2.3).
- **SMB**: `smb://host/share/path` with the path percent-encoding rules of RFC 3986 (UTF-8). The TV plays it through its own SMB connection if the host/share matches its configured source; otherwise `-32003`. The phone MAY then retry with `stream.auth = { "domain", "user", "password" }`, which the TV keeps **in memory only** for that queue (never stored).
- Legacy baseline player draws text subtitles with its own overlay (SRT/VTT; ASS/SSA reduced to plain text), fetching `url` subtitles itself and using `data` directly. Full ASS/SSA styling requires the software engine (PROJECT_SPEC §2.3, §8).

Result: `"OK"`. Errors: `-32003`, `-32004`, `-32005`, `-32007`.

If the TV app is not in the foreground: Legacy (4.4) brings the player to the front. On Android 10+ a background service may not start an activity unless the app holds the "Display over other apps" (`SYSTEM_ALERT_WINDOW`) grant. Many Android TV / Google TV builds have no settings screen for it, so when the remote toggle is enabled tv-modern: (a) opens `Settings.ACTION_MANAGE_OVERLAY_PERMISSION` if that screen exists (wrapped in try/catch), else (b) shows the one-line ADB grant `adb shell appops set xyz.sam1112220.silvra.tv SYSTEM_ALERT_WINDOW allow` (the owner already installs over ADB). Without the grant, `Player.Open` while Silvra TV is in the background returns `-32005` and the phone shows "Open Silvra TV on the television first". No full-screen-intent or notification tricks (Android TV does not reliably show notifications).

#### Transport control

| Method | Params | Result |
|---|---|---|
| `Player.GetActivePlayers` | — | `[ { "playerid": 1, "type": "video" } ]` or `[]` |
| `Player.PlayPause` | `{ "playerid": 1, "play": "toggle" \| true \| false }` (default toggle) | `{ "speed": 0 \| 1 }` |
| `Player.Stop` | `{ "playerid": 1 }` | `"OK"` (TV saves resume position) |
| `Player.Seek` | `{ "playerid": 1, "value": V }` where V is one of (Kodi 18+ shapes): `{ "time": { "hours", "minutes", "seconds", "milliseconds" } }` (absolute), `{ "percentage": 0-100 }`, `{ "seconds": ±n }` (relative), `{ "step": "smallforward" \| "smallbackward" \| "bigforward" \| "bigbackward" }` (±10 s / ±60 s). For older clients the server also accepts a bare number (percentage) and a bare step string | `{ "time": T, "totaltime": T, "percentage": p }` |
| `Player.GoTo` | `{ "playerid": 1, "to": "next" \| "previous" \| <queue index> }` | `"OK"` — episode switching |
| `Player.GetItem` | `{ "playerid": 1, "properties": [ … ] }` (properties optional, ignored beyond the fields below) | `{ "item": { "type": "movie" \| "episode", "label": "…", "title": "…", "art": { "poster": "<url>" }, "silvra": { "episodeLabel", "position", "queueLength" } } }` — Kodi-standard keys plus a `silvra` object |
| `Player.GetProperties` | `{ "playerid": 1, "properties": [ … ] }` | Object with the requested keys (below) |

`Player.GetProperties` keys: `time`, `totaltime`, `percentage`, `speed`, `canseek`, `position` (queue index), `audiostreams`, `currentaudiostream`, `subtitles`, `currentsubtitle`, `subtitleenabled`, `subtitledelay` (ms).
Time objects `T` = `{ "hours", "minutes", "seconds", "milliseconds" }` (Kodi format).
Stream objects: `{ "index": int, "name": "Dolby TrueHD 7.1", "language": "eng", "codec": "truehd", "channels": 8 }`; subtitle objects: `{ "index": int, "name": "简体中文", "language": "chi", "external": bool }`.

#### Volume

| Method | Params | Result |
|---|---|---|
| `Application.GetProperties` | `{ "properties": ["volume", "muted", "name", "version"] }` | Requested keys |
| `Application.SetVolume` | `{ "volume": 0-100 \| "increment" \| "decrement" }` | New volume (int) |
| `Application.SetMute` | `{ "mute": "toggle" \| true \| false }` | New mute state (bool) |

Volume maps to the TV's media stream volume (`AudioManager.STREAM_MUSIC`, scaled to 0–100). If the TV uses fixed volume (HDMI-CEC/AVR), the result reports the unchanged value and `Silvra.GetInfo` adds `"fixedVolume": true`.

#### Audio and subtitle tracks (live, no restart)

| Method | Params | Result |
|---|---|---|
| `Player.SetAudioStream` | `{ "playerid": 1, "stream": "next" \| "previous" \| <index> }` | `"OK"` |
| `Player.SetSubtitle` | `{ "playerid": 1, "subtitle": "next" \| "previous" \| "off" \| "on" \| <index>, "enable": bool }` | `"OK"` |
| `Player.AddSubtitle` *(Silvra)* | `{ "playerid": 1, "subtitle": { url \| data, format, lang, label }, "select": true }` | `{ "index": int }` — push a subtitle found later on the phone |
| `Player.SetSubtitleDelay` *(Silvra)* | `{ "playerid": 1, "delay": <ms, ±> }` | `"OK"` |

#### Directional navigation (inside the Silvra TV app)

`Input.Up`, `Input.Down`, `Input.Left`, `Input.Right`, `Input.Select`, `Input.Back`, `Input.Home`, `Input.ContextMenu`, `Input.Info` — no params, result `"OK"`.
The TV dispatches the matching `KeyEvent` (DPAD_UP/DOWN/LEFT/RIGHT/CENTER, BACK, MENU, INFO) to its own foreground activity; `Input.Home` returns to the Silvra poster wall. Android does not allow apps to inject keys into other apps, so when Silvra TV is not in the foreground these return `-32005`.

#### Text from the phone keyboard (`Input.SendText`, Kodi-compatible name)

```json
{"jsonrpc": "2.0", "id": 42, "method": "Input.SendText", "params": {"text": "<UTF-8 text>", "done": true}}
```

- `text` (required): any UTF-8 string up to **4096 characters** — API keys, URLs, passwords, Chinese text. Trailing
  `\r` / `\n` are dropped. The phone sends it once, when the user taps 发送 (never keystroke by keystroke).
- `done`: always `true` (the TV commits immediately); kept for Kodi compatibility.
- The TV writes the text into the text field that currently has focus — in browse state or edit state, the user does
  not press OK first — replacing its content, ends edit mode, runs that field's own save (exactly like its Save
  action) and shows a toast: 已填入并保存 (saved) or 已填入 (a field of a larger form, kept for the form's own save).
- Result: `{ "filled": true, "saved": true | false, "field": "<field label>" }`.
- Errors: `-32010` `NO_INPUT_FOCUSED` when no text field has focus (the TV shows 请先将光标移动到输入框),
  `-32005` when the Silvra TV app is not on screen, `-32602` when `text` is missing or too long. Requires pairing.

### 2.7 Live state sync (server → client notifications, WebSocket)

| Notification | `params.data` |
|---|---|
| `Player.OnPlay` | `{ "item": { title, episodeLabel, position }, "player": { "playerid": 1, "speed": 1 } }` |
| `Player.OnPause` / `Player.OnResume` | `{ "item": …, "player": { "playerid": 1, "speed": 0 \| 1 } }` |
| `Player.OnStop` | `{ "item": …, "end": bool }` (end = reached end of queue) |
| `Player.OnSeek` | `{ "player": { "playerid": 1, "time": T, "seekoffset": T } }` |
| `Player.OnAVChange` | `{}` — track lists or current tracks changed; client re-reads `Player.GetProperties` |
| `Player.OnPropertyChanged` | `{ "property": { "subtitledelay": ms } }` etc. |
| `Application.OnVolumeChanged` | `{ "volume": int, "muted": bool }` |
| `Silvra.OnProgress` | `{ "time": T, "totaltime": T, "percentage": p, "speed": 0\|1, "position": int }` — once per second while playing |
| `Silvra.OnPairingRequest` | `{ "clientName": "…" }` (informational) |

Clients without a WebSocket MAY poll `Player.GetProperties` once per second over HTTP (Kore's polling model).

### 2.8 Errors

Standard JSON-RPC: `-32700` parse error, `-32600` invalid request, `-32601` method not found, `-32602` invalid params, `-32603` internal error.

| Code | Name | When | Phone shows |
|---|---|---|---|
| `-32000` | `NOT_PAIRED` | Missing/invalid token | Starts pairing |
| `-32001` | `PAIRING_FAILED` | Wrong or expired code | "Wrong code" |
| `-32002` | `NO_ACTIVE_PLAYER` | Player command while nothing plays | Remote shows idle state |
| `-32003` | `SOURCE_NOT_CONFIGURED` | `smb://` host/share not set up on the TV and no `auth` given | Offers to send credentials once |
| `-32004` | `UNSUPPORTED_URL` | Scheme not http/https/smb, malformed URL | "This file can't be sent to the TV" |
| `-32005` | `APP_NOT_FOREGROUND` | Background launch / key input not possible | "Open Silvra TV on the television first" |
| `-32006` | `FEATURE_DISABLED` | Needed TV feature toggle is off | Names the toggle to enable |
| `-32007` | `STREAM_FAILED` | TV could not open the stream (network, 403/429 from AList, codec) | Friendly reason from `error.data.reason` |
| `-32008` | `BUSY` | Another command is still opening a stream | Retries once after 1 s |
| `-32009` | `RATE_LIMITED` | Pairing locked after 5 wrong codes | "Try again in a minute" |
| `-32010` | `NO_INPUT_FOCUSED` | `Input.SendText` while no text field on the TV has focus | "Move the cursor to a text field on the TV first" |

`error.data` MAY carry `{ "reason": "<short English text>", "toggle": "<toggle id>" }`. The phone localizes from `code`, not from `reason`.

### 2.9 Robustness rules

- The TV never crashes on any input: every request is parsed defensively; unknown fields are ignored; one request at a time per player (serialised); a hung stream open times out after 20 s with `-32007`.
- Disabling the toggle stops the server, closes all sockets, unregisters mDNS, and ends its threads immediately.
- The phone treats any network error as "disconnected" with a reconnect button, never a crash.
