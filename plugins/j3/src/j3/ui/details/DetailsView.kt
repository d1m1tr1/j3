package j3.ui.details

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import j3.setup.SetupFile
import j3.setup.SetupGroup
import j3.setup.SetupGroupView
import j3.artifacts.quiet
import j3.artifacts.turnFact
import j3.threads.DocState
import j3.ui.J3Palette
import j3.ui.QuietRow
import j3.ui.QuietRowLook
import j3.ui.RowFact
import j3.ui.shadeColor
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.Tooltip
import java.nio.file.Path

/** What the Details window can do. Each is the user's click. */
class DetailsActions(
  val toggle: (BlockId) -> Unit = {},
  /** Answers the request of this card by the choice with this id, as the card showed it: the way the thread's own row answers it. */
  val answer: (NeedsYou, String) -> Unit = { _, _ -> },
  /** Shows the line of the item with this key in the thread. */
  val showInThread: (String) -> Unit = {},
  /** Opens the thread of this id: `Talked to <title>` in Now. */
  val openThread: (String) -> Unit = {},
  val openTerminal: () -> Unit = {},
  /** Opens the swatches of the colour labels for the thread. */
  val pickLabel: () -> Unit = {},
  val showFolder: () -> Unit = {},
  val copyPath: () -> Unit = {},
  val runCommand: (CommandRow) -> Unit = {},
  val stopCommand: (CommandRow) -> Unit = {},
  val setUpCommands: () -> Unit = {},
  val copyText: (String) -> Unit = {},
  /** Opens the document at this path of the thread's folder, as a tab that is read. */
  val openDocument: (String) -> Unit = {},
  /** `Send to thread…` and `Ask another thread…` ([ask]) for the document of this row: the list of threads opens, and nothing is sent. Null where no list can open. */
  val sendDocument: ((row: DocumentRow, ask: Boolean) -> Unit)? = null,
  /**
   * The menu of a document's row, at the pointer: `Open`, `Send to thread…` and `Ask another thread…`. Nothing is
   * sent when it opens. Null for no menu.
   */
  val documentMenu: ((DocumentRow) -> Unit)? = null,
  /** Opens the notes of the thread in a tab the user can write in. */
  val openNotes: () -> Unit = {},
  /** Opens an artifact of Details › Artifacts, as the Artifacts window's Open does. */
  val openArtifact: (j3.artifacts.ArtifactRow) -> Unit = {},
  /** `All artifacts…`: the Artifacts window, filtered to this thread. */
  val allArtifacts: () -> Unit = {},
  val openSetupFile: (SetupFile, () -> Unit) -> Unit = { _, _ -> },
  val openSetupFolder: () -> Unit = {},
  val manageSetup: () -> Unit = {},
  val readSetupAgain: () -> Unit = {},
  /** `Copy now`: copies these setup files of the project folder into the thread's worktree. */
  val copySetupFiles: (List<String>) -> Unit = {},
  /** `Always for this project`: lists these setup files in the project's `j3.json`, to be copied into each new worktree. */
  val alwaysCopySetupFiles: (List<String>) -> Unit = {},
  val askUsage: () -> Unit = {},
  val compareSnapshot: (Int) -> Unit = {},
  val restoreSnapshot: (Int) -> Unit = {},
  val pickProject: (String) -> Unit = {},
  /** `Add Project…` to the window's workspace. */
  val addProject: () -> Unit = {},
  /** `All Workspaces…`. */
  val allWorkspaces: () -> Unit = {},
  val projectTerminal: () -> Unit = {},
  val rescan: () -> Unit = {},
)

private val MONO = FontFamily.Monospace

@Composable private fun dim() = shadeColor(J3Palette.dim)
@Composable private fun quiet() = shadeColor(J3Palette.quiet)
@Composable private fun soft() = shadeColor(J3Palette.soft)
@Composable private fun words() = shadeColor(J3Palette.text)
@Composable private fun link() = shadeColor(J3Palette.link)

/**
 * A button that is a picture, [box] wide with a picture of [picture], lighter under the pointer. [tip] is its tooltip; a button that is [off] says there why.
 * It has the ring of a quiet row while it has the keyboard focus. A press of the mouse gives it the focus with no ring.
 */
@Composable
internal fun GlyphButton(tip: String, glyph: Glyph, box: Dp = 24.dp, picture: Dp = 16.dp, ink: Color = dim(), off: Boolean = false, onClick: () -> Unit) {
  val source = remember { MutableInteractionSource() }
  val hovered by source.collectIsHoveredAsState()
  val focused by source.collectIsFocusedAsState()
  // A press of the mouse also gives the button the focus: no ring then, until a key is used.
  var byPointer by remember { mutableStateOf(false) }
  androidx.compose.runtime.LaunchedEffect(focused) { if (!focused) byPointer = false }
  val shown = j3.ui.LocalShown.current
  val over = shown?.hovered ?: hovered
  val ring = shown?.focused ?: (focused && !byPointer)
  val shape = RoundedCornerShape(j3.ui.QuietRowLook.CORNER.dp)
  Tooltip(tooltip = { Text(tip) }) {
    Box(
      Modifier.size(box).clip(shape).background(if (over && !off) shadeColor(J3Palette.hover) else Color.Transparent)
        .then(if (ring) Modifier.border(1.dp, shadeColor(J3Palette.focus), shape) else Modifier)
        .pointerInput(Unit) {
          awaitPointerEventScope {
            while (true) {
              if (awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial).type == androidx.compose.ui.input.pointer.PointerEventType.Press) byPointer = true
            }
          }
        }
        .onPreviewKeyEvent { byPointer = false; false }
        .hoverable(source).clickable(interactionSource = source, indication = androidx.compose.foundation.LocalIndication.current, enabled = !off, onClick = onClick)
        .semantics { contentDescription = tip },
      contentAlignment = Alignment.Center,
    ) {
      val drawn = if (off) shadeColor(J3Palette.disabledText) else ink
      Canvas(Modifier.size(picture)) { glyph(drawn) }
    }
  }
}

