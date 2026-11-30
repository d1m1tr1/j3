package j3.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import j3.agents.ModelChoice
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.TextField

/** `Claude Code · Opus · High`; parts that are unknown are left out; the agent's name is never left out. */
fun pickerLabel(agentName: String, model: ModelChoice?, effort: ModelChoice?): String =
  (listOf(agentName) + listOfNotNull(model?.label, effort?.label).filter { it.isNotBlank() }).joinToString(" · ")

/** The models whose name or id contains [query], case aside; all of them for a blank query. */
fun filterModels(models: List<ModelChoice>, query: String): List<ModelChoice> {
  val wanted = query.trim()
  if (wanted.isEmpty()) return models
  return models.filter { it.label.contains(wanted, ignoreCase = true) || it.id.contains(wanted, ignoreCase = true) }
}

/** The choice with this [id]; null when nothing is chosen or the agent no longer offers it. */
fun chosen(choices: List<ModelChoice>, id: String?): ModelChoice? = if (id == null) null else choices.firstOrNull { it.id == id }

private const val PICKER_GAP = 4

/**
 * Where the picker's popup goes, in window pixels: under the button when it fits there, above it otherwise (the
 * composer sits at the bottom of the window), and never outside the window's left, right or top edge.
 */
fun pickerPosition(anchorLeft: Int, anchorTop: Int, anchorBottom: Int, popupWidth: Int, popupHeight: Int, windowWidth: Int, windowHeight: Int): Pair<Int, Int> {
  val below = anchorBottom + PICKER_GAP
  val y = if (below + popupHeight <= windowHeight) below else (anchorTop - PICKER_GAP - popupHeight).coerceAtLeast(0)
  val x = anchorLeft.coerceAtMost(windowWidth - popupWidth).coerceAtLeast(0)
  return x to y
}

internal object PickerPosition : PopupPositionProvider {
  override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
    val (x, y) = pickerPosition(anchorBounds.left, anchorBounds.top, anchorBounds.bottom, popupContentSize.width, popupContentSize.height, windowSize.width, windowSize.height)
    return IntOffset(x, y)
  }
}

/**
 * One button for who answers and how: it names the agent, the model and the effort, and opens a popup with a column
 * for each. A choice applies at once and the popup stays open; Esc or a click outside closes it.
 */
@Composable
fun ModelPicker(state: ChatState, model: ChatViewModel, open: Boolean, form: Boolean = false, onOpen: (Boolean) -> Unit) {
  val colors = JewelTheme.globalColors
  // A click on the button while the popup is open first closes it as a click outside; the same click must not open it again.
  var closedAt by remember { mutableStateOf(0L) }
  fun close() {
    closedAt = System.currentTimeMillis()
    onOpen(false)
  }
  Box {
    // The shortcut as the keymap has it now.
    val tip = remember { pickerTip(runCatching { com.intellij.openapi.keymap.KeymapUtil.getFirstKeyboardShortcutText("j3.ModelPicker") }.getOrNull()) }
    // In the form of a new thread: who answers, in the outline of the accent, as the board draws it.
    if (form) QuietButton(tip, onClick = { if (!open && System.currentTimeMillis() - closedAt > 250) onOpen(true) },
                          line = j3.ui.shadeColor(j3.ui.J3Palette.accent), ground = j3.ui.shadeColor(j3.ui.J3Palette.markGround)) {
      Text(pickerLabel(state.agentName, chosen(state.models, state.modelId), chosen(state.efforts, state.effortId)),
           maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
      j3.ui.Chevron(colors.text.normal)
    }
    // Plain text with the agent's mark. In a narrow box the name is cut with `…`: the mark and the arrow stay.
    else QuietButton(tip, onClick = { if (!open && System.currentTimeMillis() - closedAt > 250) onOpen(true) }) {
      Text(j3.ui.agentMark(state.agentName), color = colors.text.info, fontSize = 10.sp, maxLines = 1, softWrap = false, fontWeight = FontWeight.Medium,
           modifier = Modifier.border(1.dp, colors.text.info.copy(alpha = 0.45f), RoundedCornerShape(4.dp)).padding(horizontal = 4.dp))
      Text(modelButtonLabel(state.agentName, chosen(state.models, state.modelId), chosen(state.efforts, state.effortId)),
           maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
      Text("▾", color = colors.text.info, maxLines = 1, softWrap = false)
    }
    if (!open) return@Box
    Popup(
      popupPositionProvider = PickerPosition,
      onDismissRequest = { close() },
      properties = PopupProperties(focusable = true),
      onPreviewKeyEvent = { event ->
        if (event.key == Key.Escape) {
          if (event.type == KeyEventType.KeyDown) close()
          true
        }
        else false
      },
    ) {
      Row(
        Modifier.background(colors.panelBackground, RoundedCornerShape(8.dp)).border(1.dp, colors.borders.normal, RoundedCornerShape(8.dp)).padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
      ) {
        PickerColumn("Agent", 170) {
          val row = state.newThread
          if (row != null && !row.locked) {
            // Before the first message the agent is still a choice.
            for ((id, name) in row.agents) PickerRow(name, selected = id == row.agentId) { model.setAgent(id) }
          }
          else {
            for (name in state.agentNames) PickerRow(name, selected = name == state.agentName, enabled = name == state.agentName) {}
            Text("The agent cannot be changed after the first message.", color = colors.text.info, fontSize = 12.sp)
          }
        }
        PickerColumn("Model", 250) {
          if (state.models.isEmpty()) Text("Listed once the agent has started.", color = colors.text.info)
          else {
            val search = rememberTextFieldState()
            val focus = remember { FocusRequester() }
            LaunchedEffect(Unit) { focus.requestFocus() }
            TextField(state = search, placeholder = { Text("Search models", color = colors.text.info) }, modifier = Modifier.fillMaxWidth().focusRequester(focus))
            val found = filterModels(state.models, search.text.toString())
            if (found.isEmpty()) Text("No model matches.", color = colors.text.info)
            Column(Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState())) {
              for (choice in found) PickerRow(choice.label, selected = choice.id == state.modelId) { model.selectModel(choice.id) }
            }
          }
        }
        PickerColumn("Effort", 130) {
          if (state.efforts.isEmpty()) Text(if (state.models.isEmpty()) "Listed once the agent has started." else "This agent offers no levels.", color = colors.text.info)
          for (choice in state.efforts) PickerRow(choice.label, selected = choice.id == state.effortId) { model.selectEffort(choice.id) }
        }
      }
    }
  }
}

@Composable
private fun PickerColumn(title: String, width: Int, content: @Composable () -> Unit) {
  Column(Modifier.width(width.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Text(title.uppercase(), color = JewelTheme.globalColors.text.info, fontSize = 11.sp, fontWeight = FontWeight.Medium)
    content()
  }
}

@Composable
private fun PickerRow(label: String, selected: Boolean, enabled: Boolean = true, onPick: () -> Unit) {
  val colors = JewelTheme.globalColors
  val mark = if (selected) Modifier.background(colors.outlines.focused.copy(alpha = 0.22f), RoundedCornerShape(6.dp)) else Modifier
  Row(Modifier.fillMaxWidth().then(mark).clickable(enabled = enabled && !selected, onClick = onPick).padding(horizontal = 8.dp, vertical = 5.dp)) {
    Text(if (selected) "✓ " else "   ", color = colors.text.info)
    Text(label, color = if (enabled) colors.text.normal else colors.text.disabled, maxLines = 1, overflow = TextOverflow.Ellipsis)
  }
}
