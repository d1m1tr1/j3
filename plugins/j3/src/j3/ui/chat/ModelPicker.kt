package j3.ui.chat

import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import j3.agents.ModelChoice
import j3.ui.kit.ComposerLimits
import j3.ui.kit.Kit
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSpace.dp as S
import j3.ui.kit.liveSpin
import org.jetbrains.jewel.ui.component.Text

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
fun signInText(ready: j3.agents.Readiness?): String? = when (ready?.state) {
  null, j3.agents.ReadyState.NOT_CHECKED -> "checking…"
  j3.agents.ReadyState.CHECKED -> {
    val said = ready.check
    when {
      said == null -> null
      !said.found || j3.agents.handshakeFailed(said) || said.signedIn == false -> SET_UP
      said.signedIn == true -> "signed in"
      else -> null
    }
  }
  // Not installed, or too old: there is something to do before it can run.
  else -> SET_UP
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

/**
 * [models] with a row for the thread's own model [modelId] when the list lacks it. The row has the id as its name.
 * A list that is not known stays empty, and a pick that is [gone] has a row of its own.
 */
fun withOwnModel(models: List<ModelChoice>, modelId: String?, gone: Boolean): List<ModelChoice> =
  if (modelId == null || gone || models.isEmpty() || models.any { it.id == modelId }) models else models + ModelChoice(modelId, modelId)

/** The line under a list of models that was kept. */
fun keptLine(agentName: String): String = "As $agentName listed them last time."

private val pickerWords by lazy { java.util.ResourceBundle.getBundle("messages.J3ModelPicker") }
internal fun pickerWord(key: String, vararg values: String) = java.text.MessageFormat.format(pickerWords.getString(key), *values)

/** How long a model ID can be: as long as one that [j3.agents.KnownModels] keeps. */
private const val MODEL_ID_MAX = 200

/**
 * [text] as a model ID, or null when it cannot be one. An ID is 2 to 200 characters of plain ASCII with no space, and it
 * starts with a letter or a digit (`claude-opus-5-6[1m]`, `openai/gpt-6.2`). Whether the model exists, only the agent knows.
 */
fun possibleModelId(text: String): String? =
  text.trim().takeIf { id -> id.length in 2..MODEL_ID_MAX && id.all { it in '!'..'~' } && id[0].isLetterOrDigit() }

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
 * What the picker needs from outside its thread: what j3 knows of each agent ([ready], by agent id), a way to ask
 * again ([refresh], a handshake that sends no prompt), and the way to the Agents page of the settings ([setUp]).
 */
class AgentPickerActions(
  val ready: kotlinx.coroutines.flow.StateFlow<Map<String, j3.agents.Readiness>> = kotlinx.coroutines.flow.MutableStateFlow(emptyMap()),
  val refresh: () -> Unit = {},
  val setUp: () -> Unit = {},
  /** The agents the user turned off in `Show in pickers`: the picker leaves them out. */
  val hidden: () -> Set<String> = { emptySet() },
)

/** For a dev run: what the open picker of a thread draws, by its thread. */
internal object PickerSeen {
  class Said(val agents: List<String>, val models: List<String>, val kept: String?, val efforts: List<String>)

  val at = java.util.concurrent.ConcurrentHashMap<String, Said>()
}

/** What the Model section says while no list is known. */
const val MODELS_LATER = "Listed once the agent has started."

/**
 * One button for who answers and how: it names the agent, the model and the effort, and opens one popup with the
 * sections Agent, Model and Effort under each other. A choice applies at once and the popup stays open; Esc or a
 * click outside closes it.
 */
@Composable
fun ModelPicker(state: ChatState, model: ChatViewModel, open: Boolean, form: Boolean = false, actions: AgentPickerActions = AgentPickerActions(), focus: FocusRequester? = null, onOpen: (Boolean) -> Unit) {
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
    ComposerModelButton(state, tip, if (focus == null) Modifier else Modifier.focusRequester(focus)) { if (!open && System.currentTimeMillis() - closedAt > 250) onOpen(true) }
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
      val ready by actions.ready.collectAsState()
      // A pick is of the agent whose list is drawn: one made on a list that a change of agent has not redrawn yet is dropped.
      val shownAgent = state.newThread?.agentId
      PickerSections(state, ready, hidden = remember { actions.hidden() }, onAgent = { if (model.pickAgent(it, PickKey.now())) close() },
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
 * followed by a line that says so. The effort section only appears when the agent offers a choice.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PickerSections(
  state: ChatState, ready: Map<String, j3.agents.Readiness>, onAgent: (String) -> Unit, onModel: (String) -> Unit, onEffort: (String) -> Unit, onSetUp: () -> Unit,
  /** The agents the user turned off in `Show in pickers`. */
  hidden: Set<String> = emptySet(),
  /** The thread the sections are noted for, for a dev run; null for none. */
  seenAs: String? = null,
  /** What the search field holds at first, for a picture. */
  typed: String = "",
) {
  val dim = Kit.colors.inkMuted
  val shape = RoundedCornerShape(KitRadius.dp.popup)
  val focusManager = LocalFocusManager.current
  val byKeys = remember { mutableStateOf(false) }
  androidx.compose.runtime.CompositionLocalProvider(LocalByKeys provides byKeys) { Column(
    Modifier.width(ComposerLimits.models).clip(shape).background(Kit.colors.surfaceIsland, shape)
      .border(KitSpace.stroke, Kit.colors.border, shape)
      // The arrow keys go from row to row, also out of the search field, which has one line.
      .onPreviewKeyEvent { event ->
        val step = when (event.key) {
          Key.DirectionDown -> FocusDirection.Next
          Key.DirectionUp -> FocusDirection.Previous
          else -> null
        }
        if (event.type == KeyEventType.KeyDown && (step != null || event.key == Key.Tab)) byKeys.value = true
        if (step != null && event.type == KeyEventType.KeyDown) focusManager.moveFocus(step)
        step != null
      }
      .pointerInput(Unit) { awaitPointerEventScope { while (true) if (awaitPointerEvent(PointerEventPass.Initial).type == PointerEventType.Press) byKeys.value = false } }
      .verticalScroll(rememberScrollState()).padding(S.s1),
  ) {
    val row = state.newThread
    val agents = ArrayList<String>()
    PickerLabel("Agent", first = true)
    if (row != null) {
      // The agents that can run and are shown, and the one chosen whatever j3 knows of it (boards `Agents` and
      // `SwitchAgent`); the others are under More agents….
      // An agent that only stands in is not listed for it: nobody chose it.
      val (listed, more) = j3.settings.pickerChoices(row.agents, ready, hidden, row.agentId.takeIf { !state.noAgent })
      // The agent of the thread is listed also when it is gone from Settings.
      val own = if (state.noAgent) emptyList() else listOf(row.agentId to state.agentName).filter { (id, _) -> listed.none { it.first == id } }
      val none = own.isEmpty() && listed.isEmpty()
      if (none) {
        agents += pickerWord("nobodyReady") + "|"
        Text(pickerWord("nobodyReady"), color = dim, style = Kit.type.body, modifier = Modifier.padding(start = S.s8, top = S.s1, bottom = S.s1))
      }
      for ((id, name) in own + listed) {
        val chosen = id == row.agentId && !state.noAgent
        // Only an agent that cannot run is listed with this: the chosen one.
        val sign = signInText(ready[id]).takeIf { it == SET_UP }
        val why = state.refusedAgents[id].takeIf { !chosen }
        agents += name + "|" + (why ?: agentRowRight(sign, chosen))
        PickerRow(name, chosen, quiet = sign == SET_UP, agentId = id, why = why, onPick = { onAgent(id) }) {
          val ink = if (chosen) Kit.colors.ink else dim
          if (sign == SET_UP) {
            // A link of its own: the row chooses the agent, the words lead to where it is set up.
            Text(SET_UP, color = ink, style = Kit.type.secondary, maxLines = 1, softWrap = false, modifier = Modifier.clickable(onClick = onSetUp))
          }
        }
      }
      if (more) {
        // `More agents…` opens Settings › Agents; beside it, how many need a sign-in.
        val hint = j3.settings.pickerHint(row.agents.map { it.first }, ready, none)
        agents += j3.agents.MORE_AGENTS + "|" + hint.orEmpty()
        Box(Modifier.fillMaxWidth().padding(vertical = S.s1).height(KitSpace.stroke).background(Kit.colors.borderStrong))
        PickerRow(j3.agents.MORE_AGENTS, false, onPick = onSetUp) {
          hint?.let { Text(it, color = dim, style = Kit.type.secondary, maxLines = 1, softWrap = false) }
        }
      }
    }
    // Without an agent there is no model to pick.
    if (state.noAgent) return@Column
    PickerLabel("Model")
    val kept = if (state.models.isEmpty()) null else if (state.modelsOlder) pickerWord("older") else if (state.modelsKept) keptLine(state.agentName) else null
    val gone = state.gonePick
    if (state.models.isEmpty()) {
      // Never an empty, silent section (part 46): while it is looked for, when the agent lists none, and why it comes later.
      val note = state.modelsNote ?: ModelsNote.LATER
      val words = modelsNoteText(note, state.agentName, state.modelsLeaveHistory)
      val pointer = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
      val over by pointer.collectIsHoveredAsState()
      Row(Modifier.hoverable(pointer).padding(horizontal = S.s2, vertical = S.s1), verticalAlignment = Alignment.CenterVertically) {
        if (note == ModelsNote.LOOKING) {
          LookingRing(frozen = over, of = state.agentName)
          Box(Modifier.width(S.s2))
        }
        Text(words, color = dim, style = Kit.type.secondary)
      }
      // The agent's own default runs: the row says so, chosen, and it cannot be picked away.
      if (note == ModelsNote.NONE) PickerRow(agentDefault(state.agentName), true, enabled = false, onPick = {}) {}
    }
    else {
      // The search is of this agent's list: another agent starts with none.
      var search by remember(state.agentName) { mutableStateOf(typed) }
      val found = filterModels(state.models, search)
      val typedId = if (found.isEmpty()) possibleModelId(search) else null
      fun use(id: String) {
        // The whole list comes back, with a row for the ID once it is the thread's model.
        search = ""
        onModel(id)
      }
      val focus = remember { FocusRequester() }
      LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
      j3.ui.kit.KitField(
        search, { search = it },
        Modifier.fillMaxWidth().padding(horizontal = S.s1, vertical = S.s0_5).focusRequester(focus).onPreviewKeyEvent { event ->
          if (typedId == null || event.type != KeyEventType.KeyDown || (event.key != Key.Enter && event.key != Key.NumPadEnter)) false
          else {
            use(typedId)
            true
          }
        },
        placeholder = pickerWord("search"), icon = listOf("M11 7A4 4 0 1 1 3 7A4 4 0 1 1 11 7M10 10L14 14"),
      )
      if (typedId != null) ModelIdRow(typedId) { use(typedId) }
      else if (found.isEmpty()) Text("No model matches.", color = dim, style = Kit.type.secondary, modifier = Modifier.padding(horizontal = S.s2, vertical = S.s1))
      Column(Modifier.heightIn(max = ComposerLimits.choices).verticalScroll(rememberScrollState())) {
        // The pick that the newest list lacks stays at the top, dim and marked, and chosen.
        if (gone != null) PickerRow(gone.label, true, quiet = true, dimChosen = true, enabled = false, after = NO_LONGER_OFFERED, onPick = {}) {}
        for (choice in found) {
          val chosen = choice.id == state.modelId
          PickerRow(choice.label, chosen, onPick = { onModel(choice.id) }) {}
        }
      }
      kept?.let { Text(it, color = dim, style = Kit.type.secondary, modifier = Modifier.padding(horizontal = S.s2, vertical = S.s1)) }
    }
    // An agent with no levels has no section.
    if (state.efforts.isNotEmpty()) {
      PickerLabel("Effort")
      for (choice in state.efforts) {
        PickerRow(choice.label, choice.id == state.effortId, onPick = { onEffort(choice.id) }) {}
      }
    }
    if (seenAs != null) {
      val models = state.models.map { it.label + if (it.id == state.modelId) " ✓" else "" }
      val efforts = state.efforts.map { it.label + if (it.id == state.effortId) " ✓" else "" }
      val modelNote = if (state.models.isEmpty()) modelsNoteText(state.modelsNote ?: ModelsNote.LATER, state.agentName, state.modelsLeaveHistory) else null
      val shownModels = listOfNotNull(gone?.let { "${it.label} · $NO_LONGER_OFFERED ✓" }) + models
      androidx.compose.runtime.SideEffect { PickerSeen.at[seenAs] = PickerSeen.Said(agents, shownModels, kept ?: modelNote, efforts) }
    }
  } }
}

/** Whether the user goes through the picker with the keys: only then a row shows that it has the focus. */
private val LocalByKeys = androidx.compose.runtime.compositionLocalOf<androidx.compose.runtime.State<Boolean>> { mutableStateOf(false) }

@Composable
internal fun ComposerModelButton(state: ChatState, tip: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
  val id = state.newThread?.agentId ?: composerAgentId(state.agentName)
  QuietButton(tip, onClick = onClick, modifier = modifier) {
    if (!state.noAgent) j3.ui.kit.AgentBadge(id, state.agentName, size = j3.ui.kit.BadgeSize.Inline)
    Text(
      if (state.noAgent) pickerWord("noAgent") else state.lastModel ?: modelButtonLabel(state.agentName, chosen(state.models, state.modelId), chosen(state.efforts, state.effortId)),
      style = Kit.type.body, color = Kit.colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
    )
    j3.ui.Chevron(Kit.colors.inkMuted)
  }
}

private fun composerAgentId(name: String) =
  j3.agents.AGENT_CATALOG.firstOrNull { it.name.equals(name, ignoreCase = true) || it.id.equals(name, ignoreCase = true) }?.id
    ?: if (name == "Claude Code") "claude" else name.lowercase()

/** The words after a pick that the newest list lacks. */
const val NO_LONGER_OFFERED = "no longer offered"

/** The ring beside `Looking for the models of …`: a quiet line with an arc of the accent that turns on the shared ticker, for the models [of] one agent. It is still while [frozen]. */
@Composable
internal fun LookingRing(frozen: Boolean, of: String) {
  val line = Kit.colors.borderStrong
  val accent = Kit.colors.accent
  androidx.compose.foundation.Canvas(Modifier.liveSpin(live = true, frozen = frozen, identity = of).size(S.s2)) {
    val stroke = androidx.compose.ui.graphics.drawscope.Stroke(width = ComposerLimits.progressStroke.toPx())
    drawCircle(line, style = stroke)
    drawArc(accent, -90f, 90f, useCenter = false, style = stroke)
  }
}

/**
 * The line over the box for a pick that the newest list lacks (board `ModelAtStart`, state 3): an amber dot and
 * what runs instead, on the ground of the panel with a quiet line round it.
 */
@Composable
internal fun GoneLine(text: String) {
  val shape = RoundedCornerShape(KitRadius.dp.card)
  Row(
    Modifier.fillMaxWidth().background(Kit.colors.surfaceIsland, shape).border(KitSpace.stroke, Kit.colors.border, shape).padding(horizontal = S.s2, vertical = S.s1_5),
    horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically,
  ) {
    Text("●", color = Kit.colors.warning, style = Kit.type.secondary)
    Text(text, color = Kit.colors.ink, style = Kit.type.secondary, modifier = Modifier.weight(1f))
  }
}

/** The label of a section uses the secondary style. Every section after the first has a line above it. */
@Composable
private fun PickerLabel(title: String, first: Boolean = false) {
  Column(if (first) Modifier.fillMaxWidth() else Modifier.fillMaxWidth().padding(top = S.s1)) {
    if (!first) Box(Modifier.fillMaxWidth().height(KitSpace.stroke).background(Kit.colors.border))
    Text(title, color = Kit.colors.inkMuted, style = Kit.type.secondary,
         modifier = Modifier.padding(horizontal = S.s2, vertical = S.s1))
  }
}

/**
 * The row for the typed model [id] that nothing in the list matches (board `SwitchAgent`, S1). It is filled: Enter in
 * the search field uses it too.
 */
@Composable
private fun ModelIdRow(id: String, onUse: () -> Unit) {
  val shape = RoundedCornerShape(KitRadius.dp.control)
  val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
  val focused by source.collectIsFocusedAsState()
  val use = pickerWord("use", id)
  val unlisted = pickerWord("unlisted")
  Row(
    Modifier.fillMaxWidth().clip(shape).background(Kit.colors.surfaceControl)
      .then(if (focused) Modifier.border(S.s0_5, Kit.colors.focusRing, shape) else Modifier)
      .semantics {
        contentDescription = "$use. $unlisted"
        liveRegion = LiveRegionMode.Polite
      }
      .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onUse).padding(horizontal = S.s2, vertical = S.s1),
    horizontalArrangement = Arrangement.spacedBy(S.s2),
  ) {
    Box(Modifier.size(S.s4))
    Column(Modifier.weight(1f)) {
      Text(use, color = Kit.colors.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
      Text(unlisted, color = Kit.colors.inkMuted, style = Kit.type.secondary)
    }
  }
}

/**
 * A row of the picker: the [label] at the left, [right] at the right, the chosen row filled. [quiet] draws the label dim.
 * Each row takes the keyboard. One that is chosen, not [enabled], or that cannot be picked for the reason [why] does nothing.
 */
@Composable
private fun PickerRow(
  label: String, selected: Boolean, quiet: Boolean = false, enabled: Boolean = true, agentId: String? = null,
  /** Draws the label dim also on the chosen row. */
  dimChosen: Boolean = false,
  /** Words after the label, in amber: ` · no longer offered`. */
  after: String? = null,
  /** Why the row cannot be picked, under the label. */
  why: String? = null,
  onPick: () -> Unit, right: @Composable () -> Unit,
) {
  val shape = RoundedCornerShape(KitRadius.dp.control)
  val chosen = selected
  val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
  val hovered by source.collectIsHoveredAsState()
  val focused by source.collectIsFocusedAsState()
  val picks = enabled && !selected && why == null
  val ground = when {
    selected -> Kit.colors.selection
    hovered && enabled && why == null -> Kit.colors.surfaceControl
    else -> Color.Transparent
  }
  val press by androidx.compose.runtime.rememberUpdatedState(onPick)
  Row(
    Modifier.fillMaxWidth().clip(shape).background(ground).then(if (picks) Modifier else Modifier.hoverable(source))
      .then(if ((focused && LocalByKeys.current.value) || (why != null && j3.ui.LocalShown.current?.focused == true)) Modifier.border(S.s0_5, Kit.colors.focusRing, shape) else Modifier)
      .semantics(mergeDescendants = true) {
        this.selected = chosen
        if (agentId != null || why != null) contentDescription = listOfNotNull(if (chosen) "$label, chosen" else label, why).joinToString(". ")
        if (why != null) disabled()
      }
      .then(if (picks) Modifier.clickable(source, androidx.compose.foundation.LocalIndication.current) { press() } else Modifier.focusable(interactionSource = source))
      .heightIn(min = S.s6).padding(horizontal = S.s2, vertical = if (why == null) S.s1 else ROW_PAD.dp),
    horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = if (why == null) Alignment.CenterVertically else Alignment.Top,
  ) {
    Box(Modifier.size(S.s4), contentAlignment = Alignment.Center) {
      if (selected) j3.ui.Tick(Kit.colors.ink)
    }
    agentId?.let { j3.ui.kit.AgentBadge(it, label, if (why == null) Modifier else Modifier.padding(top = KitSpace.stroke).alpha(REFUSED_BADGE), size = j3.ui.kit.BadgeSize.Inline) }
    val ink = if (why != null || quiet && (!selected || dimChosen)) Kit.colors.inkMuted else Kit.colors.ink
    if (why != null) Column(Modifier.weight(1f)) {
      Text(label, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
      Text(why, color = Kit.colors.inkMuted, style = Kit.type.secondary)
    }
    else if (after == null) Text(label, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
    else Text(androidx.compose.ui.text.buildAnnotatedString {
      append(label)
      pushStyle(androidx.compose.ui.text.SpanStyle(color = Kit.colors.warning, fontSize = Kit.type.secondary.fontSize))
      append(" · $after")
      pop()
    }, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
    right()
  }
}

/** How much of its colour the badge of a refused agent keeps, and the room over and under its two lines. */
private const val REFUSED_BADGE = 0.55f
private const val ROW_PAD = 3

/** The letter mark of an agent in the picker: the catalogue's for an agent of it, else j3's plain one. */
fun pickerMark(id: String, name: String): j3.settings.AgentMark =
  j3.agents.AGENT_CATALOG.firstOrNull { it.id == id }?.let { j3.agents.catalogMark(it) } ?: j3.settings.agentMark(id, name)

/**
 * What the Model section says while it has no list (part 46): [LOOKING] while j3 checks the agent, [NONE] when the
 * agent answered with no model, [NOT_CHECKED] for an agent that j3 does not check before its start, [LATER] when
 * the check failed or has not run.
 */
enum class ModelsNote { LOOKING, NONE, NOT_CHECKED, LATER }

/** The line of the Model section for [models]; null when there is a list. [started]: the thread's agent runs. [checkable]: j3 checks this agent's models. */
fun modelsNote(models: List<ModelChoice>, started: Boolean, checking: Boolean, checkable: Boolean, listedNone: Boolean): ModelsNote? = when {
  models.isNotEmpty() -> null
  checking -> ModelsNote.LOOKING
  started || listedNone -> ModelsNote.NONE
  !checkable -> ModelsNote.NOT_CHECKED
  else -> ModelsNote.LATER
}

/** The words of [note] for the agent [agentName]; [leavesHistory]: a check of it was seen to leave a conversation. */
fun modelsNoteText(note: ModelsNote, agentName: String, leavesHistory: Boolean): String = when (note) {
  ModelsNote.LOOKING -> "Looking for the models of $agentName…"
  ModelsNote.NONE -> "$agentName lists no models here."
  ModelsNote.NOT_CHECKED -> "Listed once $agentName has started. A check before that ${if (leavesHistory) "would" else "could"} leave a conversation in its history."
  ModelsNote.LATER -> MODELS_LATER
}

/** The row of an agent that lists no models: its own default runs. */
fun agentDefault(agentName: String): String = "$agentName's default"

/** A pick that the newest list lacks: its [id], its [label] as it was listed, and what runs [instead]. */
data class GonePick(val id: String, val label: String, val instead: String)

/**
 * The pick [modelId] when the newest list [models] lacks it, before the agent has [started] (after that the thread
 * says what runs, and stays on it). Its name comes from [dropped]; what runs instead is the agent's own model [current], else its default.
 * An empty list lacks nothing, unless a check found that the agent lists no model now ([listedNone]).
 */
fun gonePick(modelId: String?, models: List<ModelChoice>, started: Boolean, dropped: List<ModelChoice>, current: String?, agentName: String, listedNone: Boolean = false): GonePick? {
  if (modelId == null || started || (models.isEmpty() && !listedNone) || models.any { it.id == modelId }) return null
  val label = dropped.firstOrNull { it.id == modelId }?.label ?: modelId
  return GonePick(modelId, label, models.firstOrNull { it.id == current }?.label ?: agentDefault(agentName))
}

/** The line over the box for [gone]. */
fun goneLine(gone: GonePick, agentName: String): String = "${gone.label} is no longer offered by $agentName. It will run ${gone.instead}."