/** Words that are a link. */
@Composable
internal fun LinkText(text: String, modifier: Modifier = Modifier, small: Boolean = false, onClick: () -> Unit) {
  Text(text, color = link(), fontSize = if (small) 12.sp else 13.sp, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
       modifier = modifier.clip(RoundedCornerShape(4.dp)).clickable(onClick = onClick))
}

/** The head of a block: its mark, its name, something beside the name, and at the right what [right] draws, or the summary of a folded block. */
@Composable
private fun Head(block: Block, beside: String?, onToggle: () -> Unit, right: @Composable RowScope.() -> Unit = {}) {
  Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)).clickable(onClick = onToggle).semantics { contentDescription = "${block.id.title}, ${if (block.folded) "folded" else "open"}" },
      horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
    val mark = quiet()
    Canvas(Modifier.size(12.dp)) { (if (block.folded) chevronRight else chevronDown)(mark) }
    Text(block.id.title.uppercase(), color = dim(), fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.06.em, maxLines = 1, softWrap = false)
    if (beside != null && !block.folded) Text(beside, color = quiet(), fontSize = 12.sp, maxLines = 1, softWrap = false)
    // The whole line is under the pointer, for a window too narrow for it.
    if (block.folded) Tooltip(tooltip = { Text(block.summary.ifEmpty { block.id.title }) }, modifier = Modifier.weight(1f)) {
      // Too wide: whole items go from its end, and no item is cut.
      val measurer = androidx.compose.ui.text.rememberTextMeasurer()
      val style = org.jetbrains.jewel.foundation.theme.JewelTheme.defaultTextStyle.copy(fontSize = 12.sp)
      androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
        val room = constraints.maxWidth
        val shown = remember(block.summary, room, style) { summaryThatFits(block.summary, room) { measurer.measure(it, style, maxLines = 1, softWrap = false).size.width } }
        Text(shown, color = quiet(), fontSize = 12.sp, maxLines = 1, softWrap = false, textAlign = TextAlign.End, modifier = Modifier.fillMaxWidth())
      }
    }
    else {
      Spacer(Modifier.weight(1f))
      right()
    }
  }
}

/** A grid of facts: the names in a column of 76, the values beside them. */
@Composable
private fun Facts(rows: List<FactRow>, onAction: (String) -> Unit = {}) {
  Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    for (row in rows) {
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(row.name, color = dim(), maxLines = 1, softWrap = false, modifier = Modifier.width(76.dp))
        // A fact that opens something is a button: the keys reach it, and it says what it is.
        val press = row.action?.let { action ->
          Modifier.semantics { role = androidx.compose.ui.semantics.Role.Button; contentDescription = "${row.name}: ${row.value}" }.clickable { onAction(action) }
        } ?: Modifier
        Row(Modifier.weight(1f).then(press), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
          row.dot?.let { Box(Modifier.size(8.dp).background(shadeColor(J3Palette.projects[it]), CircleShape)) }
          if (row.icon == STACK_ICON) { val ink = dim(); Canvas(Modifier.size(14.dp)) { stackGlyph(ink) } }
          j3.ui.labelColour(row.label, org.jetbrains.jewel.foundation.theme.JewelTheme.isDark)?.let { Box(Modifier.size(10.dp).background(it, CircleShape)) }
          val dimmed = dim()
          val value = buildAnnotatedString {
            when (row.style) {
              FactStyle.MONO -> withStyle(SpanStyle(fontFamily = MONO, fontSize = 12.sp)) { append(row.value) }
              else -> append(row.value)
            }
            if (row.dim.isNotEmpty()) withStyle(SpanStyle(color = dimmed)) { append(" " + row.dim) }
          }
          when (row.style) {
            // A path keeps to one line, cut in the middle; the whole path is its tooltip (board, version 9).
            FactStyle.PATH -> Tooltip(tooltip = { Text(row.tip ?: row.value) }, modifier = Modifier.weight(1f)) {
              val measurer = androidx.compose.ui.text.rememberTextMeasurer()
              val style = org.jetbrains.jewel.foundation.theme.JewelTheme.defaultTextStyle.copy(fontFamily = MONO, fontSize = 12.sp)
              androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
                val room = constraints.maxWidth
                val shown = remember(row.value, room, style) { middleCut(row.value, room) { measurer.measure(it, style, maxLines = 1, softWrap = false).size.width } }
                Text(shown, color = soft(), fontFamily = MONO, fontSize = 12.sp, maxLines = 1, softWrap = false)
              }
            }
            FactStyle.DIM -> Text(value, color = dimmed)
            else -> Text(value, color = words())
          }
        }
      }
    }
  }
}

