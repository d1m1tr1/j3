package j3.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.collectAsState
import j3.ui.J3Palette
import j3.ui.shadeColor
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

/**
 * What the right of an agent's row says of its sign-in: `signed in`; `set up…` for an agent that was not found or
 * is not signed in; `checking…` until j3 has asked; null for an agent that was found and whose sign-in was not
 * found out: j3 does not claim what it did not check.
 */
fun signInText(check: j3.settings.AgentCheck?): String? = when (check) {
  null, j3.settings.AgentCheck.Checking, is j3.settings.AgentCheck.Fetching -> "checking…"
  is j3.settings.AgentCheck.Known -> when {
    !check.state.found || j3.agents.handshakeFailed(check.state) || check.state.signedIn == false -> SET_UP
    check.state.signedIn == true -> "signed in"
    else -> null
  }
}

/** The right of an agent's row: [text], and a tick after it for the agent that is [chosen]. */
fun agentRowRight(text: String?, chosen: Boolean): String = listOfNotNull(text, if (chosen) "✓" else null).joinToString(" ")

/** What links to the Agents page of the settings, at the right of an agent's row. */
const val SET_UP = "set up…"

/**
 * The list a section of the picker shows, and whether it is one that was kept: the session's own list ([live]) when
 * it has one, else what the agent listed the last time it ran ([known]).
 */
fun shownChoices(live: List<ModelChoice>, known: List<ModelChoice>?): Pair<List<ModelChoice>, Boolean> = when {
  live.isNotEmpty() -> live to false
  known.isNullOrEmpty() -> emptyList<ModelChoice>() to false
  else -> known to true
}

/** The line under a list of models that was kept. */
fun keptLine(agentName: String): String = "As $agentName listed them last time."

/** The models are searched in a list of more than eight. */
fun modelsSearched(count: Int): Boolean = count > 8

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
 * What the picker needs from outside its thread: what j3 knows of each agent ([checks], by agent id), a way to ask
 * again ([refresh], a handshake that sends no prompt), and the way to the Agents page of the settings ([setUp]).
 */
class AgentPickerActions(
  val checks: kotlinx.coroutines.flow.StateFlow<Map<String, j3.settings.AgentCheck>> = kotlinx.coroutines.flow.MutableStateFlow(emptyMap()),
  val refresh: () -> Unit = {},
  val setUp: () -> Unit = {},
  /** The agents the user turned off in `Show in pickers`: the picker leaves them out. */
  val hidden: () -> Set<String> = { emptySet() },
)

/** For a dev run: what the open picker of a thread draws, by its thread. */
internal object PickerSeen {
  class Said(val agents: List<String>, val models: List<String>, val kept: String?, val efforts: List<String>, val note: String?)

  val at = java.util.concurrent.ConcurrentHashMap<String, Said>()
}

/** What the Model section says while no list is known. */
const val MODELS_LATER = "Listed once the agent has started."

/** What the Agent section says in a thread that has a message. */
const val AGENT_FIXED = "The agent cannot be changed after the first message."

/**
 * One button for who answers and how: it names the agent, the model and the effort, and opens one popup with the
 * sections Agent, Model and Effort under each other. A choice applies at once and the popup stays open; Esc or a
 * click outside closes it.
 */
@Composable
fun ModelPicker(state: ChatState, model: ChatViewModel, open: Boolean, form: Boolean = false, actions: AgentPickerActions = AgentPickerActions(), onOpen: (Boolean) -> Unit) {
  val colors = JewelTheme.globalColors
  // A click on the button while the popup is open first closes it as a click outside; the same click must not open it again.
  var closedAt by remember { mutableStateOf(0L) }
  fun close() {
    closedAt = System.currentTimeMillis()
    onOpen(false)
  }
  // Asked when the picker opens, as the Agents page asks: a handshake, no prompt. What was kept is read again.
  LaunchedEffect(open) {
    if (open) {
      actions.refresh()
      model.pickerOpened()
    }
    else PickerSeen.at.remove(model.threadId)
  }
  Box {
    // The shortcut as the keymap has it now.
    val tip = remember { pickerTip(runCatching { com.intellij.openapi.keymap.KeymapUtil.getFirstKeyboardShortcutText("j3.ModelPicker") }.getOrNull()) }
    // In the form of a new thread: who answers, as a select whose list is not fixed is drawn: its value and a chevron, no outline.
    if (form) QuietButton(tip, onClick = { if (!open && System.currentTimeMillis() - closedAt > 250) onOpen(true) }) {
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
      j3.ui.CloseWhenAppLeft { close() }
      val checks by actions.checks.collectAsState()
      // A pick is of the agent whose list is drawn: one made on a list that a change of agent has not redrawn yet is dropped.
      val shownAgent = state.newThread?.agentId
      PickerSections(state, checks, hidden = remember { actions.hidden() }, onAgent = { model.setAgent(it) },
                     onModel = { if (shownAgent != null) model.selectModel(it, forAgent = shownAgent) else model.selectModel(it) },
                     onEffort = { if (shownAgent != null) model.selectEffort(it, forAgent = shownAgent) else model.selectEffort(it) },
                     onSetUp = {
                       close()
                       actions.setUp()
                     }, seenAs = model.threadId)
    }
  }
}

