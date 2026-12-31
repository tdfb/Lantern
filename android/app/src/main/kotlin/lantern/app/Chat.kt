package lantern.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
fun ChatScreen(chat: LanternViewModel, onCheck: () -> Unit, onTalk: () -> Unit) {
    // a long reply shouldn't be interrupted by the screen going dark
    val view = LocalView.current
    val busy = chat.busy
    DisposableEffect(busy) {
        view.keepScreenOn = busy
        onDispose { view.keepScreenOn = false }
    }

    Column(Modifier.fillMaxSize()) {
        Header(chat, onCheck)
        HorizontalDivider()
        Turns(chat, Modifier.weight(1f).fillMaxWidth())
        chat.speechProblem?.let {
            Text(it, Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.tertiary)
        }
        Composer(chat, onTalk)
    }
}

@Composable
private fun Header(chat: LanternViewModel, onCheck: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }
    var unpairing by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                chat.model?.name ?: "Lantern",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.secondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = { if (chat.turns.isNotEmpty()) clearing = true },
                enabled = chat.turns.isNotEmpty(),
            ) { Text("New chat") }
            Box {
                TextButton(onClick = { menu = true }) { Text("⋮") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text("Check connection") },
                        onClick = { menu = false; onCheck() },
                        enabled = !chat.busy,
                    )
                    if (chat.speech.speak.isNotEmpty()) {
                        DropdownMenuItem(
                            text = { Text((if (chat.readReplies) "✓ " else "") + "Read replies aloud") },
                            onClick = { menu = false; chat.readReplies(!chat.readReplies) },
                        )
                    }
                    if (chat.speech.listen) {
                        listOf(null to "Any language", "en" to "English", "pt" to "Português").forEach { (code, name) ->
                            DropdownMenuItem(
                                text = { Text((if (chat.language == code) "✓ " else "") + "I speak: $name") },
                                onClick = { menu = false; chat.speakIn(code) },
                            )
                        }
                    }
                    DropdownMenuItem(
                        text = { Text("Unpair") },
                        onClick = { menu = false; unpairing = true },
                    )
                }
            }
        }
        Levels(chat)
        val problem = chat.problem
        if (chat.checking) {
            Text("Connecting…", color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else if (problem != null) {
            Text(problem, color = MaterialTheme.colorScheme.error)
            TextButton(onClick = onCheck) { Text("Try again") }
        }
    }

    if (clearing) {
        Confirm(
            title = "Start a new chat?",
            text = "This one isn't saved yet: history comes in a later version.",
            yes = "New chat",
            onYes = { clearing = false; chat.newChat() },
            onNo = { clearing = false },
        )
    }
    if (unpairing) {
        Confirm(
            title = "Unpair this phone?",
            text = "To remove it on the desktop too, run \"lantern-gateway revoke\" there.",
            yes = "Unpair",
            onYes = { unpairing = false; chat.unpair() },
            onNo = { unpairing = false },
        )
    }
}

@Composable
private fun Confirm(title: String, text: String, yes: String, onYes: () -> Unit, onNo: () -> Unit) =
    AlertDialog(
        onDismissRequest = onNo,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = { TextButton(onClick = onYes) { Text(yes) } },
        dismissButton = { TextButton(onClick = onNo) { Text("Cancel") } },
    )

@Composable
private fun Levels(chat: LanternViewModel) {
    val levels = chat.model?.levels.orEmpty()
    if (levels.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }, contentPadding = PaddingValues(0.dp)) {
            Text("Thinking: ${chat.level.orEmpty()} ▾")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            levels.forEach { level ->
                DropdownMenuItem(
                    text = { Text(level) },
                    onClick = { open = false; chat.pick(level) },
                )
            }
        }
    }
}