/** A command of the project as a row: a dot that says whether its terminal is open, its name, the command, and Run or Stop. */
@Composable
private fun Command(row: CommandRow, runTip: String, onRun: () -> Unit, onStop: () -> Unit) {
  val running = row.terminal != null
  Row(Modifier.fillMaxWidth().background(if (running) shadeColor(J3Palette.rowGround) else Color.Transparent, RoundedCornerShape(6.dp)).padding(start = 8.dp, top = 4.dp, end = 6.dp, bottom = 4.dp),
      horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
    if (running) Box(Modifier.size(7.dp).background(shadeColor(J3Palette.live), CircleShape))
    else Box(Modifier.size(7.dp).border(1.dp, shadeColor(J3Palette.faint), CircleShape))
    // The name keeps its width up to a part of the row; the command has the rest, and the button stands at the right edge.
    Text(row.name, color = words(), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 120.dp))
    Text(row.command, color = dim(), fontFamily = MONO, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
    if (running) GlyphButton("Stop: close its terminal", stopSquare, box = 22.dp, picture = 14.dp, ink = soft(), onClick = onStop)
    else GlyphButton(runTip, runTriangle, box = 22.dp, picture = 14.dp, ink = soft(), onClick = onRun)
  }
}

/** A bar of 4, filled to [percent]. */
@Composable
private fun Bar(percent: Int, fill: Color) {
  Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(shadeColor(J3Palette.hover))) {
    if (percent > 0) Box(Modifier.fillMaxWidth(percent.coerceIn(0, 100) / 100f).fillMaxHeight().background(fill))
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NeedsYouCard(card: NeedsYou, actions: DetailsActions) {
  val shape = RoundedCornerShape(8.dp)
  Column(Modifier.padding(start = 12.dp, top = 12.dp, end = 12.dp).fillMaxWidth().background(shadeColor(J3Palette.needGround), shape).border(1.dp, shadeColor(J3Palette.needLine), shape)
           .padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
      Text("NEEDS YOU", color = shadeColor(J3Palette.needHead), fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.04.em, maxLines = 1, softWrap = false)
      Spacer(Modifier.weight(1f))
      Text(card.age, color = shadeColor(J3Palette.needAge), fontSize = 12.sp, maxLines = 1, softWrap = false)
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
      Text(card.lead, color = words(), modifier = Modifier.align(Alignment.CenterVertically))
      card.code?.let {
        Text(it, color = words(), fontFamily = MONO, fontSize = 12.sp, maxLines = codeLines(card), overflow = TextOverflow.Ellipsis,
             modifier = Modifier.background(shadeColor(J3Palette.panel), RoundedCornerShape(4.dp)).padding(horizontal = 5.dp, vertical = 1.dp))
      }
      if (card.tail.isNotEmpty()) Text(card.tail, color = words(), modifier = Modifier.align(Alignment.CenterVertically))
    }
    // The buttons wrap in a narrow window: none is cut and none lies on another.
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
      val button = RoundedCornerShape(6.dp)
      if (card.allowId != null) {
        Tooltip(tooltip = { Text("Allow this once. The thread's own row gives the other answers.") }) {
          Text("Allow once", color = shadeColor(J3Palette.onAccent), fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false,
               modifier = Modifier.clip(button).background(shadeColor(J3Palette.accent)).clickable { actions.answer(card, card.allowId) }.padding(horizontal = 12.dp, vertical = 4.dp))
        }
      }
      if (card.denyId != null) {
        Text("Deny", color = words(), maxLines = 1, softWrap = false,
             modifier = Modifier.clip(button).border(1.dp, shadeColor(J3Palette.needLine), button).clickable { actions.answer(card, card.denyId) }.padding(horizontal = 12.dp, vertical = 4.dp))
      }
      Spacer(Modifier.weight(1f))
      LinkText("Show in thread", Modifier.align(Alignment.CenterVertically).padding(4.dp)) { actions.showInThread(card.key) }
    }
  }
}

