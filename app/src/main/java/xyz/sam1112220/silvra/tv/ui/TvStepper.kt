package xyz.sam1112220.silvra.tv.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import xyz.sam1112220.silvra.tv.R

/**
 * Number setting for the remote, with the same two stages as [TvTextField] so it never traps the D-pad:
 *
 * 1. **Browse** (default): a focus ring only; ▲ ▼ ◀ ▶ move on to the next control.
 * 2. **Adjust**: OK enters it; ◀ ▶ step by one within [range] (hold to repeat). OK, Back or ▲ ▼ leave it, keeping the value.
 *
 * Every step is applied through [onChange] at once (the caller persists it). A number sent from the phone remote
 * (`Input.SendText`) while the stepper has focus is applied too.
 */
@Composable
fun TvNumberStepper(label: String, value: Int, range: IntRange, format: (Int) -> String, onChange: (Int) -> Unit, detail: String? = null) {
    val c = LocalContext.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    var adjusting by remember { mutableStateOf(false) }
    var changed by remember { mutableStateOf(false) }
    val latest by rememberUpdatedState(value)
    val latestChange by rememberUpdatedState(onChange)

    fun set(v: Int) {
        val n = v.coerceIn(range.first, range.last)
        if (n != latest) { latestChange(n); changed = true }
    }
    fun finish() {
        if (adjusting && changed) Toast.makeText(c, R.string.saved, Toast.LENGTH_SHORT).show()
        adjusting = false
        changed = false
    }

    val field = remember(label) {
        TvInputFocus.Field(label) { text ->
            val n = text.trim().toIntOrNull()
            if (n != null && n in range) { set(n); true } else false
        }
    }
    DisposableEffect(focused) {
        if (focused) TvInputFocus.current = field
        onDispose { if (TvInputFocus.current === field) TvInputFocus.current = null }
    }
    BackHandler(enabled = adjusting) { finish() }

    val shape = RoundedCornerShape(12.dp)
    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = Mist)
            if (focused) {
                Spacer(Modifier.width(10.dp))
                Text(stringResource(if (adjusting) R.string.stepper_adjusting else R.string.stepper_press_ok), fontSize = 12.sp, color = Accent)
            }
        }
        Row(
            Modifier.padding(top = 6.dp).fillMaxWidth()
                .onFocusChanged { if (!it.isFocused) finish() }
                .onPreviewKeyEvent { e ->
                    val ok = e.key == Key.DirectionCenter || e.key == Key.Enter || e.key == Key.NumPadEnter
                    when {
                        // OK toggles the stage on key-up, so one press never does two things.
                        ok -> { if (e.type == KeyEventType.KeyUp) { if (adjusting) finish() else { adjusting = true; changed = false } }; true }
                        !adjusting -> false
                        e.key == Key.DirectionLeft -> { if (e.type == KeyEventType.KeyDown) set(latest - 1); true }
                        e.key == Key.DirectionRight -> { if (e.type == KeyEventType.KeyDown) set(latest + 1); true }
                        else -> false        // ▲ ▼ leave the stepper (focus moves, which ends adjusting)
                    }
                }
                .semantics { contentDescription = label; stateDescription = format(value) }
                .focusable(interactionSource = interaction)
                .clip(shape)
                .background(if (adjusting || focused) GlassStrong else Glass)
                .border(BorderStroke(if (adjusting || focused) 2.dp else 1.dp, if (adjusting) Accent else if (focused) Silver else GlassEdge), shape)
                .padding(horizontal = 18.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Arrow("◀", adjusting && value > range.first)
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                Text(format(value), fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = if (adjusting) Accent else Silver)
            }
            Arrow("▶", adjusting && value < range.last)
        }
        detail?.let { Note(it, Modifier.padding(top = 4.dp, start = 2.dp)) }
    }
}

@Composable
private fun Arrow(glyph: String, lit: Boolean) {
    Text(glyph, fontSize = 16.sp, color = if (lit) Accent else Mist.copy(alpha = 0.45f))
}
