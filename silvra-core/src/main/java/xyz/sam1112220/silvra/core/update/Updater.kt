package xyz.sam1112220.silvra.core.update

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Request
import xyz.sam1112220.silvra.core.Http
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * In-app updater over GitHub Releases, shared by the phone app and Silvra TV.
 *
 * One silent check per app session at start-up (network errors ignored), a manual check from Settings, then download
 * with live progress into the app's cache, a check that the file is a complete, newer APK of this very app, and the
 * system installer through a FileProvider `content://` URI (asking for "install unknown apps" on Android 8+ first).
 */
object Updater {

    sealed interface State {
        data object Idle : State
        data object Checking : State
        data class UpToDate(val current: String) : State
        data class Available(val release: Release) : State
        data class Downloading(val release: Release, val done: Long, val total: Long, val bytesPerSecond: Long) : State {
            val percent: Int get() = if (total > 0) ((done * 100) / total).toInt().coerceIn(0, 100) else -1
        }
        /** Downloaded and verified; [launched] once the system installer has been opened for it. */
        data class Ready(val release: Release, val file: File, val launched: Boolean = false) : State
        /** Waiting for the user to allow "install unknown apps"; installs on return. */
        data class NeedsPermission(val release: Release, val file: File, val settingsMissing: Boolean) : State
        data class Failed(val error: UpdateException, val release: Release?) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val checkedThisSession = AtomicBoolean(false)
    @Volatile private var dismissedThisSession: String? = null
    private var job: Job? = null

    @Volatile private var source: UpdateSource? = null
    @Volatile private var currentVersion = "0"
    @Volatile private var currentCode = 0L
    @Volatile private var userAgent = "Silvra"
    @Volatile private var authority = ""

    /**
     * Called once from Application.onCreate (no I/O). [authority] is the app's update FileProvider authority
     * (`${applicationId}.updates`).
     */
    fun configure(c: Context, source: UpdateSource, userAgent: String, authority: String) {
        this.source = source
        this.userAgent = userAgent
        this.authority = authority
        try {
            val info = c.packageManager.getPackageInfo(c.packageName, 0)
            currentVersion = info.versionName ?: "0"
            currentCode = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
        } catch (t: Throwable) {
            // keep defaults
        }
    }

    val current: String get() = currentVersion

    /** Silent start-up check: once per session, a few seconds after launch, errors swallowed. */
    fun checkOnStartup(delayMs: Long = 6000) {
        if (!checkedThisSession.compareAndSet(false, true)) return
        scope.launch {
            delay(delayMs)
            if (_state.value != State.Idle) return@launch
            try {
                val r = fetch()
                if (SemVer.isNewer(r.version, currentVersion) && dismissedThisSession != r.version && _state.value == State.Idle) {
                    _state.value = State.Available(r)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                // silent: offline, rate-limited or no release yet
            }
        }
    }

    /** Manual check from Settings: every outcome is shown. */
    fun checkNow() {
        if (_state.value is State.Downloading || _state.value == State.Checking) return
        checkedThisSession.set(true)
        _state.value = State.Checking
        job = scope.launch {
            _state.value = try {
                val r = fetch()
                if (SemVer.isNewer(r.version, currentVersion)) State.Available(r) else State.UpToDate(currentVersion)
            } catch (e: CancellationException) {
                throw e
            } catch (e: UpdateException) {
                State.Failed(e, null)
            } catch (t: Throwable) {
                State.Failed(UpdateException(UpdateException.Kind.NETWORK, cause = t), null)
            }
        }
    }

    private fun fetch(): Release {
        val s = source ?: throw UpdateException(UpdateException.Kind.NOT_FOUND)
        return GitHubReleases(Http.client(), s, userAgent).latest()
    }

    /** "稍后再说": hide it for the rest of this session. */
    fun dismiss() {
        when (val s = _state.value) {
            is State.Available -> dismissedThisSession = s.release.version
            is State.Downloading -> return
            else -> {}
        }
        _state.value = State.Idle
    }

    fun cancelDownload() {
        job?.cancel()
        job = null
        _state.value = State.Idle
    }

    // ------------------------------------------------------------------ download

    /** Downloads the release APK into the app cache with live progress, then verifies it. */
    fun download(c: Context, release: Release) {
        if (_state.value is State.Downloading) return
        val app = c.applicationContext
        val src = source ?: return
        _state.value = State.Downloading(release, 0, release.apkSize, 0)
        job = scope.launch {
            val dir = File(app.externalCacheDir ?: app.cacheDir, "updates")
            val name = release.apkName.replace(Regex("[^A-Za-z0-9._-]"), "_").ifEmpty { "update.apk" }
            val target = File(dir, name)
            val part = File(dir, "$name.part")
            try {
                if (!dir.isDirectory && !dir.mkdirs()) throw UpdateException(UpdateException.Kind.STORAGE)
                dir.listFiles()?.forEach { if (it != target) it.delete() }   // old updates and broken parts
                val total = fetchTo(src.downloadUrl(release.apkUrl), part, release)
                if (!part.isFile || part.length() <= 0L || (total > 0 && part.length() != total)) throw UpdateException(UpdateException.Kind.INCOMPLETE)
                target.delete()
                if (!part.renameTo(target)) throw UpdateException(UpdateException.Kind.STORAGE)
                verify(app, target)
                _state.value = State.Ready(release, target)
            } catch (e: CancellationException) {
                part.delete()
                throw e
            } catch (e: UpdateException) {
                part.delete()
                _state.value = State.Failed(e, release)
            } catch (e: IOException) {
                part.delete()
                _state.value = State.Failed(if (isNoSpace(e)) UpdateException(UpdateException.Kind.STORAGE, cause = e) else GitHubReleases.network(e), release)
            } catch (t: Throwable) {
                part.delete()
                _state.value = State.Failed(UpdateException(UpdateException.Kind.INCOMPLETE, cause = t), release)
            }
        }
    }

    private fun isNoSpace(e: IOException) = e.message?.contains("ENOSPC") == true || e.message?.contains("No space", ignoreCase = true) == true

    /** Streams [url] into [file]; returns the expected length (or -1). Cancelling the coroutine cancels the call. */
    private suspend fun fetchTo(url: String, file: File, release: Release): Long {
        val call = Http.client().newCall(Request.Builder().url(url).header("User-Agent", userAgent).header("Accept", "application/octet-stream").build())
        return suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { call.cancel() }
            try {
                cont.resumeWith(Result.success(stream(call, file, release)))
            } catch (t: Throwable) {
                if (cont.isActive) cont.resumeWith(Result.failure(t))
            }
        }
    }

