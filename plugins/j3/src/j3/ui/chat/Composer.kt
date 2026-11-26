package j3.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.text.TextRange
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import j3.permissions.description
import j3.permissions.label
import j3.review.ReviewComment
import j3.sessions.QueuedMessage
import j3.permissions.warning
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.DefaultButton
import org.jetbrains.jewel.ui.component.ListComboBox
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.TextArea

/** A review comment as a chip: `ShareLink.kt:41–44 · “use Instant, not Date”`. */
fun commentChip(comment: ReviewComment): String {
  val lines = if (comment.startLine == comment.endLine) "${comment.startLine}" else "${comment.startLine}–${comment.endLine}"
  val note = comment.text.lineSequence().first().let { if (it.length > 32) it.take(32) + "…" else it }
  return "${comment.path.substringAfterLast('/')}:$lines · “$note”"
}

/** A waiting follow-up as one line. */
fun queuedLabel(message: QueuedMessage): String {
  val first = message.text.lineSequence().first()
  return "Queued: “" + (if (first.length > 80) first.take(80) + "…" else first) + "”"
}

/**
 * Where the user types: one box holding what is waiting to go out (queued follow-ups, review comments), the text, and
 * under it who answers and how much they may do. Enter sends, Shift+Enter starts a new line. While a turn runs the
 * same action queues the message, and Stop sits beside it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Composer(state: ChatState, model: ChatViewModel) {
  val colors = JewelTheme.globalColors
  val input = rememberTextFieldState()
  var recall by remember { mutableStateOf(Recall()) }
  fun show(text: String) = input.edit {
    replace(0, length, text)
    selection = TextRange(length)
  }
  fun send() {
    val text = input.text.toString()
    if (text.isBlank() && state.comments.isEmpty()) return
    model.send(text)
    input.clearText()
    recall = Recall()
  }
  // The draft: read once when the box appears, then written as the text changes and when the box goes away.
  // An empty new box writes nothing before the read is over, or it would erase the draft it is about to show.
  LaunchedEffect(model.threadId) {
    val draft = withContext(Dispatchers.IO) { model.draft() }
    val typed = input.text.toString()
    // Typed while the draft was being read: that is the draft now.
    if (typed.isNotEmpty()) model.saveDraft(typed) else if (draft.isNotEmpty()) show(draft)
    snapshotFlow { input.text.toString() }.drop(1).collect { model.saveDraft(it) }
  }
  DisposableEffect(model.threadId) {
    onDispose { model.closeDraft(input.text.toString()) }
  }
  LaunchedEffect(model.threadId) {
    ComposerRequests.requests.collect { request ->
      if (request.threadId == model.threadId) request.text?.let { show(it) }
    }
  }
  // The menu a `/` or `@` at the caret opens. Worked out from the text as it is, so it cannot disagree with it.
  val text = input.text.toString()
  val trigger = if (input.selection.collapsed) composerTrigger(text, input.selection.end) else null
  val commands = if (trigger?.kind == TriggerKind.COMMAND) matchCommands(state.commands, trigger.query) else emptyList()
  val fileTrigger = trigger?.kind == TriggerKind.FILE
  // Looked up again when the query changes and when the folder has been listed, not on every redraw.
  val files = remember(if (fileTrigger) trigger?.query else null, state.filesRevision) { if (fileTrigger) model.files(trigger?.query ?: "") else emptyList() }
  val rows = if (fileTrigger) files.map(::fileRow) else commands.map(::commandRow)
  val status = if (fileTrigger && rows.isEmpty() && state.filesListing) "Listing files…" else null
  /** The trigger as it was when Esc closed its menu; the menu stays closed until the trigger changes. */
  var dismissed by remember { mutableStateOf<Trigger?>(null) }
  var selectedRow by remember { mutableStateOf(0) }
  LaunchedEffect(trigger) {
    selectedRow = 0
    dismissed = keptDismissal(trigger, dismissed)
  }
  // Each time a file menu comes up, also after Esc and more typing: the folder may have changed since.
  val fileMenu = fileTrigger && trigger != dismissed
  LaunchedEffect(fileMenu) { if (fileMenu) model.fileMenuOpened() }
  val heldKey = remember { HeldKey<Key>() }
  val menu = menuOpen(trigger, rows.size + (if (status != null) 1 else 0), dismissed)
  val selected = selectedRow.coerceIn(0, (rows.size - 1).coerceAtLeast(0))
  fun pick(index: Int) {
    val at = trigger ?: return
    val insert = (if (fileTrigger) files.getOrNull(index)?.let(::mention) else commands.getOrNull(index)?.let(::commandText)) ?: return
    val (picked, caret) = applyPick(text, at, insert)
    input.edit {
      replace(0, length, picked)
      selection = TextRange(caret)
    }
  }
  /** The keys a menu takes while it is open, before anything else sees them: none of them may send the message. */
  fun menuKey(event: KeyEvent): Boolean {
    if (!menu) return false
    val down = event.type == KeyEventType.KeyDown
    when (event.key) {
      Key.DirectionUp -> if (down) selectedRow = menuMove(selected, rows.size, up = true)
      Key.DirectionDown -> if (down) selectedRow = menuMove(selected, rows.size, up = false)
      Key.Tab -> if (down) { heldKey.take(event.key); pick(selected) }
      Key.Enter -> if (event.isShiftPressed) return false else if (down) { heldKey.take(event.key); pick(selected) }
      Key.Escape -> if (down) dismissed = trigger
      else -> return false
    }
    return true
  }
  /** ↑ and ↓ through the thread's earlier messages; false when the key is not for recall. */
  fun recallKey(up: Boolean): Boolean {
    val (place, text) = recallStep(recall, input.text.toString(), model.recall(), up) ?: return false
    recall = place
    show(text)
    return true
  }
  Column(
    Modifier.fillMaxWidth().border(1.dp, colors.borders.normal, RoundedCornerShape(10.dp)).padding(10.dp),
    verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    for (message in state.queued) {
      Row(
        Modifier.fillMaxWidth().background(colors.borders.normal.copy(alpha = 0.35f), RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(queuedLabel(message), maxLines = 1, modifier = Modifier.weight(1f))
        Text("Send now", color = colors.outlines.focused, modifier = Modifier.clickable { model.sendNow(message.id) })
        Text("Remove", color = colors.text.info, modifier = Modifier.clickable { model.removeQueued(message.id) })
      }
    }
    if (state.queued.isNotEmpty()) Text("Queued messages are not saved if j3 is closed.", color = colors.text.info)
    if (state.comments.isNotEmpty()) {
      // Review comments made in diffs and editors; they go out with the next message.
      FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (comment in state.comments) {
          Row(
            Modifier.background(colors.borders.normal.copy(alpha = 0.35f), RoundedCornerShape(10.dp)).padding(horizontal = 8.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(commentChip(comment))
            Text("  ✕", color = colors.text.info, modifier = Modifier.clickable { model.removeComment(comment.id) })
          }
        }
      }
      val count = state.comments.size
      Text("$count ${if (count == 1) "comment goes" else "comments go"} with your next message", color = colors.text.info)
    }
    if (menu) ComposerMenu(rows, selected, { pick(it) }, noteAtEnd = !fileTrigger, status = status)
    TextArea(
      state = input,
      placeholder = { Text("Ask for a change", color = colors.text.info) },
      undecorated = true,
      modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp, max = 220.dp).onPreviewKeyEvent { event ->
        // A key held down after it picked from a menu repeats; the repeats are not for the box.
        if (heldKey.swallows(event.key, released = event.type == KeyEventType.KeyUp)) return@onPreviewKeyEvent true
        if (menuKey(event)) return@onPreviewKeyEvent true
        val plain = !event.isShiftPressed && !event.isAltPressed && !event.isCtrlPressed && !event.isMetaPressed
        when {
          event.key == Key.Enter && !event.isShiftPressed -> {
            if (event.type == KeyEventType.KeyDown) send()
            true
          }
          plain && event.type == KeyEventType.KeyDown && event.key == Key.DirectionUp -> recallKey(up = true)
          plain && event.type == KeyEventType.KeyDown && event.key == Key.DirectionDown -> recallKey(up = false)
          else -> false
        }
      },
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
      Text(state.agentName, color = colors.text.info)
      if (state.models.isNotEmpty()) {
        ListComboBox(
          items = state.models.map { it.label },
          selectedIndex = state.models.indexOfFirst { it.id == state.modelId }.coerceAtLeast(0),
          onSelectedItemChange = { index -> model.selectModel(state.models[index].id) },
          modifier = Modifier.widthIn(min = 160.dp, max = 260.dp),
        )
      }
      if (state.efforts.isNotEmpty()) {
        ListComboBox(
          items = state.efforts.map { it.label },
          selectedIndex = state.efforts.indexOfFirst { it.id == state.effortId }.coerceAtLeast(0),
          onSelectedItemChange = { index -> model.selectEffort(state.efforts[index].id) },
          modifier = Modifier.widthIn(min = 90.dp, max = 150.dp),
        )
      }
      ListComboBox(
        items = state.permissionModes.map { it.label },
        selectedIndex = state.permissionModes.indexOf(state.permissionMode).coerceAtLeast(0),
        onSelectedItemChange = { index -> model.selectPermissionMode(state.permissionModes[index]) },
        modifier = Modifier.widthIn(min = 150.dp, max = 200.dp),
      )
      Row(Modifier.weight(1f), horizontalArrangement = Arrangement.End) {
        if (state.running) {
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { model.stop() }) { Text("Stop") }
            DefaultButton(onClick = { send() }) { Text("Queue") }
          }
        }
        else DefaultButton(onClick = { send() }, enabled = state.canSend) { Text("Send") }
      }
    }
    // What the picked mode lets through, in the colour of a warning for the modes in which the agent may act unasked.
    Text(
      // The modes in which the agent may act unasked keep their full warning; a shorter line would say less.
      "${state.permissionMode.label}: ${state.permissionMode.warning ?: state.permissionMode.description}",
      color = if (state.permissionMode.warning != null) colors.text.warning else colors.text.info,
    )
  }
}

/** Asks the composer of a thread to do something, from outside its composable. [text] replaces what is in the box. */
class ComposerRequest(val threadId: String, val text: String? = null)

object ComposerRequests {
  private val _requests = MutableSharedFlow<ComposerRequest>(extraBufferCapacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)
  val requests: SharedFlow<ComposerRequest> = _requests

  /** Puts [text] in the box as if it had been typed, the caret after it. */
  fun type(threadId: String, text: String) {
    _requests.tryEmit(ComposerRequest(threadId, text))
  }
}
