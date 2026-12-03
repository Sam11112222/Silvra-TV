package xyz.sam1112220.silvra.tv.ui

import android.app.Activity
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import kotlinx.coroutines.launch
import xyz.sam1112220.silvra.core.update.UpdateException
import xyz.sam1112220.silvra.core.update.Updater
import xyz.sam1112220.silvra.tv.R

/** Chinese / English message for an update failure. */
fun updateMessage(c: Context, e: UpdateException): String = when (e.kind) {
    UpdateException.Kind.NETWORK -> c.getString(R.string.update_err_network)
    UpdateException.Kind.TIMEOUT -> c.getString(R.string.update_err_timeout)
    UpdateException.Kind.NOT_FOUND -> c.getString(R.string.update_err_not_found)
    UpdateException.Kind.RATE_LIMITED -> c.getString(R.string.update_err_rate_limit)
    UpdateException.Kind.NO_APK -> c.getString(R.string.update_err_no_apk)
    UpdateException.Kind.HTTP -> c.getString(R.string.update_err_http, e.code)
    UpdateException.Kind.STORAGE -> c.getString(R.string.update_err_storage)
    UpdateException.Kind.INCOMPLETE -> c.getString(R.string.update_err_incomplete)
    UpdateException.Kind.WRONG_PACKAGE -> c.getString(R.string.update_err_wrong_package)
    UpdateException.Kind.NOT_NEWER -> c.getString(R.string.update_err_not_newer)
    UpdateException.Kind.INSTALL_FAILED -> c.getString(R.string.update_err_install)
}

/**
 * Update dialogs for the remote: a frosted glass card with the release notes (▲ ▼ scroll them when focused), live
 * download progress with speed, and focusable buttons. The first button is focused when a dialog opens.
 */
@Composable
fun UpdateDialog() {
    val s by Updater.state.collectAsState()
    val c = LocalContext.current
    val activity = c as? Activity
    val appName = stringResource(R.string.app_name)
    when (val st = s) {
        Updater.State.Idle, Updater.State.Checking -> {}
        is Updater.State.UpToDate -> UpdateCard(stringResource(R.string.update_up_to_date_title), onBack = Updater::dismiss) {
            Body(stringResource(R.string.update_up_to_date, st.current))
            Buttons { first -> PrimaryButton(stringResource(R.string.update_ok), onClick = Updater::dismiss, modifier = first, icon = null) }
        }
        is Updater.State.Available -> UpdateCard(stringResource(R.string.update_found_title, st.release.version), onBack = Updater::dismiss) {
            Text(stringResource(R.string.update_notes), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = Mist)
            Notes(st.release.notes.ifEmpty { stringResource(R.string.update_no_notes) })
            if (st.release.apkSize > 0) Note(Updater.size(st.release.apkSize))
            Buttons { first ->
                PrimaryButton(stringResource(R.string.update_now), onClick = { Updater.download(c, st.release) }, modifier = first, icon = null)
                GlassButton(stringResource(R.string.update_later), onClick = Updater::dismiss)
            }
        }
        is Updater.State.Downloading -> UpdateCard(stringResource(R.string.update_found_title, st.release.version), onBack = {}) {
            Body(if (st.percent >= 0) stringResource(R.string.update_downloading, st.percent) else stringResource(R.string.update_downloading_plain))
            Box(Modifier.padding(vertical = 14.dp).fillMaxWidth().height(8.dp).clip(RoundedCornerShape(50)).background(GlassStrong)) {
                Box(Modifier.fillMaxWidth(if (st.percent >= 0) st.percent / 100f else 0.08f).fillMaxHeight().clip(RoundedCornerShape(50)).background(Accent))
            }
            Note(stringResource(R.string.update_progress_detail, Updater.size(st.done), if (st.total > 0) Updater.size(st.total) else "?", Updater.size(st.bytesPerSecond)))
            Buttons { first -> GlassButton(stringResource(R.string.update_cancel), onClick = Updater::cancelDownload, modifier = first) }
        }
        is Updater.State.Ready -> {
            // Straight to the system installer when the download finishes (once; the dialog stays for a retry).
            LaunchedEffect(st.file, st.launched) { if (!st.launched) activity?.let(Updater::install) }
            UpdateCard(stringResource(R.string.update_ready_title), onBack = Updater::dismiss) {
                Body(stringResource(R.string.update_ready_text, st.release.version))
                Buttons { first ->
                    PrimaryButton(stringResource(R.string.update_install), onClick = { activity?.let(Updater::install) }, modifier = first, icon = null)
                    GlassButton(stringResource(R.string.update_later), onClick = Updater::dismiss)
                }
            }
        }
        is Updater.State.NeedsPermission -> UpdateCard(stringResource(R.string.update_permission_title), onBack = Updater::dismiss) {
            Body(if (st.settingsMissing) stringResource(R.string.update_permission_missing, appName) else stringResource(R.string.update_permission_text, appName))
            Buttons { first ->
                PrimaryButton(stringResource(R.string.update_permission_open), onClick = { activity?.let(Updater::install) }, modifier = first, icon = null)
                GlassButton(stringResource(R.string.update_cancel), onClick = Updater::dismiss)
            }
        }
        is Updater.State.Failed -> UpdateCard(stringResource(R.string.update_failed_title), onBack = Updater::dismiss) {
            Body(updateMessage(c, st.error))
            Buttons { first ->
                PrimaryButton(stringResource(R.string.update_retry), onClick = { st.release?.let { Updater.download(c, it) } ?: Updater.checkNow() }, modifier = first, icon = null)
                GlassButton(stringResource(R.string.update_close), onClick = Updater::dismiss)
            }
        }
    }
}

@Composable
private fun UpdateCard(title: String, onBack: () -> Unit, content: @Composable () -> Unit) {
    Dialog(onDismissRequest = onBack, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(
                Modifier.width(680.dp).clip(RoundedCornerShape(26.dp)).background(Color(0xF2141923))
                    .border(BorderStroke(1.dp, GlassEdge), RoundedCornerShape(26.dp)).padding(horizontal = 36.dp, vertical = 30.dp),
            ) {
                Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = Color.White)
                Column(Modifier.padding(top = 14.dp)) { content() }
            }
        }
    }
}

@Composable
private fun Body(text: String) {
    Text(text, color = Silver, fontSize = 17.sp, lineHeight = 25.sp)
}

/** Release notes; focusable so ▲ / ▼ scroll long text, and leave to the buttons at the end. */
@Composable
private fun Notes(text: String) {
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    Box(
        Modifier.padding(top = 10.dp).fillMaxWidth().heightIn(max = 230.dp).clip(RoundedCornerShape(14.dp))
            .background(if (focused) GlassStrong else Glass)
            .border(BorderStroke(if (focused) 2.dp else 1.dp, if (focused) Silver else GlassEdge), RoundedCornerShape(14.dp))
            .onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (e.key) {
                    Key.DirectionDown -> if (scroll.value < scroll.maxValue) { scope.launch { scroll.animateScrollBy(140f) }; true } else false
                    Key.DirectionUp -> if (scroll.value > 0) { scope.launch { scroll.animateScrollBy(-140f) }; true } else false
                    else -> false
                }
            }
            .focusable(interactionSource = interaction)
            .verticalScroll(scroll)
            .padding(16.dp),
    ) {
        Text(text, color = Silver, fontSize = 15.sp, lineHeight = 23.sp)
    }
}

@Composable
private fun Buttons(content: @Composable (first: Modifier) -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestWhenReady() }
    Row(Modifier.padding(top = 22.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        content(Modifier.focusRequester(focus))
    }
}