/**
 * The popup of the picker, as board 4 draws it: 300 wide, the sections Agent, Model and Effort under each other.
 * Every agent's row can be chosen; `set up…` at its right opens the Agents page. A list of models that was kept is
 * followed by a line that says so. The effort levels are tabs in one row; with no levels the section is not drawn.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PickerSections(
  state: ChatState, checks: Map<String, j3.settings.AgentCheck>, onAgent: (String) -> Unit, onModel: (String) -> Unit, onEffort: (String) -> Unit, onSetUp: () -> Unit,
  /** The agents the user turned off in `Show in pickers`. */
  hidden: Set<String> = emptySet(),
  /** The thread the sections are noted for, for a dev run; null for none. */
  seenAs: String? = null,
) {
  val dim = shadeColor(J3Palette.boxDim)
  val shape = RoundedCornerShape(8.dp)
  Column(Modifier.width(300.dp).background(shadeColor(J3Palette.hover), shape).border(1.dp, shadeColor(J3Palette.strongLine), shape).padding(4.dp)) {
    val row = state.newThread
    val agents = ArrayList<String>()
    var note: String? = null
    PickerLabel("Agent", first = true)
    if (row != null && !row.locked) {
      // Before the first message the agent is still a choice: the agents that can run and are shown, and the one
      // chosen whatever j3 knows of it (board `Agents`); the others are under More agents….
      val (listed, more) = j3.settings.pickerChoices(row.agents, checks, hidden, row.agentId)
      for ((id, name) in listed) {
        val chosen = id == row.agentId
        // Only an agent that cannot run is listed with this: the chosen one.
        val sign = signInText(checks[id]).takeIf { it == SET_UP }
        agents += name + "|" + agentRowRight(sign, chosen)
        PickerRow(name, chosen, quiet = sign == SET_UP, mark = pickerMark(id, name), onPick = { onAgent(id) }) {
          val ink = if (chosen) shadeColor(J3Palette.onSelection) else dim
          if (sign == SET_UP) {
            // A link of its own: the row chooses the agent, the words lead to where it is set up.
            Text(SET_UP, color = ink, fontSize = 12.sp, maxLines = 1, softWrap = false, modifier = Modifier.clickable(onClick = onSetUp))
            if (chosen) Text(" ✓", color = ink, fontSize = 12.sp, maxLines = 1, softWrap = false)
          }
          else Text(agentRowRight(null, chosen), color = ink, fontSize = 12.sp, maxLines = 1, softWrap = false)
        }
      }
      if (more) {
        // `More agents…` opens Settings › Agents; beside it, how many need a sign-in.
        val hint = j3.settings.pickerHint(row.agents.map { it.first }, checks)
        agents += j3.agents.MORE_AGENTS + "|" + hint.orEmpty()
        Box(Modifier.fillMaxWidth().padding(vertical = 3.dp).height(1.dp).background(shadeColor(J3Palette.strongLine)))
        PickerRow(j3.agents.MORE_AGENTS, false, onPick = onSetUp) {
          hint?.let { Text(it, color = dim, fontSize = 12.sp, maxLines = 1, softWrap = false) }
        }
      }
    }
    else {
      for (name in state.agentNames) {
        val chosen = name == state.agentName
        agents += name + "|" + agentRowRight(null, chosen)
        PickerRow(name, chosen, quiet = !chosen, enabled = false, onPick = {}) {
          Text(agentRowRight(null, chosen), color = shadeColor(J3Palette.onSelection), fontSize = 12.sp, maxLines = 1, softWrap = false)
        }
      }
      note = AGENT_FIXED
      Text(AGENT_FIXED, color = dim, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
    }
    PickerLabel("Model")
    val kept = if (state.modelsKept && state.models.isNotEmpty()) keptLine(state.agentName) else null
    if (state.models.isEmpty()) Text(MODELS_LATER, color = dim, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp))
    else {
      // The search is of this agent's list: another agent starts with none.
      val search = androidx.compose.runtime.key(state.agentName) { rememberTextFieldState() }
      val searched = modelsSearched(state.models.size)
      if (searched) {
        val focus = remember { FocusRequester() }
        LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
        TextField(state = search, placeholder = { Text("Search models", color = dim) }, modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp).focusRequester(focus))
      }
      val found = if (searched) filterModels(state.models, search.text.toString()) else state.models
      if (found.isEmpty()) Text("No model matches.", color = dim, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp))
      Column(Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState())) {
        for (choice in found) {
          val chosen = choice.id == state.modelId
          PickerRow(choice.label, chosen, onPick = { onModel(choice.id) }) {
            Text(if (chosen) "✓" else "", color = shadeColor(J3Palette.onSelection), fontSize = 12.sp, maxLines = 1, softWrap = false)
          }
        }
      }
      kept?.let { Text(it, color = dim, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) }
    }
    // An agent with no levels has no section.
    if (state.efforts.isNotEmpty()) {
      PickerLabel("Effort")
      // A short fixed set: the tabs of every switch of j3 (board `Filters`), all levels on show.
      j3.ui.TabsRow(
        state.efforts.map { j3.ui.TabWord(it.label) }, state.efforts.indexOfFirst { it.id == state.effortId }, { at -> state.efforts.getOrNull(at)?.let { onEffort(it.id) } },
        Modifier.padding(start = 8.dp, top = 4.dp, end = 8.dp, bottom = 6.dp), name = "effort",
      )
    }
    if (seenAs != null) {
      val models = state.models.map { it.label + if (it.id == state.modelId) " ✓" else "" }
      val efforts = state.efforts.map { it.label + if (it.id == state.effortId) " ✓" else "" }
      androidx.compose.runtime.SideEffect { PickerSeen.at[seenAs] = PickerSeen.Said(agents, models, kept, efforts, note) }
    }
  }
}