@Composable
private fun WorkspaceBody(space: Workspace, actions: DetailsActions) {
  Facts(space.rows)
  space.note?.let { Text(it, color = dim()) }
  space.problem?.let { Text(it, color = shadeColor(J3Palette.red)) }
  if (space.commands.isNotEmpty()) {
    Column(Modifier.padding(top = 2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
      for (row in space.commands) Command(row, "Run", { actions.runCommand(row) }, { actions.stopCommand(row) })
    }
  }
  else if (space.canSetUp && (space.commandsNote != null || space.problem != null)) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
      space.commandsNote?.let { Text(it, color = dim(), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false)) }
      LinkText(if (space.problem == null) "Set up…" else "Project commands…", onClick = actions.setUpCommands)
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NowBody(now: Now, actions: DetailsActions) {
  now.waiting?.let { WaitingLineText(it, Modifier.padding(horizontal = 8.dp)) }
  // Board `Talk` 4: `Talked to <title> · 2 sent, 1 received`, the title a link to that thread.
  now.talked?.let { talked ->
    Row(verticalAlignment = Alignment.CenterVertically) {
      Text("Talked to ", color = dim(), maxLines = 1, softWrap = false)
      LinkText(talked.title, Modifier.weight(1f, fill = false)) { actions.openThread(talked.thread) }
      Text(" · ${j3.talk.talkedCounts(talked.sent, talked.received)}", color = dim(), maxLines = 1, softWrap = false)
    }
  }
  now.progress?.let { progress ->
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
      Text(progress.line, color = words(), maxLines = 2, overflow = TextOverflow.Ellipsis)
      Bar(progress.percent, shadeColor(J3Palette.accent))
    }
  }
  val evidence = evidenceShown(now.evidence)
  if (now.rows.isNotEmpty() || evidence.isNotEmpty()) {
    // Board `Panels`, 2 and 3: the rows one under another, then the count and the results at the left edge of the names.
    Column {
      for (row in now.rows) AgentRowView(row, actions)
      if (now.more > 0) UnderRows { Text("${now.more} earlier are in the thread", color = quiet(), fontSize = QuietRowLook.SMALL.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
      if (evidence.isNotEmpty()) EvidenceRows(evidence, Modifier.padding(start = NAMES_EDGE, top = 6.dp, end = QuietRowLook.PAD.dp))
    }
  }
  if (now.skills.isNotEmpty()) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
      for (skill in now.skills) {
        Text(skill, color = soft(), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
             modifier = Modifier.background(shadeColor(J3Palette.hover), RoundedCornerShape(10.dp)).padding(horizontal = 8.dp, vertical = 1.dp))
      }
    }
  }
}

/** The 16 px line icon of a subagent that is no check: a head and shoulders, in the hand of the icons of the Artifacts window. */
internal val AGENT_ICON = listOf("M10.33 5.33a2.33 2.33 0 1 1-4.67 0a2.33 2.33 0 1 1 4.67 0Z", "M3.33 13.33c.67-2.67 2.67-4 4.67-4s4 1.33 4.67 4")

/** Where the names of the quiet rows start: the side of the row, the icon and the gap after it. */
private val NAMES_EDGE = (QuietRowLook.PAD + QuietRowLook.ICON + QuietRowLook.GAP).dp

/** The key of a row of Now, or the path of a document, that a dev picture draws under the pointer; null for none. */
internal val LocalPointedRow = androidx.compose.runtime.compositionLocalOf<String?> { null }

/** [row] drawn under the pointer when a dev picture points at [id]. */
@Composable
private fun Pointed(id: String, row: @Composable () -> Unit) {
  if (LocalPointedRow.current == id) CompositionLocalProvider(j3.ui.LocalShown provides j3.ui.Shown(hovered = true), content = row) else row()
}

/** A subagent or a check of Now as a quiet row. A press shows its line in the thread. */
@Composable
private fun AgentRowView(row: AgentRow, actions: DetailsActions) = Pointed(row.key) {
  val (tone, live) = when (row.tone) {
    Tone.RUNNING -> RowFact.LIVE to true
    Tone.ASK -> RowFact.ASK to true
    Tone.FAILED -> RowFact.FAILED to false
    Tone.QUIET -> RowFact.QUIET to false
  }
  val findings = row.copy
  // The whole title is the tooltip: a narrow window cuts it.
  QuietRow(
    if (row.check) j3.ui.windows.artifactIcon(j3.artifacts.ArtifactKind.RESULT) else AGENT_ICON, row.title, tail = row.tail, fact = row.fact, factTone = tone, live = live,
    tip = row.title, actions = if (findings == null) null else ({ RowButton("Copy findings", copyGlyph) { actions.copyText(findings) } }), onClick = { actions.showInThread(row.key) },
  )
}

/** A button of 22 in a quiet row, in place of its fact. It is lighter under the pointer itself, whatever the row is. */
@Composable
private fun RowButton(tip: String, glyph: Glyph, onClick: () -> Unit) {
  CompositionLocalProvider(j3.ui.LocalShown provides null) { GlyphButton(tip, glyph, box = 22.dp, picture = 14.dp, onClick = onClick) }
}

/** A line under quiet rows, 26 high. It starts at the left edge of their names (board `Panels`: `60 earlier are in the thread`, `Show 4 more`). */
@Composable
private fun UnderRows(content: @Composable RowScope.() -> Unit) {
  Row(Modifier.fillMaxWidth().height(26.dp).padding(start = NAMES_EDGE, end = QuietRowLook.PAD.dp), verticalAlignment = Alignment.CenterVertically, content = content)
}

/**
 * What the thread does or waits for, as the board `Waiting` draws it: the words, amber when the wait is for the
 * user, a command or a name in the letters of code at 12, and the time and the rest dim.
 */
