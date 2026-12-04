package xyz.sam1112220.silvra.tv.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import xyz.sam1112220.silvra.core.Silvra
import xyz.sam1112220.silvra.core.model.SourceConfig
import xyz.sam1112220.silvra.core.player.Accelerator
import xyz.sam1112220.silvra.core.vfs.SmbVfs
import xyz.sam1112220.silvra.core.net.CloudflareIp
import xyz.sam1112220.silvra.core.net.IpLiteral
import androidx.compose.runtime.collectAsState
import xyz.sam1112220.silvra.tv.BuildConfig
import xyz.sam1112220.silvra.tv.Features
import xyz.sam1112220.silvra.tv.Library
import xyz.sam1112220.silvra.tv.R
import xyz.sam1112220.silvra.tv.remote.RemoteForeground
import xyz.sam1112220.silvra.tv.remote.RemotePairing
import xyz.sam1112220.silvra.tv.remote.RemoteService
import java.net.Inet4Address
import java.net.NetworkInterface

/** Centred column of glass sections, used by Libraries and Settings. */
@Composable
internal fun GlassPage(top: androidx.compose.ui.unit.Dp = 4.dp, content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(Modifier.widthIn(max = 880.dp).fillMaxSize(), contentPadding = PaddingValues(start = 48.dp, end = 48.dp, top = top, bottom = 48.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp), content = content)
    }
}

/** Section heading plus a frosted panel holding the section's rows. */
@Composable
internal fun GlassSection(title: String, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        SectionTitle(title, Modifier.padding(start = 6.dp))
        GlassPanel(Modifier.fillMaxWidth(), padding = 10.dp) { Column(Modifier.fillMaxWidth()) { content() } }
    }
}

// ------------------------------------------------------------------ libraries (SMB, and AList while its toggle is on)

@Composable
fun LibrariesScreen(onEdit: (SourceConfig?, SourceConfig.Type) -> Unit) {
    val c = LocalContext.current
    val alistOn = Features.isOn(c, Features.ALIST)
    val sources = remember { Library.sources() }
    GlassPage {
        item(key = "list") {
            GlassSection(stringResource(R.string.tab_libraries)) {
                if (sources.isEmpty()) Note(stringResource(R.string.empty_no_sources), Modifier.padding(horizontal = 14.dp, vertical = 10.dp))
                sources.forEach { s ->
                    val off = s.type == SourceConfig.Type.ALIST && !alistOn
                    ActionRow(s.name.ifEmpty { s.rootUrl() },
                        (if (s.type == SourceConfig.Type.SMB) stringResource(R.string.source_smb) else stringResource(R.string.source_alist)) +
                            " · " + (if (s.type == SourceConfig.Type.SMB) s.rootUrl() else s.alistBase() + "/" + s.folder) +
                            if (off) " · " + stringResource(R.string.alist_off_hint) else "") { onEdit(s, s.type) }
                }
            }
        }
        item(key = "buttons") {
            ButtonRow {
                PrimaryButton(stringResource(R.string.add_smb), onClick = { onEdit(null, SourceConfig.Type.SMB) }, icon = "+")
                if (alistOn) GlassButton(stringResource(R.string.add_alist), onClick = { onEdit(null, SourceConfig.Type.ALIST) })
                GlassButton(stringResource(R.string.rescan), onClick = { Library.rescan() })
            }
        }
        if (!alistOn) item(key = "hint") { Note(stringResource(R.string.alist_enable_hint), Modifier.padding(horizontal = 6.dp)) }
    }
}

