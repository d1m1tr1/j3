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
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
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
  // Nothing is written before the read is over, or an empty new box would erase the draft it is about to show.
  val draftRead = remember { AtomicBoolean(false) }
  LaunchedEffect(model.threadId) {
    val draft = withContext(Dispatchers.IO) { model.draft() }
    if (draft.isNotEmpty() && input.text.isEmpty()) show(draft)
    draftRead.set(true)
    snapshotFlow { input.text.toString() }.drop(1).collect { model.saveDraft(it) }
  }
  DisposableEffect(model.threadId) {
    onDispose { if (draftRead.get()) model.flushDraft(input.text.toString()) }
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
    TextArea(
      state = input,
      placeholder = { Text("Ask for a change", color = colors.text.info) },
      undecorated = true,
      modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp, max = 220.dp).onPreviewKeyEvent { event ->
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