@Composable
internal fun WaitingLineText(line: j3.ui.WaitingLine, modifier: Modifier = Modifier) {
  // The command gives way in a narrow window; the time after it stays whole.
  Row(modifier, verticalAlignment = Alignment.CenterVertically) {
    Text(line.lead, color = if (line.forUser) shadeColor(J3Palette.ranRunning) else words(), maxLines = 1, softWrap = false)
    if (line.code.isNotEmpty()) Text(line.code, color = words(), fontFamily = MONO, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
    Text(line.dim, color = dim(), maxLines = 1, softWrap = false)
  }
}

/**
 * The last result of each kind of declared command, as board `Panels` draws it: the kind in a column of 44, the
 * result in its colour, the time and the turn quiet at 12 after it, the rows 4 apart.
 */
@Composable
internal fun EvidenceRows(rows: List<j3.actions.EvidenceRow>, modifier: Modifier = Modifier) {
  Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
    for (row in rows) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Text(row.kind.label, color = dim(), maxLines = 1, softWrap = false, modifier = Modifier.width(44.dp))
        val tint = row.evidence?.let { j3.ui.chat.evidenceColor(it.state) } ?: dim()
        Text(row.result, color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        if (row.dim.isNotEmpty()) Text(" · ${row.dim}", color = quiet(), fontSize = QuietRowLook.SMALL.sp, maxLines = 1, softWrap = false)
      }
    }
  }
}

/**
 * The notes of the thread, the first row of Documents, as board `Panels` draws it: the notes icon, `Notes of this
 * thread` and what they hold as the fact. The tooltip says the whole line: the turn that changed them, and `kept by the agent`.
 */
@Composable
internal fun NotesRowView(row: NotesRow, onOpen: () -> Unit) {
  QuietRow(j3.ui.windows.artifactIcon(j3.artifacts.ArtifactKind.NOTES), "Notes of this thread", fact = row.fact, tip = row.tip, onClick = onOpen)
}

/**
 * Details › Documents as board `Panels` draws it: the notes, then five documents and `Show N more`. Once [expanded],
 * all are listed, and [onExpand] asks for that. A document says its turn, or `removed` or `not checked` in its place
 * ([documentFact]). Under the pointer and with the keyboard focus, its two actions stand in place of the fact. The
 * right button of the mouse opens its menu.
 */
@Composable
internal fun DocumentsBody(rows: List<DocumentRow>, notes: NotesRow?, actions: DetailsActions, expanded: Boolean = false, onExpand: () -> Unit = {}) {
  val (shown, more) = shownDocuments(rows, expanded)
  Column {
    notes?.let { NotesRowView(it, actions.openNotes) }
    for (row in shown) DocumentRowView(row, actions)
    if (more > 0) UnderRows { LinkText("Show $more more", small = true, onClick = onExpand) }
  }
}

@Composable
private fun DocumentRowView(row: DocumentRow, actions: DetailsActions) = Pointed(row.path) {
  val there = row.state == DocState.THERE
  val send = actions.sendDocument
  // The two actions of the chat's documents card, for the same document: where it is goes, never what is in it.
  val buttons: (@Composable RowScope.() -> Unit)? = if (send == null) null else ({
    RowButton(j3.ui.chat.SEND_TO_THREAD, sendGlyph) { send(row, false) }
    RowButton(j3.ui.chat.ASK_ANOTHER_THREAD, askGlyph) { send(row, true) }
  })
  val menu = actions.documentMenu?.let { open -> { open(row) } }
  // A document that cannot be opened is still one stop of the keys: a press opens its menu, with Open not enabled.
  QuietRow(
    j3.ui.windows.artifactIcon(j3.artifacts.ArtifactKind.DOCUMENT), row.title, fact = documentFact(row), strong = there, tip = documentTip(row),
    actions = buttons, onMenu = menu, onClick = if (there) ({ actions.openDocument(row.path) }) else menu,
  )
}

/**
 * Details › Artifacts with the quiet row of board `Panels`: the three newest, then `All artifacts…`. Each row has its
 * icon, its detail and its turn, or `removed` in its place ([j3.artifacts.turnFact]). A quiet row ([j3.artifacts.quiet]) is dim.
 */
@Composable
internal fun ArtifactsBody(artifacts: DetailsArtifacts, actions: DetailsActions) {
  Column {
    for (row in artifacts.newest) {
      QuietRow(
        j3.ui.windows.artifactIcon(row.kind), row.title, tail = row.detail, fact = row.turnFact(), strong = !row.quiet(), tip = row.path,
        onClick = if (row.dim) null else ({ actions.openArtifact(row) }),
      )
    }
    UnderRows { LinkText(ALL_ARTIFACTS, small = true, onClick = actions.allArtifacts) }
  }
}

