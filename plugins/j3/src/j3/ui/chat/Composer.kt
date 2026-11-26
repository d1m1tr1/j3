package j3.ui.chat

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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import j3.permissions.label
import j3.permissions.warning
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.DefaultButton
import org.jetbrains.jewel.ui.component.ListComboBox
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.TextArea

/** Where the user types. Enter sends, Shift+Enter starts a new line. While a turn runs, Send becomes Stop. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Composer(state: ChatState, model: ChatViewModel) {
  val input = rememberTextFieldState()
  fun send() {
    val text = input.text.toString()
    // While a turn runs the same action queues the message instead of sending it.
    if (text.isBlank() && state.comments.isEmpty()) return
    model.send(text)
    input.clearText()
  }
  Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    if (state.queued.isNotEmpty()) {
      Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Queued for when this turn ends (not saved if j3 is closed)", color = JewelTheme.globalColors.text.info)
        for (message in state.queued) {
          Row(
            Modifier.fillMaxWidth().border(1.dp, JewelTheme.globalColors.borders.normal, RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            val firstLine = message.text.lineSequence().first()
            Text(if (firstLine.length > 90) firstLine.take(90) + "…" else firstLine, modifier = Modifier.weight(1f))
            Text("Send now", color = JewelTheme.globalColors.outlines.focused, modifier = Modifier.clickable { model.sendNow(message.id) })
            Text("   Remove", color = JewelTheme.globalColors.text.info, modifier = Modifier.clickable { model.removeQueued(message.id) })
          }
        }
      }
    }
    if (state.comments.isNotEmpty()) {
      // Review comments made in diffs and editors; they go out with the next message.
      FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (comment in state.comments) {
          val lines = if (comment.startLine == comment.endLine) "${comment.startLine}" else "${comment.startLine}–${comment.endLine}"
          val note = comment.text.lineSequence().first().let { if (it.length > 32) it.take(32) + "…" else it }
          Row(
            Modifier.border(1.dp, JewelTheme.globalColors.borders.normal, RoundedCornerShape(10.dp)).padding(horizontal = 8.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text("${comment.path.substringAfterLast('/')}:$lines · $note")
            Text("  ✕", color = JewelTheme.globalColors.text.info, modifier = Modifier.clickable { model.removeComment(comment.id) })
          }
        }
      }
    }
    TextArea(
      state = input,
      modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp, max = 220.dp).onPreviewKeyEvent { event ->
        if (event.key == Key.Enter && !event.isShiftPressed) {
          if (event.type == KeyEventType.KeyDown) send()
          true
        }
        else false
      },
    )
    state.permissionMode.warning?.let { Text(it, color = JewelTheme.globalColors.text.warning) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
      Text(state.agentName, color = JewelTheme.globalColors.text.info)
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
  }
}