/** The label of a section: small capitals, dim. Every section after the first has a line above it. */
@Composable
private fun PickerLabel(title: String, first: Boolean = false) {
  Column(if (first) Modifier.fillMaxWidth() else Modifier.fillMaxWidth().padding(top = 4.dp)) {
    if (!first) Box(Modifier.fillMaxWidth().height(1.dp).background(shadeColor(J3Palette.line)))
    Text(title.uppercase(), color = shadeColor(J3Palette.boxDim), fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.44.sp,
         modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
  }
}

/** A row of the picker: the [label] at the left, [right] at the right, the chosen row filled. [quiet] draws the label dim. */
@Composable
private fun PickerRow(
  label: String, selected: Boolean, quiet: Boolean = false, enabled: Boolean = true, mark: j3.settings.AgentMark? = null, onPick: () -> Unit, right: @Composable () -> Unit,
) {
  val shape = RoundedCornerShape(4.dp)
  Row(
    Modifier.fillMaxWidth().clip(shape).background(if (selected) shadeColor(J3Palette.selection) else Color.Transparent)
      .clickable(enabled = enabled && !selected, onClick = onPick).padding(horizontal = 8.dp, vertical = 5.dp),
    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
  ) {
    // The agent's letter mark, as the Agents board draws it in the picker: 14 px, corners of 3.
    mark?.let {
      Box(Modifier.size(14.dp).background(Color(0xFF000000 or it.back), RoundedCornerShape(3.dp)), contentAlignment = Alignment.Center) {
        Text(it.letter, color = Color(0xFF000000 or it.fore), fontSize = 8.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
      }
    }
    Text(label, color = if (quiet && !selected) shadeColor(J3Palette.boxDim) else shadeColor(J3Palette.text), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
    right()
  }
}

/** The letter mark of an agent in the picker: the catalogue's for an agent of it, else j3's plain one. */
fun pickerMark(id: String, name: String): j3.settings.AgentMark =
  j3.agents.AGENT_CATALOG.firstOrNull { it.id == id }?.let { j3.agents.catalogMark(it) } ?: j3.settings.agentMark(id, name)