@Composable
private fun Turns(chat: LanternViewModel, modifier: Modifier) {
    val list = rememberLazyListState()
    val turns = chat.turns
    val last = turns.lastOrNull()

    // keep to the end as a reply grows, unless you have scrolled away from it
    var follow by remember { mutableStateOf(true) }
    val dragged by list.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(dragged, list.isScrollInProgress) {
        if (dragged) follow = false
        else if (!list.isScrollInProgress) follow = !list.canScrollForward
    }
    LaunchedEffect(last) { follow = true }
    LaunchedEffect(follow) {
        if (!follow) return@LaunchedEffect
        // whether there is more below, because the reply grew or the keyboard came up
        snapshotFlow {
            Triple(list.canScrollForward, list.layoutInfo.viewportSize, list.isScrollInProgress)
        }.collect { (more, _, moving) ->
            // the item after the last turn: going to it goes all the way down
            if (more && !moving) list.scrollToItem(turns.size)
        }
    }

    if (turns.isEmpty()) {
        Box(modifier, contentAlignment = Alignment.Center) {
            Text(
                "Ask the model on your desktop something.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        return
    }
    LazyColumn(
        state = list,
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        itemsIndexed(turns, key = { _, turn -> System.identityHashCode(turn) }) { i, turn ->
            TurnView(turn, chat, latest = i == turns.lastIndex)
        }
        item { Spacer(Modifier.height(1.dp)) }
    }
}

@Composable
private fun TurnView(turn: Turn, chat: LanternViewModel, latest: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.fillMaxWidth().padding(start = 40.dp), contentAlignment = Alignment.CenterEnd) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(16.dp),
            ) {
                SelectionContainer {
                    Text(turn.question, Modifier.padding(horizontal = 14.dp, vertical = 10.dp))
                }
            }
        }

        turn.model?.let {
            Text(
                it,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.secondary,
            )
        }
        if (turn.thought.isNotEmpty()) {
            Thinking(turn.thought, going = turn.running && turn.answer.isEmpty())
        } else if (turn.running && turn.answer.isEmpty()) {
            Text("Waiting…", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (turn.answer.isNotEmpty()) {
            SelectionContainer { Markdown(turn.answer) }
        }
        turn.note?.let {
            Text(it, color = MaterialTheme.colorScheme.tertiary, fontStyle = FontStyle.Italic)
        }
        if (!turn.running) {
            Row {
                if (turn.answer.isNotEmpty()) {
                    CopyButton("Copy", turn.answer)
                    if (chat.speech.speak.isNotEmpty()) {
                        if (chat.reading === turn) {
                            TextButton(onClick = chat::quiet) { Text("Stop reading") }
                        } else {
                            TextButton(onClick = { chat.read(turn) }) { Text("Read aloud") }
                        }
                    }
                }
                if (latest) {
                    TextButton(onClick = chat::retry) { Text("Retry") }
                    TextButton(onClick = chat::edit) { Text("Edit") }
                }
            }
        }
    }
}

/** What the model thought, folded away unless you open it. */
@Composable
private fun Thinking(thought: String, going: Boolean) {
    var open by rememberSaveable { mutableStateOf(false) }
    Column {
        Text(
            (if (open) "▾ " else "▸ ") + if (going) "Thinking…" else "Thought",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.clickable { open = !open }.padding(vertical = 6.dp),
        )
        if (open) {
            SelectionContainer {
                Text(
                    thought,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 12.dp),
                )
            }
        }
    }
}

@Composable
private fun Composer(chat: LanternViewModel, onTalk: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedTextField(
            value = chat.draft,
            onValueChange = { chat.draft = it },
            placeholder = {
                Text(
                    when (chat.mic) {
                        Mic.IDLE -> "Message"
                        Mic.RECORDING -> "Listening… tap ■ when done"
                        Mic.WRITING -> "Writing it down…"
                    },
                )
            },
            trailingIcon = if (!chat.speech.listen) null else {
                {
                    if (chat.mic == Mic.WRITING) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    } else {
                        val recording = chat.mic == Mic.RECORDING
                        IconButton(onClick = onTalk) {
                            Icon(
                                painterResource(if (recording) R.drawable.ic_stop else R.drawable.ic_mic),
                                contentDescription = if (recording) "Stop recording" else "Speak",
                                tint = if (recording) MaterialTheme.colorScheme.error
                                else MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            },
            maxLines = 6,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier.weight(1f),
        )
        if (chat.busy) {
            Button(onClick = chat::stop) { Text("Stop") }
        } else {
            Button(
                onClick = chat::send,
                enabled = chat.draft.isNotBlank() && chat.mic == Mic.IDLE,
            ) { Text("Send") }
        }
    }
}
