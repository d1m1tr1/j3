package j3.ui.details

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import j3.actions.EvidenceState
import j3.artifacts.quiet
import j3.artifacts.turnFact
import j3.setup.SetupFile
import j3.setup.SetupGroup
import j3.setup.SetupGroupView
import j3.threads.DocState
import j3.ui.RowFact
import j3.ui.chat.LineIcon
import j3.ui.kit.ButtonKind
import j3.ui.kit.FOCUS_OFFSET_BUTTON
import j3.ui.kit.FactLine
import j3.ui.kit.FittedPath
import j3.ui.kit.IconButtonSize
import j3.ui.kit.Kit
import j3.ui.kit.KitButton
import j3.ui.kit.KitMode
import j3.ui.kit.KitRadius
import j3.ui.kit.KitRow
import j3.ui.kit.KitSpace.dp as S
import j3.ui.kit.KitSpace.stroke as KitStroke
import j3.ui.kit.KitTooltip
import j3.ui.kit.Meter
import j3.ui.kit.NowCollapsedLine
import j3.ui.kit.NowStep
import j3.ui.kit.SectionLabel
import j3.ui.kit.ShowMore
import j3.ui.kit.iconButtonLook
import j3.ui.kit.kitFocusRing
import j3.ui.kit.kitPress
import j3.ui.kit.partFrame
import j3.ui.kit.partShown
import j3.ui.kit.rememberRowShown
import java.nio.file.Path
import org.jetbrains.jewel.ui.component.Text


/** What the Details window can do. Each is the user's click. */
class DetailsActions(
  val toggle: (BlockId) -> Unit = {},
  /** Per-thread fold lookup and toggle (A15): overrides local/default fold state once the user toggles a group. */
  val groupOpen: ((group: String, defaultOpen: Boolean) -> Boolean)? = null,
  val toggleGroup: ((group: String, defaultOpen: Boolean) -> Unit)? = null,
  /** Answers the request of this card by the choice with this id, as the card showed it: the way the thread's own row answers it. */
  val answer: (NeedsYou, String) -> Unit = { _, _ -> },
  /** Shows the line of the item with this key in the thread. */
  val showInThread: (String) -> Unit = {},
  /** Opens the thread of this id: `Talked to <title>` in Now. */
  val openThread: (String) -> Unit = {},
  val openTerminal: () -> Unit = {},
  /** Opens the swatches of the colour labels for the thread. */
  val pickLabel: () -> Unit = {},
  /** Opens the list of reviewers under the value of the row, whose place in the panel is given. */
  val pickReviewer: (javax.swing.JComponent?, androidx.compose.ui.geometry.Rect?) -> Unit = { _, _ -> },
  /** Starts a review of this thread's changes (`Review now`). */
  val startReview: () -> Unit = {},
  /** Starts a fresh review even when an earlier review ended (`Review again`). */
  val reviewAgain: () -> Unit = {},
  /** Stops the running review thread with this id. */
  val stopReview: (String) -> Unit = {},
  /** Opens sign-in / Settings › Agents for a reviewer that is signed out. */
  val signInReviewer: (String) -> Unit = {},
  /** Opens the Changes panel for Files / Checks. */
  val openChanges: () -> Unit = {},
  /** Sends a waiting message now (`Send now`). */
  val sendQueuedNow: (String) -> Unit = {},
  /** Clears open tasks from earlier turns (`Clear`). */
  val clearEarlierTasks: () -> Unit = {},
  /** Retries a failed turn (`Try again`); null when no retry action is available (link hidden). */
  val retryTurn: (() -> Unit)? = null,
  /** Schedules continuation after a usage limit (`Go on at`), cancels it, or opens agent switcher (`Change agent`); null hides the link. */
  val resumeAfterLimit: (() -> Unit)? = null,
  val cancelContinue: (() -> Unit)? = null,
  val changeAgent: (() -> Unit)? = null,
  /** `Update` or `How to update` after the version of the thread. */
  val versionLink: (FactLink) -> Unit = {},
  /** Opens the page of a wait on GitHub, and stops waiting for it. */
  val openWait: (WaitRow) -> Unit = {},
  val stopWait: (WaitRow) -> Unit = {},
  /** Takes back "Don't ask again" for changes on GitHub. */
  val askAgain: () -> Unit = {},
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
  /** What the groups of live work in Now do (#79). */
  val live: LiveActions = LiveActions(),
)

@Composable
internal fun GlyphButton(
  tip: String, glyph: Glyph, box: Dp = IconButtonSize.Header.px.dp, picture: Dp = Kit.size.icon.dp,
  ink: Color = Kit.colors.inkMuted, off: Boolean = false, onClick: () -> Unit,
) {
  val state = rememberRowShown()
  val shown = state.partShown()
  val look = iconButtonLook(shown.hovered, shown.pressed, !off, false, Kit.colors)
  val shape = RoundedCornerShape(KitRadius.dp.control)
  KitTooltip(tip) {
    Box(
      Modifier.size(box).kitFocusRing(shown.ring, shape, FOCUS_OFFSET_BUTTON).partFrame(look, shape)
        .kitPress(state, tip, Role.Button, !off, onClick),
      contentAlignment = Alignment.Center,
    ) {
      val color = if (!off && !shown.hovered && !shown.pressed) ink else look.ink
      Canvas(Modifier.size(picture)) { glyph(color) }
    }
  }
}

