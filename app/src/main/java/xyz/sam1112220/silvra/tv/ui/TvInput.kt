package xyz.sam1112220.silvra.tv.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import xyz.sam1112220.silvra.tv.R

/**
 * The text field the remote is focused on (browse or edit state), so text typed on the phone can be written into it.
 * Main thread only.
 */
object TvInputFocus {
    class Field(val label: String, val fill: (String) -> Boolean)

    @Volatile var current: Field? = null
        internal set
}

/**
 * Text field for the remote, with two stages:
 *
 * 1. **Browse** (default): moving onto it only shows a focus ring. There is no text editor underneath, so no cursor,
 *    no keyboard, and ▲ ▼ ◀ ▶ simply move on to the next control.
 * 2. **Edit**: OK / Enter opens the editor with cursor and on-screen keyboard.
 *
 * Back, the keyboard's Done key or moving away commits: the edit mode closes, [onCommit] runs (the same persistence as
 * the screen's Save action, with a short "已保存" toast when [toastOnCommit]) and focus returns to the field in browse
 * state. Fields of a larger form pass no [onCommit]: their value is kept for the form's own save button.
 *
 * Text sent from the phone remote (`Input.SendText`) is written into whichever field has focus, in either stage, and
 * committed the same way.
 */
@Composable
fun TvTextField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    password: Boolean = false,
    hint: String? = null,
    onCommit: ((String) -> Unit)? = null,
    toastOnCommit: Boolean = true,
) {
    val c = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current
    val outer = remember { FocusRequester() }
    val inner = remember { FocusRequester() }
    val interaction = remember { MutableInteractionSource() }
    val browseFocused by interaction.collectIsFocusedAsState()
    var editing by remember { mutableStateOf(false) }
    var editorFocused by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf(TextFieldValue(value)) }
    var returnFocus by remember { mutableStateOf(false) }
    val latestValue by rememberUpdatedState(value)
    val latestChange by rememberUpdatedState(onChange)
    val latestCommit by rememberUpdatedState(onCommit)

    fun commit(text: String, viaRemote: Boolean, stayHere: Boolean = true): Boolean {
        val wasEditing = editing
        editing = false
        keyboard?.hide()
        if (text != latestValue) latestChange(text)
        val save = latestCommit
        save?.invoke(text)
        if (save != null && toastOnCommit && !viaRemote && (wasEditing || text != latestValue)) {
            Toast.makeText(c, R.string.saved, Toast.LENGTH_SHORT).show()
        }
        returnFocus = stayHere
        return save != null
    }

    // Registered while focused in either stage, for text sent from the phone.
    val field = remember(label) { TvInputFocus.Field(label) { text -> commit(text, viaRemote = true) } }
    val hasFocus = browseFocused || editorFocused
    DisposableEffect(hasFocus) {
        if (hasFocus) TvInputFocus.current = field
        onDispose { if (TvInputFocus.current === field) TvInputFocus.current = null }
    }

    // Back while editing commits (and is not passed on to close the screen).
    BackHandler(enabled = editing) { commit(draft.text, viaRemote = false) }

    LaunchedEffect(editing) {
        if (editing) {
            inner.requestWhenReady()
            keyboard?.show()
        }
    }
    // Back to browse state with the focus ring on this field, once it is focusable again.
    LaunchedEffect(editing, returnFocus) {
        if (!editing && returnFocus) {
            returnFocus = false
            androidx.compose.runtime.withFrameNanos { }
            outer.requestWhenReady()
        }
    }

    val shape = RoundedCornerShape(12.dp)
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = Mist)
            if (browseFocused && !editing) {
                Spacer(Modifier.width(10.dp))
                Text(stringResource(R.string.input_press_ok), fontSize = 12.sp, color = Accent)
            } else if (editing) {
                Spacer(Modifier.width(10.dp))
                Text(stringResource(if (onCommit != null) R.string.input_editing_save else R.string.input_editing), fontSize = 12.sp, color = Accent)
            }
        }
        Box(
            Modifier.padding(top = 6.dp).fillMaxWidth()
                .focusRequester(outer)
                .onKeyEvent { e ->
                    val ok = e.key == Key.DirectionCenter || e.key == Key.Enter || e.key == Key.NumPadEnter
                    if (!ok || editing) return@onKeyEvent false
                    // Enter edit mode on key-up, so the same key press does not reach the new editor or keyboard.
                    if (e.type == KeyEventType.KeyUp) {
                        draft = TextFieldValue(latestValue, TextRange(latestValue.length))
                        editing = true
                    }
                    true
                }
                .focusable(enabled = !editing, interactionSource = interaction)
                .clip(shape)
                .background(if (editing || browseFocused) GlassStrong else Glass)
                .border(BorderStroke(if (editing || browseFocused) 2.dp else 1.dp, if (editing) Accent else if (browseFocused) Silver else GlassEdge), shape)
                .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            if (editing) {
                BasicTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    singleLine = true,
                    textStyle = TextStyle(color = Silver, fontSize = 18.sp),
                    cursorBrush = SolidColor(Accent),
                    visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
                    keyboardOptions = KeyboardOptions(keyboardType = if (password) KeyboardType.Password else KeyboardType.Text, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { commit(draft.text, viaRemote = false) }),
                    modifier = Modifier.fillMaxWidth()
                        .focusRequester(inner)
                        .onFocusChanged { s ->
                            val was = editorFocused
                            editorFocused = s.isFocused
                            // Leaving the editor any other way (focus moved by the system) also commits.
                            // (focus stays where it went: no pulling back onto this field)
                            if (was && !s.isFocused && editing) commit(draft.text, viaRemote = false, stayHere = false)
                        }
                        .onPreviewKeyEvent { e ->
                            if (e.key == Key.Back && e.type == KeyEventType.KeyUp) { commit(draft.text, viaRemote = false); true }
                            else e.key == Key.Back
                        },
                )
            } else {
                val shown = if (password) "•".repeat(value.length.coerceAtMost(32)) else value
                if (shown.isEmpty()) Text(hint ?: "", color = Mist.copy(alpha = 0.6f), style = MaterialTheme.typography.bodyLarge, maxLines = 1)
                else Text(shown, color = Silver, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
