# 银映 TV（Silvra TV）

**简体中文** | [English](README.en.md)

适用于 Android 9.0 及以上（minSdk 28）的 Android TV 应用，包名 `xyz.sam1112220.silvra.tv`。最新安装包：
[Releases](https://github.com/Sam11112222/Silvra-TV/releases/latest)。

`silvra-core/` 是共享的 Kotlin 库（SMB / AList 访问、扫描、配置文件、播放器、遥控协议、应用内更新）。同一模块也存在于 Silvra 仓库中，修改时请保持两份一致。

## 功能

- 首页（tvOS / VidHub 风格）：当前选中影片的背景图铺满全屏，并叠加多层渐变；完整简介（标题、年份 · 评分 · 类型 · 种类、4K / Dolby Vision / Atmos / 5.1 标签、3–4 行剧情简介）居中显示在单行海报之上。海报行包含所有电影和剧集：上次观看的排在最前，其次按观看记录，再按最新添加。按确认键立即播放（从上次位置继续 / 上次或第一集）；长按确认键或按菜单键进入详情与选集页；▲ 移到半透明导航栏，▼ 回到原来的海报。
- 媒体库：SMB 共享，开启 AList 开关后也可使用 AList 服务器。**只读**：海报来自文件夹（`poster.jpg`、`folder.jpg`、`<名称>-poster.jpg` 等），宽幅背景图来自 `fanart.jpg` / `backdrop.jpg` / `<名称>-fanart.jpg`（没有时在右侧清晰显示海报），否则显示占位图；绝不向 SMB 或 AList 写入任何内容。
- 每个文件夹都是一个独立节目（不跨文件夹合并）；无法识别的文件显示原始文件名。
- 设置：影片海报 API（含「读取目录配置」开关）、功能与兼容性开关、关于。

## 开关（安装后全部关闭）

海报 API（仅文字信息）· 读取目录配置 · AList 服务器 · 手机遥控 · FFmpeg 软件音频解码 · 强制软件视频解码 · 音频直通 · 多线程下载加速。关闭的开关不会启动任何东西：没有遥控服务器、mDNS 或前台服务，没有 AList 客户端，不调用 TMDB，不加载 FFmpeg 扩展类，也不加载 LibVLC 原生库。

## 播放

- Media3 1.3.1，视频硬件解码。开启 FFmpeg 音频后，`org.jellyfin.media3:media3-ffmpeg-decoder:1.3.1+2`（`EXTENSION_RENDERER_MODE_ON`）将 DTS、DTS-HD MA、TrueHD、AC3、E-AC3、MLP、FLAC、Opus 解码为 PCM。已从 AAR 中确认：包含 `dca`、`truehd`、`mlp`、`ac3`、`eac3`、`flac`、`opus` 解码器，minSdk 21。此版本中它的视频渲染器只是实验性占位，因此：
- 软件视频解码（MPEG-2、VC-1、Hi10P 等）使用 `org.videolan.android:libvlc-all:3.6.5`：强制开启时使用；或在电视没有对应硬件解码器且开启了软件开关时，从同一位置自动切换。
- 5.1/7.1 → 立体声：矩阵缩混，带对白增强、响度均衡与软限幅（`StereoDownmixProcessor`）。接收器支持时，直通会把原始码流发送给接收器。
- 实时切换音轨与字幕；支持由手机推送的外挂字幕。

尚未在真实电视上验证：请运行编解码样片矩阵（PROJECT_SPEC §8.5）。

## 多线程下载加速（设置 → 多线程播放加速）

开启后，HTTP/HTTPS 在线视频（AList 的 `/d/` 链接、手机推送的直链）经由本地 127.0.0.1 代理，用 1–64 个独立的 HTTP/1.1 连接分段并发拉取，按顺序交给播放器。先用 `Range: bytes=0-0` 探测，不支持分段时直接播放；预读缓冲最多 32–64 MB；拖动进度时取消旧请求；429 / 503 / 超时按指数退避重试。线程数用遥控器调整：选中「并发线程数」按确认键进入调整，◀ ▶ 改变数值，确认键或返回键完成；也可直接选常用值 2 / 4 / 8 / 12 / 16 / 32。仅对 HTTP/HTTPS 在线直链生效（SMB 自动跳过）；线程数过高可能增加服务器负载或触发限流。关闭时完全不经过代理。

## Cloudflare 优选 IP（需开启 AList 开关）

AList / OpenList 媒体源可标记为「位于 Cloudflare 代理之后（橙色云朵）」；随后在设置 → Cloudflare 优选 IP 中为它们查找（或手动指定）Cloudflare 任播 IP。与手机应用使用相同的引擎（`silvra-core` 的 `net/`）：自定义的 OkHttp `Dns` 只作用于被标记的域名，ExoPlayer 使用同一客户端，LibVLC 经由本地代理。在标记服务器或打开该页面之前不会加载或测试任何内容；按返回键会停止正在进行的测试。

## 遥控接收端（PROTOCOL.md §2）

`_silvra-remote._tcp`，带 TXT 记录（`proto`、`app`、`ver`、`id`、`ws`），HTTP `POST /jsonrpc` 与 WebSocket `/jsonrpc/ws`，端口 47800（被占用时依次尝试 47801–47809），6 位配对码，仅接受局域网客户端。前台服务类型为 `connectedDevice`。若希望手机在银映 TV 处于后台时也能开始播放，请授予「显示在其他应用上层」权限；没有该设置页面的电视可执行一次：

```powershell
adb shell appops set xyz.sam1112220.silvra.tv SYSTEM_ALERT_WINDOW allow
```

## 构建

环境要求：JDK 17、Android SDK platform 34（在 `local.properties` 中设置 `sdk.dir=…`，或设置 `ANDROID_HOME`）。

```powershell
$env:JAVA_HOME = "C:\path\to\jdk-17"
.\gradlew.bat :core:testDebugUnitTest :app:testDebugUnitTest :app:assembleRelease
```

输出：`app/build/outputs/apk/release/Silvra-TV-Modern-v<版本号>-release.apk`。

## 签名

只有使用相同密钥签名的安装包才能覆盖安装更新。发布构建会读取 `keystore.properties`（已被 git 忽略；可复制 [`keystore.properties.example`](keystore.properties.example)），并使用其中指定的密钥库。请把 `.jks` 文件及其密码保存在仓库之外并做好备份：一旦丢失，用户必须先卸载才能安装新版本。没有 `keystore.properties` 时，发布构建会退回使用本机调试密钥，因此新克隆的仓库也能直接构建（但这样的安装包无法更新已发布的应用）。

## 应用内更新（GitHub Releases）

设置 → **检查更新** 会显示已安装的版本（`当前版本: vX.Y.Z`），并检查本仓库的最新发布版本；应用每次启动后也会静默检查一次。当 `tag_name` 比已安装的 `versionName` 新时，会提示 **立即更新** / **稍后再说**，实时显示下载进度（`正在下载更新... XX%`）下载 `.apk` 附件，确认它是本应用完整且 `versionCode` 更高的安装包，然后打开系统安装程序（通过 FileProvider 的 `content://` URI；Android 8 以上会先打开本应用的「安装未知应用」设置）。所有对话框都可完全用遥控器方向键操作。

更新来源在 [`app/src/main/java/xyz/sam1112220/silvra/tv/UpdateConfig.kt`](app/src/main/java/xyz/sam1112220/silvra/tv/UpdateConfig.kt) 中设置：`GITHUB_OWNER`、`GITHUB_REPO`，以及供无法直连 GitHub 的网络使用的可选前缀 `API_MIRROR` / `DOWNLOAD_MIRROR`。仓库必须保持**公开**，才能在不使用令牌的情况下调用 API。

### 发布新版本

1. 同时提高 `app/build.gradle.kts` 顶部的 `appVersionName` **和** `appVersionCode`（Android 只会安装 `versionCode` 更高的版本；更新程序用标签与 `versionName` 比较）。
2. 使用发布密钥构建（见「签名」）：`.\gradlew.bat assembleRelease`。
3. 创建发布版本并附上安装包；标签必须是 `v` + `versionName`：

```powershell
gh release create v1.0.1 "app/build/outputs/apk/release/Silvra-TV-Modern-v1.0.1-release.apk" --repo Sam11112222/Silvra-TV --title "v1.0.1" --notes "更新内容"
```

发布说明会作为应用中显示的 **更新日志**。草稿和预发布版本会被更新程序忽略。

## 安装到设备

```powershell
adb connect <设备IP>:5555
adb install -r "Silvra-TV-Modern-v1.0.0-release.apk"
```

## 相关仓库

- [Silvra](https://github.com/Sam11112222/Silvra) — 手机应用（Android 9+）：媒体库管理、海报补全、电视遥控。
- [Silvra-TV](https://github.com/Sam11112222/Silvra-TV) — Android TV 应用（Android 9+）。
- [Silvra-TV-Legacy](https://github.com/Sam11112222/Silvra-TV-Legacy) — 适用于 Android 4.4+ 的 Android TV 应用。

整套应用的规格说明（英文）：[`docs/PROJECT_SPEC.md`](docs/PROJECT_SPEC.md) 与 [`docs/PROTOCOL.md`](docs/PROTOCOL.md)。