@Composable
fun SourceEditor(source: SourceConfig?, type: SourceConfig.Type, onDone: () -> Unit, onCancel: () -> Unit) {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(source?.name ?: "") }
    var host by remember { mutableStateOf(source?.host ?: "") }
    var share by remember { mutableStateOf(source?.share ?: "") }
    var url by remember { mutableStateOf(source?.url ?: "") }
    var folder by remember { mutableStateOf(source?.folder ?: "") }
    var user by remember { mutableStateOf(source?.user ?: "") }
    var password by remember { mutableStateOf(source?.password ?: "") }
    var domain by remember { mutableStateOf(source?.domain ?: "") }
    var cloudflare by remember { mutableStateOf(source?.isCloudflareProxied ?: false) }
    var result by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    fun build() = SourceConfig(id = source?.id ?: java.util.UUID.randomUUID().toString(), type = type,
        name = name.ifBlank { if (type == SourceConfig.Type.SMB) "$host/$share" else url }, host = host, share = share,
        domain = domain, user = user, password = password, url = url, folder = folder,
        isCloudflareProxied = type == SourceConfig.Type.ALIST && cloudflare).normalized()

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(Modifier.widthIn(max = 820.dp).fillMaxSize(), contentPadding = PaddingValues(horizontal = 48.dp, vertical = 36.dp)) {
            item {
                Text(stringResource(if (type == SourceConfig.Type.SMB) R.string.add_smb else R.string.add_alist), Modifier.padding(start = 6.dp, bottom = 16.dp),
                    style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, color = Silver)
            }
            item {
                GlassPanel(Modifier.fillMaxWidth(), padding = 24.dp) {
                    Column {
                        TvTextField(stringResource(R.string.field_name), name, { name = it })
                        if (type == SourceConfig.Type.SMB) {
                            // One field per line: with a remote, ▲ ▼ must reach every field without sideways moves.
                            TvTextField(stringResource(R.string.field_host), host, { host = it }, hint = "192.168.1.20")
                            TvTextField(stringResource(R.string.field_share), share, { share = it }, hint = "Movies")
                        } else {
                            TvTextField(stringResource(R.string.field_alist_url), url, { url = it }, hint = "http://192.168.1.10:5244")
                        }
                        TvTextField(stringResource(R.string.field_folder), folder, { folder = it })
                        if (type == SourceConfig.Type.ALIST) {
                            val bareIp = cloudflare && SourceConfig(type = type, name = "", url = url).let { it.alistBase().isNotEmpty() && CloudflareIp.serverOf(it) == null }
                            ToggleRow(stringResource(R.string.cf_proxied_toggle), cloudflare, { cloudflare = it },
                                stringResource(if (bareIp) R.string.cf_proxied_needs_domain else R.string.cf_proxied_note))
                        }
                        TvTextField(stringResource(R.string.field_user), user, { user = it })
                        TvTextField(stringResource(R.string.field_password), password, { password = it }, password = true)
                        if (type == SourceConfig.Type.SMB) TvTextField(stringResource(R.string.field_domain), domain, { domain = it })
                    }
                }
            }
            item {
                ButtonRow {
                    PrimaryButton(stringResource(R.string.test_and_save), enabled = !busy, icon = null, onClick = {
                        val s = build()
                        if (!s.isComplete()) { result = c.getString(R.string.field_missing); return@PrimaryButton }
                        busy = true
                        result = c.getString(R.string.testing)
                        scope.launch {
                            val r = withContext(Dispatchers.IO) { testSource(c, s) }
                            busy = false
                            result = r.second
                            if (r.first) {
                                Library.saveSources(Library.sources().filter { it.id != s.id } + s)
                                onDone()
                            }
                        }
                    })
                    GlassButton(stringResource(R.string.cancel), onClick = onCancel)
                    if (source != null) GlassButton(stringResource(R.string.delete), onClick = {
                        Library.saveSources(Library.sources().filter { it.id != source.id })
                        onDone()
                    })
                }
            }
            result?.let { item { Note(it, Modifier.padding(horizontal = 6.dp)) } }
        }
    }
}

/** Connects and lists the library folder before anything is stored. Read only. */
private fun testSource(c: Context, s: SourceConfig): Pair<Boolean, String> = try {
    val n = if (s.type == SourceConfig.Type.SMB) SmbVfs(s).list(s.rootUrl()).size
    else Library.alistClient(s).list("/" + SourceConfig.trimSlashes(s.folder)).size
    true to c.getString(R.string.test_ok, n)
} catch (t: Throwable) {
    false to Library.friendly(c, t)
}

// ------------------------------------------------------------------ settings: poster API, toggles, About