@Composable
private fun SetupBody(threadId: String, setup: Setup, actions: DetailsActions) {
  // What the user opened, closed or asked more of, for this thread.
  var toggled by remember(threadId) { mutableStateOf<Map<SetupGroup, Boolean>>(emptyMap()) }
  var expanded by remember(threadId) { mutableStateOf<Set<SetupGroup>>(emptySet()) }
  // The files that were not where their rows said, until the setup is read again.
  var moved by remember(threadId, setup.groups) { mutableStateOf<Set<Path>>(emptySet()) }
  if (setup.missing.isNotEmpty()) {
    val shape = RoundedCornerShape(8.dp)
    Column(Modifier.fillMaxWidth().background(shadeColor(J3Palette.needGround), shape).border(1.dp, shadeColor(J3Palette.needLine), shape).padding(horizontal = 10.dp, vertical = 8.dp),
           verticalArrangement = Arrangement.spacedBy(6.dp)) {
      Text(missingLine(setup.missing.size), color = shadeColor(J3Palette.needText))
      Text(setup.missing.joinToString(" · "), color = shadeColor(J3Palette.needAge), fontSize = 12.sp, fontFamily = MONO)
      Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        LinkText("Copy now") { actions.copySetupFiles(setup.missing) }
        LinkText("Always for this project") { actions.alwaysCopySetupFiles(setup.missing) }
      }
    }
  }
  for (group in setup.groups) {
    val closed = toggled[group.group] ?: groupClosedAtFirst(group.group)
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
      Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)).clickable { toggled = toggled + (group.group to !closed) }.padding(vertical = 2.dp),
          horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        val mark = quiet()
        Canvas(Modifier.size(10.dp)) { (if (closed) chevronRight else chevronDown)(mark) }
        Text(group.title, color = words(), fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false)
        Text(group.count.toString(), color = quiet(), fontSize = 12.sp, maxLines = 1, softWrap = false)
        val note = when (group.group) {
          SetupGroup.SKILLS -> group.rows.count { skillUsed(it, setup.used) }.takeIf { it > 0 }?.let { "$it used in this thread" }
          SetupGroup.COMMANDS -> "as the agent announced them"
          else -> null
        }
        if (note != null) Text(note, color = quiet(), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.End, modifier = Modifier.weight(1f))
      }
      if (!closed) GroupRows(group, setup, group.group in expanded, moved, { expanded = expanded + group.group }, { moved = moved + it }, actions)
    }
  }
}

@Composable
private fun GroupRows(group: SetupGroupView, setup: Setup, expanded: Boolean, moved: Set<Path>, onMore: () -> Unit, onMoved: (Path) -> Unit, actions: DetailsActions) {
  // The skills the thread used stand first: their mark is in sight before `Show N more`.
  val (rows, more) = shownRows(if (group.group == SetupGroup.SKILLS) usedFirst(group.rows, setup.used) else group.rows, expanded)
  for (row in rows) {
    val gone = row.file != null && row.file in moved
    val file = row.file?.takeIf { !gone }
    val twoLines = row.detail.isNotEmpty() && (group.group == SetupGroup.SKILLS || group.group == SetupGroup.SUBAGENTS || group.group == SetupGroup.COMMANDS)
    val open = if (file != null) Modifier.clip(RoundedCornerShape(4.dp)).clickable { actions.openSetupFile(SetupFile(group.group, file, group.roots)) { onMoved(file) } } else Modifier
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, top = 2.dp, bottom = 2.dp)) {
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        // The name and what follows it have the room that the source at the right edge leaves.
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
          Text(row.name, color = if (file != null) link() else words(), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false).then(open))
          if (group.group == SetupGroup.SKILLS && skillUsed(row, setup.used)) {
            Tooltip(tooltip = { Text("Used in this thread") }) { Box(Modifier.size(6.dp).background(shadeColor(J3Palette.live), CircleShape)) }
          }
          if (!twoLines && row.detail.isNotEmpty()) Text(row.detail, color = dim(), maxLines = 1, softWrap = false)
        }
        Text(if (gone) "moved" else sourceShown(group.group, row.source), color = dim(), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 160.dp))
      }
      if (twoLines) Text(row.detail, color = dim(), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
  }
  if (more > 0) LinkText("Show $more more", Modifier.padding(start = 16.dp, top = 2.dp, bottom = 2.dp), onClick = onMore)
  group.note?.let { Text("Names only. $it", color = dim(), fontSize = 12.sp, modifier = Modifier.padding(start = 16.dp, top = 2.dp, bottom = 2.dp)) }
}

@Composable
private fun UsageBody(usage: UsageFacts) {
  if (usage.percent != null) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Context", color = dim(), maxLines = 1, softWrap = false)
        Spacer(Modifier.weight(1f))
        val dimmed = dim()
        Text(buildAnnotatedString {
          append(usage.used.orEmpty())
          withStyle(SpanStyle(color = dimmed)) { append(" " + usage.size.orEmpty()) }
        }, color = words(), maxLines = 1, softWrap = false)
      }
      val fill = when (j3.usage.meterLevel(usage.percent)) {
        j3.usage.MeterLevel.NORMAL -> shadeColor(J3Palette.meter)
        j3.usage.MeterLevel.HIGH -> shadeColor(J3Palette.amber)
        j3.usage.MeterLevel.FULL -> shadeColor(J3Palette.red)
      }
      Bar(usage.percent, fill)
    }
  }
  if (usage.grid.isNotEmpty()) Facts(usage.grid)
  for (line in usage.lines) Text(line, color = words())
  if (usage.percent == null && usage.lines.isEmpty() && usage.grid.isEmpty()) Text("Reported by the agent once it has answered a message.", color = dim())
}