    private fun stream(call: Call, file: File, release: Release): Long {
        call.execute().use { r ->
            if (r.code == 404) throw UpdateException(UpdateException.Kind.NO_APK, 404)
            if (!r.isSuccessful) throw UpdateException(UpdateException.Kind.HTTP, r.code)
            val body = r.body ?: throw UpdateException(UpdateException.Kind.INCOMPLETE)
            val total = body.contentLength().takeIf { it > 0 } ?: release.apkSize
            val buf = ByteArray(64 * 1024)
            var done = 0L
            var windowBytes = 0L
            var windowStart = System.nanoTime()
            var speed = 0L
            var lastEmit = 0L
            body.byteStream().use { input ->
                file.outputStream().use { out ->
                    while (true) {
                        if (call.isCanceled()) throw CancellationException("cancelled")
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        windowBytes += n
                        val now = System.nanoTime()
                        val elapsed = now - windowStart
                        if (elapsed >= 500_000_000L) {
                            val instant = windowBytes * 1_000_000_000L / elapsed
                            speed = if (speed == 0L) instant else (speed * 6 + instant * 4) / 10
                            windowBytes = 0
                            windowStart = now
                        }
                        if (now - lastEmit >= 200_000_000L) {
                            lastEmit = now
                            _state.value = State.Downloading(release, done, total, speed)
                        }
                    }
                    out.fd.sync()
                }
            }
            _state.value = State.Downloading(release, done, total, speed)
            return total
        }
    }

    /** The file must be an APK of this app with a higher versionCode, or the installer would refuse it. */
    private fun verify(c: Context, apk: File) {
        val pm = c.packageManager
        val info = try { pm.getPackageArchiveInfo(apk.absolutePath, 0) } catch (t: Throwable) { null }
            ?: throw UpdateException(UpdateException.Kind.INCOMPLETE)
        if (info.packageName != c.packageName) throw UpdateException(UpdateException.Kind.WRONG_PACKAGE)
        val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
        if (code <= currentCode) throw UpdateException(UpdateException.Kind.NOT_NEWER)
    }

    // ------------------------------------------------------------------ install

    /** Opens the system installer, or the "install unknown apps" screen first on Android 8+ when not yet allowed. */
    fun install(activity: Activity) {
        val s = _state.value
        val (release, file) = when (s) {
            is State.Ready -> s.release to s.file
            is State.NeedsPermission -> s.release to s.file
            else -> return
        }
        if (!file.isFile || file.length() <= 0L) {
            _state.value = State.Failed(UpdateException(UpdateException.Kind.INCOMPLETE), release)
            return
        }
        if (Build.VERSION.SDK_INT >= 26 && !activity.packageManager.canRequestPackageInstalls()) {
            val opened = try {
                activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + activity.packageName)))
                true
            } catch (e: ActivityNotFoundException) {
                // Some Android TV builds have no such screen; the security settings are the next best place.
                try { activity.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS)); true } catch (t: Throwable) { false }
            } catch (t: Throwable) {
                false
            }
            _state.value = State.NeedsPermission(release, file, settingsMissing = !opened)
            return
        }
        try {
            val uri = FileProvider.getUriForFile(activity, authority, file)
            val intent = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            activity.startActivity(intent)
            _state.value = State.Ready(release, file, launched = true)
        } catch (t: Throwable) {
            _state.value = State.Failed(UpdateException(UpdateException.Kind.INSTALL_FAILED, cause = t), release)
        }
    }

    /** Call from Activity.onResume: continues the install once "install unknown apps" was granted. */
    fun onResume(activity: Activity) {
        val s = _state.value
        if (s is State.NeedsPermission && (Build.VERSION.SDK_INT < 26 || activity.packageManager.canRequestPackageInstalls())) install(activity)
    }

    /** Human-readable size: "54.6 MB". */
    fun size(bytes: Long): String = when {
        bytes >= 1L shl 30 -> String.format(java.util.Locale.ROOT, "%.2f GB", bytes / 1073741824.0)
        bytes >= 1L shl 20 -> String.format(java.util.Locale.ROOT, "%.1f MB", bytes / 1048576.0)
        bytes >= 1L shl 10 -> String.format(java.util.Locale.ROOT, "%d KB", bytes / 1024)
        else -> "$bytes B"
    }
}