@Composable
fun SettingsScreen(openCloudflare: () -> Unit) {
    val c = LocalContext.current
    // Bumped after every change; rows read it so they recompose in place (stable keys keep the D-pad focus on the row).
    var version by remember { mutableIntStateOf(0) }
    fun flip(key: String, on: Boolean) {
        Features.set(c, key, on)
        when (key) {
            Features.ALIST -> { Library.register(); Library.rescan() }
            Features.READ_DIR_CONFIG, Features.POSTER_API -> Library.rescan()
            Features.REMOTE -> {
                if (on) {
                    RemoteForeground.install(c.applicationContext as android.app.Application, c as? android.app.Activity)
                    requestOverlay(c)
                } else RemoteForeground.uninstall(c.applicationContext as android.app.Application)
                RemoteService.sync(c)
            }
        }
        version++
    }
    fun on(key: String): Boolean { version.let { }; return Features.isOn(c, key) }
    var key by remember { mutableStateOf(Features.tmdbKey(c)) }
    GlassPage {
        item(key = "poster") {
            GlassSection(stringResource(R.string.poster_api_title)) {
                ToggleRow(stringResource(R.string.toggle_poster_api), on(Features.POSTER_API), { flip(Features.POSTER_API, it) }, stringResource(R.string.poster_api_note))
                Column(Modifier.padding(horizontal = 14.dp)) {
                    TvTextField(stringResource(R.string.tmdb_key), key, { key = it }, onCommit = { k ->
                        Features.setTmdbKey(c, k)
                        if (Features.isOn(c, Features.POSTER_API)) Library.rescan()
                    })
                    ButtonRow {
                        GlassButton(stringResource(R.string.save), onClick = {
                            Features.setTmdbKey(c, key)
                            Toast.makeText(c, R.string.saved, Toast.LENGTH_SHORT).show()
                            if (Features.isOn(c, Features.POSTER_API)) Library.rescan()
                        })
                    }
                }
                ToggleRow(stringResource(R.string.read_config), on(Features.READ_DIR_CONFIG), { flip(Features.READ_DIR_CONFIG, it) }, stringResource(R.string.read_config_note, Silvra.CONFIG_FILE))
            }
        }
        item(key = "toggles") {
            GlassSection(stringResource(R.string.toggles_title)) {
                Note(stringResource(R.string.toggles_note), Modifier.padding(horizontal = 14.dp, vertical = 6.dp))
                ToggleRow(stringResource(R.string.toggle_alist), on(Features.ALIST), { flip(Features.ALIST, it) })
                val remoteOn = on(Features.REMOTE)
                // Interface scan once per change, not on every recomposition.
                val ip = remember(remoteOn, version) { if (remoteOn) localIp() else null }
                ToggleRow(stringResource(R.string.toggle_remote), remoteOn, { flip(Features.REMOTE, it) },
                    if (remoteOn) stringResource(R.string.remote_status, (ip ?: "?") + ":" + RemoteService.port().takeIf { it > 0 }.let { it ?: Silvra.REMOTE_DEFAULT_PORT }, RemotePairing.pairedCount(c)) else null)
                if (remoteOn && !Settings.canDrawOverlays(c)) {
                    Note(stringResource(R.string.remote_overlay_adb, "adb shell appops set ${c.packageName} SYSTEM_ALERT_WINDOW allow"), Modifier.padding(horizontal = 14.dp))
                    ActionRow(stringResource(R.string.remote_overlay_grant)) { requestOverlay(c) }
                }
                if (remoteOn && RemotePairing.pairedCount(c) > 0) ActionRow(stringResource(R.string.remote_forget)) {
                    RemotePairing.forgetAll(c); version++
                }
                ToggleRow(stringResource(R.string.toggle_ffmpeg), on(Features.FFMPEG_AUDIO), { flip(Features.FFMPEG_AUDIO, it) })
                ToggleRow(stringResource(R.string.toggle_swvideo), on(Features.SOFTWARE_VIDEO), { flip(Features.SOFTWARE_VIDEO, it) })
                ToggleRow(stringResource(R.string.toggle_passthrough), on(Features.PASSTHROUGH), { flip(Features.PASSTHROUGH, it) })
                Note(stringResource(R.string.toggle_engine_note), Modifier.padding(horizontal = 14.dp, vertical = 6.dp))
            }
        }
        item(key = "accel") {
            GlassSection(stringResource(R.string.accel_title)) {
                val accelOn = on(Features.ACCEL)
                ToggleRow(stringResource(R.string.accel_switch), accelOn, { flip(Features.ACCEL, it) }, stringResource(R.string.accel_switch_note))
                if (accelOn) {
                    val threads = remember(version) { Features.accelThreads(c) }
                    val plan = remember(threads) { Accelerator.plan(threads, Accelerator.memoryCap()) }
                    TvNumberStepper(
                        label = stringResource(R.string.accel_threads),
                        value = threads,
                        range = Accelerator.MIN_THREADS..Accelerator.MAX_THREADS,
                        format = { c.getString(R.string.accel_threads_value, it) },
                        onChange = { Features.setAccelThreads(c, it); version++ },
                        detail = stringResource(R.string.accel_plan, plan.chunkBytes shr 20, plan.parallel, (plan.windowBytes shr 20).toInt()),
                    )
                    Row(Modifier.padding(horizontal = 14.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.accel_presets), style = MaterialTheme.typography.labelMedium, color = Mist)
                        Accelerator.PRESETS.forEach { n ->
                            ChoicePill(n.toString(), threads == n) { Features.setAccelThreads(c, n); version++ }
                        }
                    }
                }
                Note(stringResource(R.string.accel_note), Modifier.padding(horizontal = 14.dp, vertical = 6.dp))
            }
        }
        // Only meaningful for AList / OpenList, so it appears with the AList toggle (default off: nothing shown or loaded).
        if (on(Features.ALIST)) item(key = "cloudflare") {
            GlassSection(stringResource(R.string.cf_title)) {
                val cf by CloudflareIp.settings.collectAsState()
                val active = cf.enabled && IpLiteral.isValid(cf.ip)
                ActionRow(stringResource(R.string.cf_title),
                    if (active) stringResource(R.string.cf_entry_note_on, cf.ip) else stringResource(R.string.cf_entry_note_off)) { openCloudflare() }
            }
        }
        item(key = "about") {
            GlassSection(stringResource(R.string.about_title)) {
                val appVersion = try { c.packageManager.getPackageInfo(c.packageName, 0).versionName } catch (t: Throwable) { BuildConfig.VERSION_NAME }
                ActionRow(stringResource(R.string.app_name) + "  " + appVersion, stringResource(R.string.about_developer, Silvra.DEVELOPER)) {}
                ActionRow(stringResource(R.string.about_blog), Silvra.BLOG_URL) { openLink(c, Silvra.BLOG_URL) }
                ActionRow(stringResource(R.string.about_bilibili), Silvra.BILIBILI_LABEL + "  " + Silvra.BILIBILI_URL) { openLink(c, Silvra.BILIBILI_URL) }
                val update by xyz.sam1112220.silvra.core.update.Updater.state.collectAsState()
                ActionRow(stringResource(R.string.update_check),
                    if (update == xyz.sam1112220.silvra.core.update.Updater.State.Checking) stringResource(R.string.update_checking)
                    else stringResource(R.string.update_current, xyz.sam1112220.silvra.core.update.Updater.current)) {
                    xyz.sam1112220.silvra.core.update.Updater.checkNow()
                }
            }
        }
    }
}

/** Opens a link; TVs without a browser show a short message with the address instead of crashing. */
fun openLink(c: Context, url: String) {
    try {
        c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (t: Throwable) {
        try { Toast.makeText(c, c.getString(R.string.about_no_browser, url), Toast.LENGTH_LONG).show() } catch (ignored: Throwable) { }
    }
}

/** Asks for "Display over other apps" so the phone can start playback in the background (PROTOCOL.md §2.6). */
private fun requestOverlay(c: Context) {
    if (Settings.canDrawOverlays(c)) return
    try {
        c.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + c.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (t: Throwable) {
        // Many Android TV builds have no such screen: Settings shows the ADB command instead.
    }
}

fun localIp(): String? = try {
    NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
        .flatMap { it.inetAddresses.toList() }.firstOrNull { it is Inet4Address && it.isSiteLocalAddress }?.hostAddress
} catch (t: Throwable) {
    null
}