@Composable
internal fun LinkText(text: String, modifier: Modifier = Modifier, small: Boolean = false, enabled: Boolean = true, said: String = text, style: androidx.compose.ui.text.TextStyle = if (small) Kit.type.secondary else Kit.type.body, onClick: () -> Unit) {
  val state = rememberRowShown()
  Text(text, color = if (enabled) Kit.colors.link else Kit.colors.inkMuted, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis,
       modifier = modifier.kitFocusRing(state.partShown().ring, RoundedCornerShape(KitRadius.dp.control)).kitPress(state, said, Role.Button, enabled, onClick))
}

@Composable
private fun Head(block: Block, beside: String?, onToggle: () -> Unit, right: @Composable RowScope.() -> Unit = {}) {
  Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(S.s1)) {
    val workspace = block.id == BlockId.SPACE
    val count = beside?.takeUnless { workspace || block.id == BlockId.SETUP }?.toIntOrNull()
    val name = if (!block.folded && beside != null && count == null) "${block.id.title} · $beside" else block.id.title
    if (workspace) {
      val ink = Kit.colors.inkMuted
      Canvas(Modifier.size(Kit.size.icon.dp)) { stackGlyph(ink) }
    }
    Box(Modifier.weight(1f)) {
      KitTooltip(block.summary.ifEmpty { name }, enabled = block.folded) {
        SectionLabel(name, count = count.takeUnless { block.folded }, expanded = !block.folded, onToggle = onToggle,
                     summary = if (block.folded) block.summary else "",
                     trailing = if (!block.folded) null else ({
                       val measure = androidx.compose.ui.text.rememberTextMeasurer()
                       val style = Kit.type.secondary
                       BoxWithConstraints(Modifier.weight(1f)) {
                         val room = constraints.maxWidth
                         val shown = remember(block.summary, room, style) {
                           summaryThatFits(block.summary, room) { measure.measure(it, style, maxLines = 1, softWrap = false).size.width }
                         }
                         Text(shown, color = Kit.colors.inkMuted, style = style, maxLines = 1, textAlign = TextAlign.End, modifier = Modifier.fillMaxWidth())
                       }
                     }))
      }
    }
    if (workspace || !block.folded) right()
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Facts(rows: List<FactRow>, onLink: (FactLink) -> Unit = {}, onAction: (String, javax.swing.JComponent?, androidx.compose.ui.geometry.Rect?) -> Unit = { _, _, _ -> }) {
  val host = j3.ui.LocalHostPanel.current
  BoxWithConstraints {
    val measure = androidx.compose.ui.text.rememberTextMeasurer()
    val style = Kit.type.secondary
    val labelWidth = j3.ui.kit.FACT_NAME_W.dp
    val stacked = maxWidth < labelWidth * 2 || rows.any {
      measure.measure(it.name, style, softWrap = false).size.width > with(androidx.compose.ui.platform.LocalDensity.current) { (labelWidth - S.s1).roundToPx() }
    }
    Column(verticalArrangement = Arrangement.spacedBy(S.s1)) {
      for (row in rows) {
        FactLine(row.name, stacked) {
          val state = rememberRowShown()
          val action = row.action
          var bounds by remember { androidx.compose.runtime.mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
          val press = if (action == null) Modifier else Modifier
            .onGloballyPositioned { bounds = it.boundsInRoot() }
            .kitFocusRing(state.partShown().ring, RoundedCornerShape(KitRadius.dp.control))
            .kitPress(state, "${row.name}: ${row.value}", Role.Button, true, { onAction(action, host(), bounds) })
          Row(Modifier.fillMaxWidth().then(press), horizontalArrangement = Arrangement.spacedBy(S.s1_5), verticalAlignment = Alignment.CenterVertically) {
            row.agent?.let { j3.ui.kit.AgentBadge(it, row.value, size = j3.ui.kit.BadgeSize.Inline) }
            row.dot?.let { Box(Modifier.size(Kit.size.dot.dp).background(Kit.colors.projects[it], CircleShape)) }
            if (row.icon == STACK_ICON) {
              val ink = Kit.colors.inkMuted
              Canvas(Modifier.size(Kit.size.icon.dp)) { stackGlyph(ink) }
            }
            j3.ui.labelColour(row.label, Kit.mode != KitMode.Light)?.let { Box(Modifier.size(Kit.size.dot.dp).background(it, CircleShape)) }
            val muted = Kit.colors.inkMuted
            val value = buildAnnotatedString {
              append(row.value)
              if (row.dim.isNotEmpty() && !row.arrow) withStyle(SpanStyle(color = muted)) { append(" " + row.dim) }
            }
            if (row.arrow) ArrowValue(row, onLink)
            else when (row.style) {
              FactStyle.PATH -> FittedPath(row.value, Kit.type.code.copy(color = Kit.colors.ink), row.tip ?: row.value)
              FactStyle.MONO -> Text(value, style = Kit.type.code, color = Kit.colors.ink)
              FactStyle.DIM, FactStyle.PLAIN -> row.link.let { link ->
                val ink = if (row.style == FactStyle.DIM) muted else Kit.colors.ink
                if (link == null) Text(value, style = Kit.type.body, color = ink)
                else FlowRow(horizontalArrangement = Arrangement.spacedBy(S.s1)) {
                  Text(value, style = Kit.type.body, color = ink)
                  KitTooltip(link.tip.orEmpty(), enabled = link.tip != null) {
                    LinkText(link.label, enabled = link.enabled, said = listOfNotNull(link.label, link.tip).joinToString(". ")) { onLink(link) }
                  }
                }
              }
            }
          }
        }
      }
    }
  }
}

/** The value of a row whose click opens a list: the value, a small arrow, and what stands after them (board `ThreadReviewer`, R1 and R4). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ArrowValue(row: FactRow, onLink: (FactLink) -> Unit) = FlowRow(horizontalArrangement = Arrangement.spacedBy(S.s1_5), itemVerticalAlignment = Alignment.CenterVertically) {
  val muted = Kit.colors.inkMuted
  Text(row.value, style = Kit.type.body, color = if (row.style == FactStyle.DIM) muted else Kit.colors.ink)
  j3.ui.kit.FoldChevron(open = true, color = muted, modifier = Modifier.size(j3.ui.kit.TRIGGER_CHEVRON.dp))
  if (row.dim.isNotEmpty()) Text(row.dim, style = Kit.type.secondary, color = if (row.warns) Kit.colors.warning else muted)
  row.link?.let { link -> LinkText(link.label, enabled = link.enabled, said = listOfNotNull(link.label, link.tip).joinToString(". ")) { onLink(link) } }
}

/** The command name and preview share the space after Run or Stop. */
@Composable
private fun Command(row: CommandRow, runTip: String, onRun: () -> Unit, onStop: () -> Unit) {
  val running = row.terminal != null
  val ground = if (running) Kit.colors.surfaceControl else Color.Transparent
  BoxWithConstraints(Modifier.fillMaxWidth().background(ground, RoundedCornerShape(KitRadius.dp.control))) {
    val limit = maxWidth / 3
    Row(Modifier.fillMaxWidth().height(Kit.size.row1.dp), horizontalArrangement = Arrangement.spacedBy(S.s1_5),
        verticalAlignment = Alignment.CenterVertically) {
      if (running) GlyphButton("Stop: close its terminal", stopSquare, box = IconButtonSize.Row.px.dp, ink = Kit.colors.danger, onClick = onStop)
      else GlyphButton(runTip, runTriangle, box = IconButtonSize.Row.px.dp, ink = Kit.colors.success, onClick = onRun)
      Text(row.name, style = Kit.type.body, color = Kit.colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = limit))
      Box(Modifier.weight(1f)) {
        KitTooltip(row.command) {
          Text(row.command, color = Kit.colors.inkMuted, style = Kit.type.code, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NeedsYouCard(card: NeedsYou, actions: DetailsActions) {
  Column(Modifier.fillMaxWidth()
    .background(Kit.colors.surfaceSunken, RoundedCornerShape(KitRadius.dp.card)).padding(S.s3),
    verticalArrangement = Arrangement.spacedBy(S.s2)) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(S.s1), verticalArrangement = Arrangement.spacedBy(S.s1)) {
      Text(card.lead, color = Kit.colors.ink, style = Kit.type.body, modifier = Modifier.align(Alignment.CenterVertically))
      card.code?.let {
        Text(it, color = Kit.colors.ink, style = Kit.type.code, maxLines = codeLines(card), overflow = TextOverflow.Ellipsis,
             modifier = Modifier.background(Kit.colors.surfaceIsland, RoundedCornerShape(KitRadius.dp.control)).padding(S.s1))
      }
      if (card.tail.isNotEmpty()) Text(card.tail, color = Kit.colors.ink, style = Kit.type.body, modifier = Modifier.align(Alignment.CenterVertically))
    }
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(S.s2), verticalArrangement = Arrangement.spacedBy(S.s1_5)) {
      card.allowId?.let { id ->
        KitTooltip("Allow this once. The thread's own row gives the other answers.") {
          KitButton("Allow once", { actions.answer(card, id) }, kind = ButtonKind.Primary)
        }
      }
      card.denyId?.let { id -> KitButton("Deny", { actions.answer(card, id) }) }
      LinkText("Show in thread", Modifier.align(Alignment.CenterVertically).padding(S.s1)) { actions.showInThread(card.key) }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NowBody(now: Now, actions: DetailsActions) {
  now.waiting?.let { WaitingLineText(it, Modifier.padding(horizontal = S.s2)) }
  now.progress?.let { progress ->
    Column(verticalArrangement = Arrangement.spacedBy(S.s1_5)) {
      Text(progress.line, style = Kit.type.body, color = Kit.colors.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
      Meter(progress.percent / 100f, progress.line)
    }
  }
  val evidence = evidenceShown(now.evidence)
  if (now.rows.isNotEmpty() || evidence.isNotEmpty()) {
    // Board `Panels`, 2 and 3: the rows one under another, then the count and the results at the left edge of the names.
    Column {
      // By its key: a step keeps its ring and its settle when another one comes before it.
      for (row in now.rows) androidx.compose.runtime.key(row.key) { AgentRowView(row, actions) }
      if (now.earlier.isNotEmpty()) NowCollapsedLine(now.earlier)
      if (evidence.isNotEmpty()) EvidenceRows(evidence, Modifier.padding(start = NAMES_EDGE, top = S.s1_5, end = S.s2))
    }
  }
  if (now.skills.isNotEmpty()) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(S.s1_5), verticalArrangement = Arrangement.spacedBy(S.s1)) {
      Text(now.skillsCaption, style = Kit.type.secondary, color = Kit.colors.inkMuted, modifier = Modifier.align(Alignment.CenterVertically))
      for (skill in now.skills) {
        Text(skill, color = Kit.colors.inkMuted, style = Kit.type.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis,
             modifier = Modifier.background(Kit.colors.surfaceControl, CircleShape).padding(horizontal = S.s2, vertical = S.s0_5))
      }
    }
  }
  now.talked?.let { talked ->
    Column(Modifier.fillMaxWidth().padding(horizontal = S.s2)) {
      Text(detailsText("activity.related") + " · " + j3.talk.talkedCounts(talked.sent, talked.received),
           style = Kit.type.secondary, color = Kit.colors.inkMuted)
      KitTooltip(talked.title) { LinkText(talked.title) { actions.openThread(talked.thread) } }
    }
  }
}

private val NAMES_EDGE = S.s8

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
  val tone = when (row.tone) {
    Tone.RUNNING -> RowFact.LIVE
    Tone.ASK -> RowFact.ASK
    Tone.FAILED -> RowFact.FAILED
    Tone.QUIET -> RowFact.QUIET
  }
  val findings = row.copy
  KitTooltip(listOf(row.title, row.tail).filter { it.isNotEmpty() }.joinToString(" · ")) {
    NowStep(
      row.title, row.fact, row.tone == Tone.RUNNING, tone = tone, tail = row.tail,
      action = if (findings == null) null else ({ RowButton("Copy findings", copyGlyph) { actions.copyText(findings) } }),
      onClick = { actions.showInThread(row.key) },
    )
  }
}

@Composable
private fun DetailRow(
  icon: List<String>, name: String, fact: String, tip: String?, tail: String = "", strong: Boolean = true,
  actions: (@Composable RowScope.() -> Unit)? = null, onMenu: (() -> Unit)? = null, onClick: (() -> Unit)?,
) {
  KitTooltip(tip.orEmpty(), enabled = !tip.isNullOrBlank()) {
    KitRow(AnnotatedString(name), lead = { LineIcon(icon, Kit.colors.inkMuted) }, tail = AnnotatedString(tail),
           fact = fact, strong = strong, keepName = true, actions = actions, onMenu = onMenu, onClick = onClick)
  }
}

/** A button in a kit row, in place of its fact. It is lighter under the pointer itself, whatever the row is. */
@Composable
private fun RowButton(tip: String, glyph: Glyph, onClick: () -> Unit) {
  CompositionLocalProvider(j3.ui.LocalShown provides null) { GlyphButton(tip, glyph, box = IconButtonSize.Row.px.dp, onClick = onClick) }
}

/** A line under kit rows. It starts at the left edge of their names (board `Panels`: `60 earlier are in the thread`, `Show 4 more`). */
@Composable
private fun UnderRows(content: @Composable RowScope.() -> Unit) {
  Row(Modifier.fillMaxWidth().height(Kit.size.row1.dp).padding(start = NAMES_EDGE, end = S.s2), verticalAlignment = Alignment.CenterVertically, content = content)
}

/**
 * What the thread does or waits for, as the board `Waiting` draws it: the words, amber when the wait is for the
 * user, a command or a name in the letters of code at 12, and the time and the rest dim.
 */
@Composable
internal fun WaitingLineText(line: j3.ui.WaitingLine, modifier: Modifier = Modifier) {
  // The command gives way in a narrow window; the time after it stays whole.
  Row(modifier, verticalAlignment = Alignment.CenterVertically) {
    Text(line.lead, style = Kit.type.body, color = if (line.forUser) Kit.colors.warning else Kit.colors.ink, maxLines = 1, softWrap = false)
    if (line.code.isNotEmpty()) Text(line.code, color = Kit.colors.ink, style = Kit.type.code, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
    Text(line.dim, style = Kit.type.body, color = Kit.colors.inkMuted, maxLines = 1, softWrap = false)
  }
}

/**
 * The last result of each kind of declared command, as board `Panels` draws it: the kind in a column of 44, the
 * result in its colour, the time and the turn quiet at 12 after it, the rows 4 apart.
 */
@Composable
internal fun EvidenceRows(rows: List<j3.actions.EvidenceRow>, modifier: Modifier = Modifier) {
  Column(modifier, verticalArrangement = Arrangement.spacedBy(S.s1)) {
    for (row in rows) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Text(row.kind.label, style = Kit.type.body, color = Kit.colors.inkMuted, maxLines = 1, softWrap = false, modifier = Modifier.widthIn(min = S.s8 + S.s3))
        val tint = when (row.evidence?.state) {
          EvidenceState.ENDED -> Kit.colors.success
          EvidenceState.FAILED -> Kit.colors.danger
          EvidenceState.RUNNING -> Kit.colors.warning
          EvidenceState.STOPPED, null -> Kit.colors.inkMuted
        }
        Text(row.result, style = Kit.type.body, color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        if (row.dim.isNotEmpty()) Text(" · ${row.dim}", color = Kit.colors.inkMuted, style = Kit.type.secondary, maxLines = 1, softWrap = false)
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
  DetailRow(j3.ui.windows.artifactIcon(j3.artifacts.ArtifactKind.NOTES), "Notes of this thread", fact = row.fact, tip = row.tip, onClick = onOpen)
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
    if (more > 0) ShowMore(more, onExpand)
  }
}

@Composable
internal fun DocumentRowView(row: DocumentRow, actions: DetailsActions) = Pointed(row.path) {
  val there = row.state == DocState.THERE
  val send = actions.sendDocument
  // The two actions of the chat's documents card, for the same document: where it is goes, never what is in it.
  val buttons: (@Composable RowScope.() -> Unit)? = if (send == null) null else ({
    RowButton(j3.ui.chat.SEND_TO_THREAD, sendGlyph) { send(row, false) }
    RowButton(j3.ui.chat.ASK_ANOTHER_THREAD, askGlyph) { send(row, true) }
  })
  val menu = actions.documentMenu?.let { open -> { open(row) } }
  // A document that cannot be opened is still one stop of the keys: a press opens its menu, with Open not enabled.
  DetailRow(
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
    for (row in artifacts.newest.take(3)) ArtifactRowView(row, actions)
    UnderRows { LinkText(ALL_ARTIFACTS, small = true, onClick = actions.allArtifacts) }
  }
}

@Composable
internal fun ArtifactRowView(row: j3.artifacts.ArtifactRow, actions: DetailsActions) {
  DetailRow(
    j3.ui.windows.artifactIcon(row.kind), row.title, tail = row.detail, fact = row.turnFact(), strong = !row.quiet(), tip = row.path,
    onClick = if (row.dim) null else ({ actions.openArtifact(row) }),
  )
}

@Composable
private fun ThreadNotes(notes: NotesRow, actions: DetailsActions) {
  var open by remember { mutableStateOf(false) }
  val title = BlockId.NOTES.title
  val state = rememberRowShown()
  Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    if (notes.openItems.isNotEmpty()) {
      GlyphButton(detailsText(if (open) "notes.less" else "notes.more"), if (open) chevronDown else chevronRight,
                  box = IconButtonSize.Row.px.dp) { open = !open }
    }
    KitTooltip(notes.tip) {
      BoxWithConstraints(
        Modifier.fillMaxWidth().kitFocusRing(state.partShown().ring, RoundedCornerShape(KitRadius.dp.control))
          .kitPress(state, "$title, ${notes.fact}", Role.Button, true, actions.openNotes).padding(vertical = S.s1),
      ) {
        val measure = androidx.compose.ui.text.rememberTextMeasurer()
        val width = measure.measure(title, Kit.type.bodyStrong).size.width + measure.measure(notes.fact, Kit.type.secondary).size.width
        val stacked = width + with(androidx.compose.ui.platform.LocalDensity.current) { (S.s4 + S.s4).roundToPx() } > constraints.maxWidth
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(S.s1_5)) {
          LineIcon(j3.ui.windows.artifactIcon(j3.artifacts.ArtifactKind.NOTES), Kit.colors.inkMuted)
          Column(Modifier.weight(1f)) {
            Text(title, style = Kit.type.bodyStrong, color = Kit.colors.ink)
            if (stacked) Text(notes.fact, style = Kit.type.secondary, color = Kit.colors.inkMuted)
          }
          if (!stacked) Text(notes.fact, style = Kit.type.secondary, color = Kit.colors.inkMuted)
        }
      }
    }
  }
  if (open && notes.openItems.isNotEmpty()) {
    Column(Modifier.padding(start = S.s4), verticalArrangement = Arrangement.spacedBy(S.s1)) {
      for (item in notes.openItems) Text("• $item", style = Kit.type.body, color = Kit.colors.ink)
      LinkText(detailsText("notes.read"), onClick = actions.openNotes)
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SetupBody(threadId: String, setup: Setup, actions: DetailsActions) {
  // What the user opened, closed or asked more of, for this thread.
  var toggled by remember(threadId) { mutableStateOf<Map<SetupGroup, Boolean>>(emptyMap()) }
  var expanded by remember(threadId) { mutableStateOf<Set<SetupGroup>>(emptySet()) }
  // The files that were not where their rows said, until the setup is read again.
  var moved by remember(threadId, setup.groups) { mutableStateOf<Set<Path>>(emptySet()) }
  if (setup.missing.isNotEmpty()) {
    val shape = RoundedCornerShape(KitRadius.dp.card)
    Column(Modifier.fillMaxWidth().background(Kit.colors.surfaceSunken, shape).border(KitStroke, Kit.colors.border, shape).padding(horizontal = S.s3, vertical = S.s2),
           verticalArrangement = Arrangement.spacedBy(S.s1_5)) {
      Text(missingLine(setup.missing.size), style = Kit.type.body, color = Kit.colors.ink)
      Text(setup.missing.joinToString(" · "), color = Kit.colors.inkMuted, style = Kit.type.code)
      FlowRow(horizontalArrangement = Arrangement.spacedBy(S.s3)) {
        LinkText("Copy now") { actions.copySetupFiles(setup.missing) }
        LinkText("Always for this project") { actions.alwaysCopySetupFiles(setup.missing) }
      }
    }
  }
  for (group in setup.groups) {
    val closed = toggled[group.group] ?: groupClosedAtFirst(group.group)
    Column(verticalArrangement = Arrangement.spacedBy(S.s0_5)) {
      val note = when (group.group) {
        SetupGroup.SKILLS -> group.rows.count { skillUsed(it, setup.used) }.takeIf { it > 0 }?.let { "${setup.skillsCaption} · $it" }
        SetupGroup.COMMANDS -> detailsText("setup.commands")
        else -> null
      }
      SectionLabel(group.title, count = group.count, expanded = !closed, summary = note.orEmpty(), onToggle = { toggled = toggled + (group.group to !closed) }) {
        if (note != null) Text(note, color = Kit.colors.inkMuted, style = Kit.type.secondary, textAlign = TextAlign.End,
                               maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
      }
      if (!closed) GroupRows(group, setup, group.group in expanded, moved, { expanded = expanded + group.group }, { moved = moved + it }, actions)
    }
  }
}

@Composable
private fun GroupRows(group: SetupGroupView, setup: Setup, expanded: Boolean, moved: Set<Path>, onMore: () -> Unit, onMoved: (Path) -> Unit, actions: DetailsActions) {
  // The skills the thread used stand first: their mark is in sight before `Show N more`.
  val (rows, more) = shownRows(if (group.group == SetupGroup.SKILLS) usedFirst(group.rows, setup.used) else group.rows, expanded)
  for ((index, row) in rows.withIndex()) {
    val gone = row.file != null && row.file in moved
    val file = row.file?.takeIf { !gone }
    val source = if (gone) "moved" else sourceShown(group.group, row.source)
    val name = setupName(group.group, row.name, index)
    val detail = setupDetail(group.group, row.detail)
    val open = if (file == null) Modifier else Modifier.clip(RoundedCornerShape(KitRadius.dp.control)).clickable {
      actions.openSetupFile(SetupFile(group.group, file, group.roots)) { onMoved(file) }
    }
    KitTooltip(listOf(name, source, detail).filter { it.isNotBlank() }.joinToString("\n")) {
      Column(Modifier.fillMaxWidth().padding(start = S.s3, top = S.s1, bottom = S.s1)) {
        Row(horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
          Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
            Text(name, style = Kit.type.body, color = if (file != null) Kit.colors.link else Kit.colors.ink,
                 maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false).then(open))
            if (group.group == SetupGroup.SKILLS && skillUsed(row, setup.used)) {
              KitTooltip(setup.skillsCaption) { Box(Modifier.size(Kit.size.dot.dp).background(Kit.colors.success, CircleShape)) }
            }
          }
          if (source.isNotEmpty()) {
            Text(source, color = Kit.colors.inkMuted, style = Kit.type.secondary, maxLines = 2, textAlign = TextAlign.End,
                 overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth(0.38f))
          }
        }
        if (detail.isNotEmpty()) {
          Text(detail, color = Kit.colors.inkMuted, style = Kit.type.body, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
      }
    }
  }
  if (more > 0) ShowMore(more, onMore, Modifier.padding(start = S.s4))
  group.note?.let { Text("Names only. $it", color = Kit.colors.inkMuted, style = Kit.type.secondary, modifier = Modifier.padding(start = S.s4, top = S.s0_5, bottom = S.s0_5)) }
}

@Composable
private fun UsageBody(usage: UsageFacts) {
  if (usage.percent != null) {
    Column(verticalArrangement = Arrangement.spacedBy(S.s1)) {
      Row(horizontalArrangement = Arrangement.spacedBy(S.s2)) {
        Text("Context", style = Kit.type.body, color = Kit.colors.inkMuted, maxLines = 1, softWrap = false)
        Spacer(Modifier.weight(1f))
        val dimmed = Kit.colors.inkMuted
        Text(buildAnnotatedString {
          append(usage.used.orEmpty())
          withStyle(SpanStyle(color = dimmed)) { append(" " + usage.size.orEmpty()) }
        }, style = Kit.type.body, color = Kit.colors.ink, maxLines = 1, softWrap = false)
      }
      val fill = when (j3.usage.meterLevel(usage.percent)) {
        j3.usage.MeterLevel.NORMAL -> Kit.colors.accent
        j3.usage.MeterLevel.HIGH -> Kit.colors.warning
        j3.usage.MeterLevel.FULL -> Kit.colors.danger
      }
      Meter(usage.percent / 100f, "Context ${usage.percent}%", fill = fill)
    }
  }
  if (usage.grid.isNotEmpty()) Facts(usage.grid)
  for (line in usage.lines) Text(line, style = Kit.type.body, color = Kit.colors.ink)
  if (usage.percent == null && usage.lines.isEmpty() && usage.grid.isEmpty()) Text("Reported by the agent once it has answered a message.", style = Kit.type.body, color = Kit.colors.inkMuted)
}

@Composable
private fun SnapshotsBody(snapshots: Snapshots, actions: DetailsActions) {
  Column(verticalArrangement = Arrangement.spacedBy(S.s0_5)) {
    for (row in snapshots.rows) {
      val compare = if (snapshots.whyNotCompare == null) Modifier.clickable { actions.compareSnapshot(row.index) } else Modifier
      Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(KitRadius.dp.control)).then(compare).padding(start = S.s2, top = S.s1, end = S.s1, bottom = S.s1),
          horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
        if (row.turn.isNotEmpty()) Text(row.turn, style = Kit.type.body, color = Kit.colors.inkMuted, maxLines = 1, softWrap = false, modifier = Modifier.widthIn(min = S.s8 + S.s3))
        Box(Modifier.weight(1f)) {
          KitTooltip(snapshots.whyNotCompare?.let { "Compare with now. $it" } ?: "Compare with now") {
            Text(row.what, style = Kit.type.body, color = Kit.colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
          }
        }
        Text(row.age, color = Kit.colors.inkMuted, style = Kit.type.secondary, maxLines = 1, softWrap = false)
        GlyphButton(snapshots.whyNotRestore?.let { "Restore the files to this point. $it" } ?: "Restore the files to this point", restoreGlyph, box = IconButtonSize.Row.px.dp, ink = Kit.colors.inkMuted,
                    off = snapshots.whyNotRestore != null) { actions.restoreSnapshot(row.index) }
      }
    }
    if (snapshots.older > 0) Text("${snapshots.older} older ${if (snapshots.older == 1) "snapshot is" else "snapshots are"} kept and not listed.", color = Kit.colors.inkMuted, style = Kit.type.secondary, modifier = Modifier.padding(start = S.s2))
  }
}

@Composable
private fun ProjectBody(project: ProjectFacts) {
  Facts(listOf(FactRow("Folder", project.folder, style = FactStyle.PATH), FactRow("Threads", project.threads, project.threadsDim)))
  if (project.repos.isNotEmpty()) {
    Column(verticalArrangement = Arrangement.spacedBy(S.s0_5)) {
      for (repo in project.repos) {
        Row(Modifier.fillMaxWidth().padding(start = if (repo.indent) S.s6 else S.s2, top = S.s1, end = S.s2, bottom = S.s1), horizontalArrangement = Arrangement.spacedBy(S.s2)) {
          Text(repo.name, style = Kit.type.body, color = if (repo.dim) Kit.colors.inkSubtle else Kit.colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
          if (repo.dim) Text(repo.note, color = Kit.colors.inkSubtle, style = Kit.type.secondary, maxLines = 1, softWrap = false)
          else Text(repo.note, color = Kit.colors.inkMuted, style = Kit.type.code, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth(0.45f))
        }
      }
    }
  }
}

@Composable
private fun ProjectRowView(row: ProjectRow, actions: DetailsActions) {
  KitRow(
    AnnotatedString(row.name), keepName = true, selected = row.chosen, onClick = { actions.pickProject(row.path) },
    lead = { Box(Modifier.size(Kit.size.dot.dp).background(Kit.colors.projects[row.dot], CircleShape)) },
    fact = listOf(row.threads, row.threadsDim).filter { it.isNotEmpty() }.joinToString(" "),
  )
}

/** One block: its head, and under it its body while it is open. [first] is the block at the top of the window. */
@Composable
private fun BlockView(block: Block, first: Boolean, last: Boolean, gap: Dp, beside: String?, onToggle: () -> Unit, right: @Composable RowScope.() -> Unit = {}, body: @Composable () -> Unit) {
  Column(Modifier.fillMaxWidth().padding(horizontal = S.s4).padding(top = if (first) S.s1 else 0.dp, bottom = if (last) S.s4 else 0.dp),
         verticalArrangement = Arrangement.spacedBy(gap)) {
    Head(block, beside, onToggle, right)
    if (!block.folded) body()
  }
}

@Composable
private fun ThreadSection(content: @Composable () -> Unit) {
  Column(Modifier.fillMaxWidth().padding(horizontal = S.s3, vertical = S.s2), verticalArrangement = Arrangement.spacedBy(S.s1)) {
    content()
  }
  Spacer(Modifier.fillMaxWidth().height(KitStroke).background(Kit.colors.border))
}

/** Keep the scroll position and the expanded rows with their own thread. */
@Composable
fun DetailsView(facts: DetailsFacts, folded: Set<String>, actions: DetailsActions = DetailsActions()) {
  androidx.compose.runtime.key(facts.threadId) {
    if (facts.threadId != null) DetailsJoinedPanel(facts, folded, actions)
    else DetailsPanel(facts, folded, actions)
  }
}

@Composable
private fun DetailsPanel(facts: DetailsFacts, folded: Set<String>, actions: DetailsActions) {
  val files = remember(facts.documents, facts.artifacts, facts.workspace?.folder) { threadFiles(facts) }
  val blocks = detailsBlocks(facts, folded, files.size)
  Column(Modifier.fillMaxSize().background(Kit.colors.surfaceIsland)) {
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
      for ((at, block) in blocks.withIndex()) {
        val last = at == blocks.lastIndex
        val first = at == 0
        val toggle = { actions.toggle(block.id) }
        when (block.id) {
          BlockId.NEEDS_YOU, BlockId.NOW -> ThreadSection {
            if (block.folded) Head(block, null, toggle)
            else ThreadActivity(facts, actions, toggle.takeIf { facts.needsYou == null })
          }
          BlockId.WORKSPACE -> facts.workspace?.let { space ->
            ThreadSection {
              if (block.folded) Head(block, null, toggle)
              else ThreadProject(space, actions, toggle)
            }
          }
          BlockId.NOTES -> facts.notes?.let { notes -> ThreadSection { ThreadNotes(notes, actions) } }
          BlockId.FILES -> ThreadSection {
            Head(block, block.summary, toggle)
            if (!block.folded) ThreadFilesBody(facts, actions, files)
          }
          BlockId.SETUP -> facts.setup?.let { setup ->
            BlockView(block, first, last, S.s3, setup.agent, toggle, right = {
              Row(horizontalArrangement = Arrangement.spacedBy(S.s0_5)) {
                if (setup.folder != null) GlyphButton("Open the agent's setup folder", folderGlyph, onClick = actions.openSetupFolder)
                if (setup.cli != null) GlyphButton("Manage in a terminal (the agent's own commands)", terminalGlyph, onClick = actions.manageSetup)
                GlyphButton("Read again", againGlyph, onClick = actions.readSetupAgain)
              }
            }) { SetupBody(facts.threadId.orEmpty(), setup, actions) }
          }
          BlockId.USAGE -> facts.usage?.let { usage ->
            BlockView(block, first, last, S.s2, null, toggle, right = {
              usage.command?.let { command -> KitTooltip("Sends the agent's own command $command into the thread") { LinkText("Account limits", small = true, onClick = actions.askUsage) } }
            }) { UsageBody(usage) }
          }
          BlockId.SNAPSHOTS -> facts.snapshots?.let { snapshots -> BlockView(block, first, last, S.s1_5, snapshots.rows.size.toString(), toggle) { SnapshotsBody(snapshots, actions) } }
          BlockId.THREAD -> BlockView(block, first, last, S.s2, null, toggle) { Facts(facts.thread, onLink = { link -> if (link.asksAgain) actions.askAgain() else link.opens?.let(actions.openThread) ?: actions.versionLink(link) }) { action, host, bounds ->
              if (action == "label") actions.pickLabel()
              else if (action == j3.review.REVIEWER_ACTION) actions.pickReviewer(host, bounds)
            } }
          BlockId.PROJECT -> facts.project?.let { project ->
            BlockView(block, first, last, S.s2, null, toggle, right = {
              Row(horizontalArrangement = Arrangement.spacedBy(S.s0_5)) {
                GlyphButton("Open a terminal in the project", terminalGlyph, onClick = actions.projectTerminal)
                GlyphButton("Rescan repositories", againGlyph, onClick = actions.rescan)
              }
            }) { ProjectBody(project) }
          }
          BlockId.COMMANDS -> facts.project?.let { project ->
            BlockView(block, first, last, S.s1_5, null, toggle, right = { if (project.canEdit) LinkText("Edit…", small = true, onClick = actions.setUpCommands) }) {
              project.problem?.let { Text(it, style = Kit.type.body, color = Kit.colors.danger) }
              if (project.commands.isEmpty() && project.problem == null) Text(NO_COMMANDS, style = Kit.type.body, color = Kit.colors.inkMuted)
              for (row in project.commands) Command(row, "Run in the project folder", { actions.runCommand(row) }, { actions.stopCommand(row) })
            }
          }
          BlockId.PROJECTS -> BlockView(block, first, last, S.s1_5, facts.projects.size.toString(), toggle) {
            for (row in facts.projects) ProjectRowView(row, actions)
          }
          BlockId.SPACE -> facts.space?.let { space ->
            BlockView(block, first, last, S.s0_5, space.name, toggle, right = {
              GlyphButton("Add Project…", plusGlyph, onClick = actions.addProject)
              GlyphButton("All Workspaces…", gridGlyph, onClick = actions.allWorkspaces)
            }) {
              for (row in space.rows) ProjectRowView(row, actions)
            }
          }
        }
      }
      if (blocks.isEmpty() && facts.footer == null) Text("Open a thread to see where it works.", style = Kit.type.body, color = Kit.colors.inkMuted, modifier = Modifier.padding(S.s4))
    }
    facts.footer?.let { Text(it, color = Kit.colors.inkSubtle, style = Kit.type.secondary, modifier = Modifier.padding(S.s4)) }
  }
}
