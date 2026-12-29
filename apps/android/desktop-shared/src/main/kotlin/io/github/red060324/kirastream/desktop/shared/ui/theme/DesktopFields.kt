package io.github.red060324.kirastream.desktop.shared.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.red060324.kirastream.desktop.shared.ui.LocalNavigation

/** A focus loss for the previous editor must not undo a focus gain on a new one, including dialogs. */
@Composable
private fun GuardedEditor(
    text: String,
    onChange: (String) -> Unit,
    content: @Composable (TextFieldValue, (TextFieldValue) -> Unit, Modifier) -> Unit,
) {
    val nav = LocalNavigation.current
    val token = remember { Any() }
    var focused by remember { mutableStateOf(false) }
    var previous by remember { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
    val value = if (previous.text == text) previous else TextFieldValue(text, TextRange(text.length))
    DisposableEffect(nav, token) { onDispose { nav.focus(token, false, false) } }
    content(value, { next ->
        previous = next
        nav.focus(token, focused, next.composition != null)
        if (text != next.text) onChange(next.text)
    }, Modifier.onFocusChanged {
        focused = it.isFocused
        nav.focus(token, focused, value.composition != null)
    })
}

@Composable
internal fun DesktopInput(
    text: String,
    label: String,
    modifier: Modifier = Modifier,
    singleLine: Boolean = true,
    onChange: (String) -> Unit,
) {
    GuardedEditor(text, onChange) { value, change, guard ->
        OutlinedTextField(
            value, change, modifier.then(guard), label = { Text(label) }, singleLine = singleLine,
            shape = RoundedCornerShape(12.dp), maxLines = if (singleLine) 1 else 6,
            textStyle = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
internal fun DesktopSearchField(
    text: String,
    label: String,
    tag: String,
    modifier: Modifier = Modifier,
    requestFocusTick: Int,
    onChange: (String) -> Unit,
    onClear: () -> Unit,
    onSearch: () -> Unit,
) {
    val requester = remember { FocusRequester() }
    GuardedEditor(text, onChange) { value, change, guard ->
        BasicTextField(
            value, change,
            modifier.testTag("${tag}_input").focusRequester(requester).then(guard)
                .semantics { contentDescription = label }
                .onPreviewKeyEvent {
                    if (it.type == KeyEventType.KeyDown && it.key == Key.Enter && value.composition == null) {
                        onSearch()
                        true
                    } else false
                },
            singleLine = true, textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.onSurface, fontSize = 15.sp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { onSearch() }),
            cursorBrush = SolidColor(colors.primary),
            decorationBox = { editor ->
                Row(Modifier.fillMaxWidth().height(46.dp).background(colors.surfaceContainer, RoundedCornerShape(15.dp))
                    .padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Search, null, Modifier.size(20.dp), colors.onSurfaceVariant)
                    Box(Modifier.weight(1f).padding(horizontal = 9.dp)) {
                        if (value.text.isEmpty()) Muted(label, lines = 1)
                        editor()
                    }
                    if (value.text.isNotEmpty()) {
                        KiraIconButton(Icons.Rounded.Close, "清除搜索", Modifier.size(38.dp).testTag("${tag}_clear"),
                            size = 17.dp, onClick = onClear)
                    }
                    TextButton(onClick = onSearch, modifier = Modifier.hand().testTag("${tag}_button")) { Text("搜索") }
                }
            },
        )
    }
    LaunchedEffect(requestFocusTick) {
        if (requestFocusTick > 0) requester.requestFocus()
    }
}
