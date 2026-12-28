package org.ccncemu.android.ui

import android.content.ClipData
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.ccncemu.android.R
import org.ccncemu.core.VmSession

@Composable
fun ConsolePanel(session: VmSession, modifier: Modifier = Modifier) {
    val lines by produceState(session.console.snapshot(), session) {
        var revision = -1L
        while (true) {
            if (session.console.revision != revision) {
                revision = session.console.revision
                value = session.console.snapshot()
            }
            delay(200)
        }
    }
    ConsoleView(lines, onCommand = session::typeConsole, modifier)
}

/** The serial console: what the guest prints, and a line to type commands. */
@Composable
fun ConsoleView(lines: List<String>, onCommand: (String) -> Unit, modifier: Modifier = Modifier) {
    val list = rememberLazyListState(initialFirstVisibleItemIndex = maxOf(0, lines.size - 1))
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val activity = LocalActivity.current as? MainActivity
    var command by remember { mutableStateOf("") }
    // Follow the output unless the user scrolled back.
    LaunchedEffect(lines) { if (!list.canScrollForward || !list.lastScrolledBackward) list.scrollToItem(maxOf(0, lines.size - 1)) }
    DisposableEffect(activity) { onDispose { activity?.typing = false } }

    Surface(modifier, color = MaterialTheme.colorScheme.surfaceContainerLowest) {
        Column(Modifier.imePadding()) {
            SelectionContainer(Modifier.weight(1f).fillMaxWidth()) {
                LazyColumn(Modifier.padding(horizontal = 10.dp), list) {
                    items(lines) { Text(it, style = Monospace) }
                }
            }
            Row(Modifier.fillMaxWidth().padding(8.dp, 4.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
                val send = {
                    onCommand(command)
                    command = ""
                }
                OutlinedTextField(
                    command, { command = it }, Modifier.weight(1f).onFocusChanged { activity?.typing = it.hasFocus },
                    textStyle = Monospace, singleLine = true, placeholder = { Text(stringResource(R.string.console_hint), style = Monospace) },
                    keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { send() }),
                )
                IconButton(onClick = send) { Icon(painterResource(R.drawable.ic_send), stringResource(R.string.action_send)) }
                IconButton(onClick = {
                    scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("ccNC", lines.joinToString("\n")))) }
                }) { Icon(painterResource(R.drawable.ic_copy), stringResource(R.string.action_copy)) }
            }
        }
    }
}

private val Monospace = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 16.sp)