@Composable
private fun SnapshotsBody(snapshots: Snapshots, actions: DetailsActions) {
  Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
    for (row in snapshots.rows) {
      val compare = if (snapshots.whyNotCompare == null) Modifier.clickable { actions.compareSnapshot(row.index) } else Modifier
      Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).then(compare).padding(start = 8.dp, top = 4.dp, end = 4.dp, bottom = 4.dp),
          horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (row.turn.isNotEmpty()) Text(row.turn, color = dim(), maxLines = 1, softWrap = false, modifier = Modifier.widthIn(min = 44.dp))
        Tooltip(tooltip = { Text(snapshots.whyNotCompare?.let { "Compare with now. $it" } ?: "Compare with now") }, modifier = Modifier.weight(1f)) {
          Text(row.what, color = words(), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text(row.age, color = dim(), fontSize = 12.sp, maxLines = 1, softWrap = false)
        GlyphButton(snapshots.whyNotRestore?.let { "Restore the files to this point. $it" } ?: "Restore the files to this point", restoreGlyph, box = 22.dp, picture = 14.dp, ink = soft(),
                    off = snapshots.whyNotRestore != null) { actions.restoreSnapshot(row.index) }
      }
    }
    if (snapshots.older > 0) Text("${snapshots.older} older ${if (snapshots.older == 1) "snapshot is" else "snapshots are"} kept and not listed.", color = dim(), fontSize = 12.sp, modifier = Modifier.padding(start = 8.dp))
  }
}

@Composable
private fun ProjectBody(project: ProjectFacts) {
  Facts(listOf(FactRow("Folder", project.folder, style = FactStyle.PATH), FactRow("Threads", project.threads, project.threadsDim)))
  if (project.repos.isNotEmpty()) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
      for (repo in project.repos) {
        Row(Modifier.fillMaxWidth().padding(start = if (repo.indent) 24.dp else 8.dp, top = 3.dp, end = 8.dp, bottom = 3.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          Text(repo.name, color = if (repo.dim) quiet() else words(), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
          if (repo.dim) Text(repo.note, color = quiet(), fontSize = 12.sp, maxLines = 1, softWrap = false)
          else Text(repo.note, color = dim(), fontSize = 12.sp, fontFamily = MONO, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 180.dp))
        }
      }
    }
  }
}

/**
 * The block `Workspace` with no thread in front (board `None`, version 9): the stack icon and the workspace's name
 * beside the head, `Add Project…` and `All Workspaces…` as icons, then a row per project, the chosen one filled.
 */
@Composable
private fun SpaceBlock(block: Block, first: Boolean, last: Boolean, space: SpaceFacts, toggle: () -> Unit, actions: DetailsActions) {
  Column(Modifier.fillMaxWidth().padding(start = 14.dp, top = if (first) 14.dp else 12.dp, end = 14.dp, bottom = if (last) 14.dp else 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)).clickable(onClick = toggle).semantics { contentDescription = "${block.id.title}, ${if (block.folded) "folded" else "open"}" },
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
      val mark = quiet()
      Canvas(Modifier.size(12.dp)) { (if (block.folded) chevronRight else chevronDown)(mark) }
      Text(block.id.title.uppercase(), color = dim(), fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.06.em, maxLines = 1, softWrap = false)
      Row(Modifier.padding(start = 4.dp).weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        val ink = dim()
        Canvas(Modifier.size(14.dp)) { stackGlyph(ink) }
        Text(space.name, color = words(), maxLines = 1, overflow = TextOverflow.Ellipsis)
      }
      Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        GlyphButton("Add Project…", plusGlyph, onClick = actions.addProject)
        GlyphButton("All Workspaces…", gridGlyph, onClick = actions.allWorkspaces)
      }
    }
    if (!block.folded) Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
      for (row in space.rows) {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).background(if (row.chosen) shadeColor(J3Palette.rowGround) else Color.Transparent)
              .clickable { actions.pickProject(row.path) }.padding(horizontal = 8.dp, vertical = 3.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
          Box(Modifier.size(8.dp).background(shadeColor(J3Palette.projects[row.dot]), CircleShape))
          Text(row.name, color = words(), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
          Text(row.threads, color = dim(), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 200.dp))
        }
      }
    }
  }
}

/** One block: its head, and under it its body while it is open. [first] is the block at the top of the window. */
@Composable
private fun BlockView(block: Block, first: Boolean, last: Boolean, gap: Dp, beside: String?, onToggle: () -> Unit, right: @Composable RowScope.() -> Unit = {}, body: @Composable () -> Unit) {
  Column(Modifier.fillMaxWidth().padding(start = 14.dp, top = if (first) 14.dp else 12.dp, end = 14.dp, bottom = if (last) 14.dp else 4.dp), verticalArrangement = Arrangement.spacedBy(gap)) {
    Head(block, beside, onToggle, right)
    if (!block.folded) body()
  }
}

/**
 * The Details window: the blocks of [facts] that have something to say, top to bottom, each under its head. A click
 * on a head folds its block. The line at the foot stays at the bottom of the window, under what scrolls.
 */
