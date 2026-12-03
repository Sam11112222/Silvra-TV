package xyz.sam1112220.silvra.tv.ui

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import xyz.sam1112220.silvra.core.net.CloudflareIp
import xyz.sam1112220.silvra.core.net.CloudflareRanges
import xyz.sam1112220.silvra.core.net.CloudflareScanner
import xyz.sam1112220.silvra.core.net.IpLiteral
import xyz.sam1112220.silvra.tv.Library
import xyz.sam1112220.silvra.tv.R
import java.util.Locale

private fun speedText(kbps: Int): String = if (kbps >= 1024) String.format(Locale.ROOT, "%.1f MB", kbps / 1024.0) else "$kbps KB"

/**
 * Cloudflare Preferred IP on the TV: current IP (on / off, clear), a manual IP, the auto-find benchmark with its
 * options and the results list. Runs in this screen's scope: Back stops a running scan.
 */
@Composable
fun CloudflareScreen() {
    val c = LocalContext.current
    val settings by CloudflareIp.settings.collectAsState()
    val scan by CloudflareIp.scan.collectAsState()
    val scope = rememberCoroutineScope()
    var job by remember { mutableStateOf<Job?>(null) }
    var manual by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var custom by remember { mutableStateOf(settings.customCandidates) }
    var importUrl by remember { mutableStateOf(settings.importUrl) }
    var importing by remember { mutableStateOf(false) }
    val first = remember { FocusRequester() }
    LaunchedEffect(settings.customCandidates) { custom = settings.customCandidates }
    LaunchedEffect(Unit) { first.requestWhenReady() }
    fun saveCustom() { if (custom != settings.customCandidates) CloudflareIp.update { it.copy(customCandidates = custom) } }
    DisposableEffect(Unit) {
        onDispose {
            job?.cancel()
            saveCustom()
        }
    }
    val servers = CloudflareIp.servers()
    val valid = IpLiteral.isValid(settings.ip)
    val shown = if (scan.running || scan.top.isNotEmpty()) scan.top else settings.results

    GlassPage(top = 36.dp) {
        item(key = "title") {
            Text(stringResource(R.string.cf_title), Modifier.padding(start = 6.dp, bottom = 4.dp), style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold, color = Silver)
        }
        item(key = "current") {
            GlassSection(stringResource(R.string.cf_current)) {
                Box(Modifier.focusRequester(first)) {
                    ActionRow(if (valid) settings.ip else stringResource(R.string.cf_none),
                        when {
                            servers.isEmpty() -> stringResource(R.string.cf_no_servers)
                            valid && !settings.enabled -> stringResource(R.string.cf_paused)
                            else -> stringResource(R.string.cf_active_for, servers.joinToString(", ") { if (it.port == 443 || it.port == 80) it.host else "${it.host}:${it.port}" })
                        }) {}
                }
                if (valid) ToggleRow(stringResource(R.string.cf_use), settings.enabled, { CloudflareIp.setEnabled(it) })
                if (settings.ip.isNotEmpty()) ActionRow(stringResource(R.string.cf_clear)) { CloudflareIp.clear(); message = c.getString(R.string.cf_cleared) }
            }
        }
        item(key = "manual") {
            GlassSection(stringResource(R.string.cf_manual)) {
                Column(Modifier.padding(horizontal = 14.dp)) {
                    TvTextField(stringResource(R.string.cf_manual), manual, { manual = it }, hint = stringResource(R.string.cf_manual_hint), toastOnCommit = false,
                        onCommit = { text ->
                            if (text.isNotBlank()) {
                                val ip = IpLiteral.normalize(text)
                                message = if (ip == null) c.getString(R.string.cf_invalid_ip) else {
                                    CloudflareIp.select(ip)
                                    manual = ""
                                    c.getString(R.string.cf_applied, ip)
                                }
                            }
                        })
                    ButtonRow {
                        GlassButton(stringResource(R.string.cf_apply), onClick = {
                            val ip = IpLiteral.normalize(manual)
                            message = if (ip == null) c.getString(R.string.cf_invalid_ip) else {
                                CloudflareIp.select(ip)
                                manual = ""
                                c.getString(R.string.cf_applied, ip) + if (ip.contains(':') || CloudflareRanges.isCloudflare(ip)) "" else " " + c.getString(R.string.cf_not_cloudflare, ip)
                            }
                        })
                    }
                    message?.let { Note(it) }
                }
            }
        }
        item(key = "options") {
            GlassSection(stringResource(R.string.cf_scan_section)) {
                Note(stringResource(R.string.cf_sample), Modifier.padding(horizontal = 14.dp))
                PillRow(listOf(CloudflareIp.SAMPLE_QUICK to R.string.cf_sample_quick, CloudflareIp.SAMPLE_STANDARD to R.string.cf_sample_standard, CloudflareIp.SAMPLE_DEEP to R.string.cf_sample_deep)
                    .map { (n, label) -> Triple(stringResource(label) + " · " + n, settings.sampleSize == n) { CloudflareIp.update { it.copy(sampleSize = n) } } })
                Note(stringResource(R.string.cf_ports), Modifier.padding(horizontal = 14.dp))
                PillRow(listOf(Triple(stringResource(R.string.cf_ports_auto, CloudflareIp.autoPorts().joinToString(", ") { it.first.toString() }), settings.ports.isEmpty()) {
                    CloudflareIp.update { it.copy(ports = emptyList()) }
                }) + CloudflareRanges.HTTPS_PORTS.map { p ->
                    Triple(p.toString(), p in settings.ports) { CloudflareIp.update { s -> s.copy(ports = if (p in s.ports) s.ports - p else (s.ports + p).takeLast(3)) } }
                })
                Note(stringResource(R.string.cf_ports_note), Modifier.padding(horizontal = 14.dp))
                ToggleRow(stringResource(R.string.cf_builtin), settings.builtInRanges, { on -> CloudflareIp.update { it.copy(builtInRanges = on) } }, stringResource(R.string.cf_builtin_note))
                ToggleRow(stringResource(R.string.cf_speed_test), settings.speedTest, { on -> CloudflareIp.update { it.copy(speedTest = on) } }, stringResource(R.string.cf_speed_test_note))
                Column(Modifier.padding(horizontal = 14.dp)) {
                    TvTextField(stringResource(R.string.cf_custom), custom, { custom = it }, hint = stringResource(R.string.cf_custom_hint),
                        onCommit = { text -> CloudflareIp.update { it.copy(customCandidates = text) } })
                    val parsed = remember(custom) { CloudflareRanges.parseList(custom) }
                    if (custom.isNotBlank()) Note(stringResource(R.string.cf_custom_count, parsed.ips.size, parsed.cidrs.size))
                    TvTextField(stringResource(R.string.cf_import_url), importUrl, { importUrl = it }, hint = "https://…/ips.txt",
                        onCommit = { text -> CloudflareIp.update { it.copy(importUrl = text.trim()) } })
                    ButtonRow {
                        GlassButton(stringResource(R.string.cf_import), enabled = !importing && !scan.running && importUrl.isNotBlank(), onClick = {
                            importing = true
                            scope.launch {
                                message = try {
                                    val p = CloudflareIp.importCandidates(importUrl, Library.userAgent)
                                    c.getString(R.string.cf_imported, p.ips.size, p.cidrs.size)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (t: Throwable) {
                                    c.getString(R.string.cf_import_failed, t.message ?: t.javaClass.simpleName)
                                } finally {
                                    importing = false
                                }
                            }
                        })
                    }
                }
            }
        }
        item(key = "run") {
            Column(Modifier.fillMaxWidth().padding(top = 18.dp)) {
                ButtonRow {
                    if (scan.running) GlassButton(stringResource(R.string.cf_stop), onClick = { job?.cancel() })
                    else PrimaryButton(stringResource(R.string.cf_auto_find), icon = "⚡", onClick = {
                        saveCustom()
                        message = null
                        job = scope.launch { CloudflareIp.runScan(Library.userAgent) }
                    })
                }
                ScanStatus(scan)
                if (scan.running) Note(stringResource(R.string.cf_leave_note), Modifier.padding(horizontal = 6.dp))
                else if (settings.lastScanAt > 0) Note(stringResource(R.string.cf_last_scan,
                    DateUtils.getRelativeTimeSpanString(settings.lastScanAt, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()),
                    Modifier.padding(horizontal = 6.dp))
            }
        }
        if (shown.isNotEmpty()) item(key = "results") {
            GlassSection(stringResource(R.string.cf_results)) {
                Note(stringResource(R.string.cf_pick_note), Modifier.padding(horizontal = 14.dp))
                shown.forEach { r ->
                    val inUse = settings.enabled && r.ip == settings.ip
                    val extra = listOfNotNull(
                        when {
                            r.speedKBps > 0 -> stringResource(R.string.cf_speed_value, speedText(r.speedKBps))
                            r.speedKBps == 0 -> stringResource(R.string.cf_speed_failed)
                            else -> null
                        },
                        if (r.verified == true) stringResource(R.string.cf_verified) else null,
                        if (inUse) stringResource(R.string.cf_in_use) else null,
                    )
                    ActionRow((if (inUse) "✓  " else "") + r.ip,
                        (listOf(stringResource(R.string.cf_result_line, r.lossPercent, r.tcpMs, r.tlsMs)) + extra).joinToString("  ·  "),
                        selected = inUse) {
                        if (!scan.running) {
                            CloudflareIp.select(r.ip)
                            message = c.getString(R.string.cf_applied, r.ip)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PillRow(pills: List<Triple<String, Boolean, () -> Unit>>) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)) {
        items(pills, key = { it.first }) { (text, selected, onClick) -> ChoicePill(text, selected, onClick) }
    }
}

@Composable
private fun ScanStatus(scan: CloudflareIp.ScanState) {
    if (scan.running) {
        val fraction = if (scan.total > 0) (scan.done.toFloat() / scan.total).coerceIn(0f, 1f) else 0f
        Box(Modifier.padding(horizontal = 6.dp, vertical = 8.dp).fillMaxWidth().height(6.dp).clip(RoundedCornerShape(50)).background(GlassStrong)) {
            Box(Modifier.fillMaxWidth(if (scan.phase == null) 0.08f else fraction).fillMaxHeight().clip(RoundedCornerShape(50)).background(Accent))
        }
        Text(
            when (scan.phase) {
                null -> stringResource(R.string.cf_phase_preparing)
                CloudflareScanner.Phase.LATENCY -> stringResource(R.string.cf_phase_latency, scan.done, scan.total, scan.reachable)
                CloudflareScanner.Phase.SPEED -> stringResource(R.string.cf_phase_speed, scan.done + 1, scan.total)
                CloudflareScanner.Phase.VERIFY -> stringResource(R.string.cf_phase_verify)
            },
            Modifier.padding(horizontal = 6.dp), color = Silver, style = MaterialTheme.typography.bodyMedium,
        )
        return
    }
    val text = when (scan.note) {
        CloudflareIp.Note.NONE -> null
        CloudflareIp.Note.SELECTED -> stringResource(R.string.cf_done_selected, scan.detail.orEmpty())
        CloudflareIp.Note.NOTHING_REACHABLE -> stringResource(R.string.cf_done_nothing)
        CloudflareIp.Note.NOT_VERIFIED -> stringResource(R.string.cf_done_unverified, scan.detail.orEmpty())
        CloudflareIp.Note.NO_CANDIDATES -> stringResource(R.string.cf_done_no_candidates)
        CloudflareIp.Note.CANCELLED -> stringResource(R.string.cf_done_cancelled)
        CloudflareIp.Note.FAILED -> stringResource(R.string.cf_done_failed, scan.detail.orEmpty())
    }
    text?.let { Text(it, Modifier.padding(horizontal = 6.dp, vertical = 6.dp), color = if (scan.note == CloudflareIp.Note.SELECTED) Accent else Silver, style = MaterialTheme.typography.bodyMedium) }
}