@Composable
fun DetailsView(facts: DetailsFacts, folded: Set<String>, actions: DetailsActions = DetailsActions()) {
  val blocks = detailsBlocks(facts, folded)
  // `Show N more` of Documents holds while the window shows this thread, also while the block is folded.
  var documentsExpanded by remember(facts.threadId) { mutableStateOf(false) }
  Column(Modifier.fillMaxSize().background(shadeColor(J3Palette.panel))) {
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
      var drawn = 0
      for ((at, block) in blocks.withIndex()) {
        val last = at == blocks.lastIndex
        if (block.id == BlockId.NEEDS_YOU) {
          facts.needsYou?.let { NeedsYouCard(it, actions) }
          continue
        }
        // A line between two blocks.
        if (drawn++ > 0) Box(Modifier.padding(start = 14.dp, top = 10.dp, end = 14.dp).fillMaxWidth().height(1.dp).background(shadeColor(J3Palette.hover)))
        val first = drawn == 1
        val toggle = { actions.toggle(block.id) }
        when (block.id) {
          BlockId.WORKSPACE -> facts.workspace?.let { space ->
            BlockView(block, first, last, 8.dp, null, toggle, right = {
              Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                GlyphButton("Open a terminal here", terminalGlyph, onClick = actions.openTerminal)
                GlyphButton("Show in Finder", folderGlyph, onClick = actions.showFolder)
                GlyphButton("Copy path", copyGlyph, onClick = actions.copyPath)
              }
            }) { WorkspaceBody(space, actions) }
          }
          BlockId.NOW -> facts.now?.let { now ->
            BlockView(block, first, last, 6.dp, null, toggle, right = { Text(now.head, color = dim(), fontSize = 12.sp, maxLines = 1, softWrap = false) }) { NowBody(now, actions) }
          }
          BlockId.DOCUMENTS -> BlockView(block, first, last, 6.dp, documentCount(facts).toString(), toggle) { DocumentsBody(facts.documents, facts.notes, actions, documentsExpanded) { documentsExpanded = true } }
          BlockId.ARTIFACTS -> facts.artifacts?.let { artifacts ->
            BlockView(block, first, last, 6.dp, artifacts.count.toString(), toggle) { ArtifactsBody(artifacts, actions) }
          }
          BlockId.SETUP -> facts.setup?.let { setup ->
            BlockView(block, first, last, 10.dp, setup.agent, toggle, right = {
              Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                if (setup.folder != null) GlyphButton("Open the agent's setup folder", folderGlyph, onClick = actions.openSetupFolder)
                if (setup.cli != null) GlyphButton("Manage in a terminal (the agent's own commands)", terminalGlyph, onClick = actions.manageSetup)
                GlyphButton("Read again", againGlyph, onClick = actions.readSetupAgain)
              }
            }) { SetupBody(facts.threadId.orEmpty(), setup, actions) }
          }
          BlockId.USAGE -> facts.usage?.let { usage ->
            BlockView(block, first, last, 8.dp, null, toggle, right = {
              usage.command?.let { command -> Tooltip(tooltip = { Text("Sends the agent's own command $command into the thread") }) { LinkText("Account limits", small = true, onClick = actions.askUsage) } }
            }) { UsageBody(usage) }
          }
          BlockId.SNAPSHOTS -> facts.snapshots?.let { snapshots -> BlockView(block, first, last, 6.dp, snapshots.rows.size.toString(), toggle) { SnapshotsBody(snapshots, actions) } }
          BlockId.THREAD -> BlockView(block, first, last, 8.dp, null, toggle) { Facts(facts.thread) { if (it == "label") actions.pickLabel() } }
          BlockId.PROJECT -> facts.project?.let { project ->
            BlockView(block, first, last, 8.dp, null, toggle, right = {
              Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                GlyphButton("Open a terminal in the project", terminalGlyph, onClick = actions.projectTerminal)
                GlyphButton("Rescan repositories", againGlyph, onClick = actions.rescan)
              }
            }) { ProjectBody(project) }
          }
          BlockId.COMMANDS -> facts.project?.let { project ->
            BlockView(block, first, last, 6.dp, null, toggle, right = { if (project.canEdit) LinkText("Edit…", small = true, onClick = actions.setUpCommands) }) {
              project.problem?.let { Text(it, color = shadeColor(J3Palette.red)) }
              if (project.commands.isEmpty() && project.problem == null) Text(NO_COMMANDS, color = dim())
              for (row in project.commands) Command(row, "Run in the project folder", { actions.runCommand(row) }, { actions.stopCommand(row) })
            }
          }
          BlockId.PROJECTS -> BlockView(block, first, last, 6.dp, facts.projects.size.toString(), toggle) {
            for (row in facts.projects) {
              Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).clickable { actions.pickProject(row.path) }.padding(horizontal = 8.dp, vertical = 4.dp),
                  horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).background(shadeColor(J3Palette.projects[row.dot]), CircleShape))
                Text(row.name, color = words(), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text(listOf(row.threads, row.threadsDim).filter { it.isNotEmpty() }.joinToString(" "), color = dim(), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 200.dp))
              }
            }
          }
          BlockId.SPACE -> facts.space?.let { space -> SpaceBlock(block, first, last, space, toggle, actions) }
          BlockId.NEEDS_YOU -> {}
        }
      }
      if (blocks.isEmpty() && facts.footer == null) Text("Open a thread to see where it works.", color = dim(), modifier = Modifier.padding(14.dp))
    }
    facts.footer?.let { Text(it, color = quiet(), fontSize = 12.sp, modifier = Modifier.padding(14.dp)) }
  }
}
