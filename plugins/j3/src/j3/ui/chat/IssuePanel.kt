package j3.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import j3.permissions.PermissionMode
import j3.talk.GitHubBoardOption
import j3.talk.IssueAct
import j3.talk.IssueCardAction
import j3.talk.IssueChangeRecord
import j3.talk.IssueChangeStatus
import j3.talk.issueWord
import j3.ui.kit.AgentBadge
import j3.ui.kit.BadgeSize
import j3.ui.kit.ButtonKind
import j3.ui.kit.ChatPanelSize
import j3.ui.kit.IconButton
import j3.ui.kit.IconButtonSize
import j3.ui.kit.Kit
import j3.ui.kit.KitButton
import j3.ui.kit.KitCheckbox
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSpace.dp as S
import j3.ui.kit.kitFocusRing
import j3.ui.kit.kitPress
import j3.ui.kit.partShown
import j3.ui.kit.rememberRowShown
import kotlinx.coroutines.launch

/*
 * A change on GitHub before it is made (#92; board FluentTools, F5), the question which board belongs to the project (F6), and the lines of what
 * came of them. The user presses; no key of the message box does.
 */

private val ISSUE_ICON = listOf("M8 2.5a5.5 5.5 0 1 0 0 11a5.5 5.5 0 1 0 0-11z", "M8 7.2a0.8 0.8 0 1 0 0 1.6a0.8 0.8 0 1 0 0-1.6z")
private val COPY_ICON = listOf("M5.5 5.5h7v7h-7z", "M3.5 10.5v-7h7")
private val ARROW_ICON = listOf("M3 8h10", "M9.5 4.5L13 8l-3.5 3.5")

/** The room of the names of the rows, and where the facts of a board go under its name. */
private const val NAMES = 64
private const val FACTS_BESIDE = 420

/** How high the rows and the text of a card may be in a tab that is [tab] high; what does not fit scrolls. */
internal fun issueRoom(tab: Dp): Dp = (tab - ChatPanelSize.issueRest).coerceIn(ChatPanelSize.issueLeast, ChatPanelSize.issueText)

/**
 * The card of [issue], or the question for the board [ask]; nothing for neither, and while [blocked]: a request that holds the turn stands before it.
 * [press] ends when GitHub answered. A second press meanwhile does nothing.
 */
@Composable
internal fun IssuePanel(
  issue: IssueChangeRecord?, ask: BoardPickerCardState?, agentId: String, agentName: String, mode: PermissionMode, answerable: Boolean, blocked: Boolean, room: Dp,
  press: suspend (id: String, IssueCardAction) -> Unit, pick: suspend (GitHubBoardOption?) -> Unit, later: suspend () -> Unit, look: suspend () -> Unit,
) {
  if (issue != null) key(issue.id, issue.attempts) { IssueOf(issue, agentId, agentName, mode, answerable, blocked, room, press) }
  else if (ask != null && !blocked) BoardOf(ask, answerable, pick, later, look)
}

@Composable
private fun IssueOf(
  issue: IssueChangeRecord, agentId: String, agentName: String, mode: PermissionMode, answerable: Boolean, blocked: Boolean, room: Dp, press: suspend (id: String, IssueCardAction) -> Unit,
) {
  // Kept while another card stands before this one.
  var always by remember { mutableStateOf(false) }
  // The first press counts, whichever button it was.
  var pressed by remember { mutableStateOf<IssueCardAction?>(null) }
  val scope = rememberCoroutineScope()
  if (blocked) return
  fun act(action: IssueCardAction) {
    if (pressed != null || !answerable) return
    pressed = action
    scope.launch {
      try { press(issue.id, action) }
      finally { pressed = null }
    }
  }
  IssueCard(
    IssueChangeCardState(issue, mode, always, (pressed != null && pressed != IssueCardAction.CANCEL) || issue.underway || issue.status == IssueChangeStatus.SENDING), issue.agentId ?: agentId, issue.agentName ?: agentName, answerable && pressed == null, room, onAlways = { always = it },
    onConfirm = { act(if (always) IssueCardAction.DONT_ASK_AGAIN else IssueCardAction.CONFIRM) }, onCancel = { act(IssueCardAction.CANCEL) },
  )
}

/** The frame of both cards. [said]: how a screen reader names it, once when it comes. It takes no focus. */
@Composable
private fun GitHubCard(said: String, content: @Composable ColumnScope.() -> Unit) {
  Column(
    Modifier.fillMaxWidth().border(KitSpace.stroke, Kit.colors.border, RoundedCornerShape(KitRadius.dp.card))
      .semantics { isTraversalGroup = true; liveRegion = LiveRegionMode.Polite; contentDescription = said }
      .padding(horizontal = S.s4, vertical = S.s3),
    verticalArrangement = Arrangement.spacedBy(S.s2), content = content,
  )
}

private val muted: TextStyle @Composable get() = Kit.type.secondary.copy(color = Kit.colors.inkMuted)
private val ink: TextStyle @Composable get() = Kit.type.body.copy(color = Kit.colors.ink)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun IssueCard(state: IssueChangeCardState, agentId: String, agentName: String, enabled: Boolean, room: Dp, onAlways: (Boolean) -> Unit, onConfirm: () -> Unit, onCancel: () -> Unit) {
  val record = state.record
  GitHubCard("${issueWord("card.said")}. ${state.heading}") {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
      LineIcon(ISSUE_ICON, Kit.colors.inkMuted)
      BasicText(state.heading, Modifier.weight(1f), style = Kit.type.bodyStrong.copy(color = Kit.colors.ink))
      AgentBadge(agentId, agentName, size = BadgeSize.Inline)
      BasicText(agentName, style = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    if (state.posting) {
      state.text?.let { TextBox(it, room, Kit.colors.inkMuted) }
      Row(horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
        KitButton(issueWord("press.posting"), {}, enabled = false)
        BasicText(issueWord("posting.note"), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = muted)
      }
      return@GitHubCard
    }
    // The rows and the whole text scroll together where there is no room; what the user presses stays in sight.
    Column(Modifier.fillMaxWidth().heightIn(max = room).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(S.s2)) {
      Column(verticalArrangement = Arrangement.spacedBy(S.s1)) {
        if (record.act == IssueAct.MOVE) {
          CardRow("card.board") { Said(record.boardTitle?.let(::visible).orEmpty(), record.boardOwner?.let { "· ${visible(it)}" }) }
          CardRow("card.card") { BasicText(state.issueLine.orEmpty(), style = ink) }
          CardRow("card.column") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(S.s2), itemVerticalAlignment = Alignment.CenterVertically) {
              BasicText(visible(state.fromColumn), style = ink)
              LineIcon(ARROW_ICON, Kit.colors.inkMuted)
              BasicText(visible(record.toColumn.orEmpty()), style = Kit.type.bodyStrong.copy(color = Kit.colors.ink))
            }
          }
        }
        else {
          CardRow("card.where") { Said(record.repo, "· ${state.visibility}") }
          state.issueLine?.let { CardRow("card.issue") { BasicText(it, style = ink) } }
          state.titleLine?.let { CardRow("card.title") { BasicText(visible(it), style = ink) } }
          if (record.labels.isNotEmpty()) CardRow("card.label") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(S.s1), verticalArrangement = Arrangement.spacedBy(S.s1)) { for (label in record.labels) LabelChip(visible(label)) }
          }
        }
      }
      state.diff?.let { DiffBox(it) } ?: state.text?.let { TextBox(it, null, Kit.colors.ink) }
      for (note in state.mentionNotes + listOfNotNull(state.duplicateLine, state.labelsNote)) BasicText(note, style = Kit.type.secondary.copy(color = Kit.colors.warning))
    }
    BasicText(state.modeLine, style = muted)
    Column {
      KitCheckbox(issueWord("grant"), state.dontAskAgain, onAlways, enabled = enabled)
      BasicText(state.scopeLine, Modifier.padding(start = S.s6), style = muted)
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(S.s2), verticalArrangement = Arrangement.spacedBy(S.s1)) {
      KitButton(state.primaryLabel, onConfirm, kind = ButtonKind.Primary, enabled = enabled)
      KitButton(issueWord("press.cancel"), onCancel, enabled = enabled)
    }
  }
}

/** A row of a card: the name for [key], and what it is. */
@Composable
private fun CardRow(key: String, value: @Composable () -> Unit) = Row(horizontalArrangement = Arrangement.spacedBy(S.s0_5)) {
  BasicText(issueWord(key), Modifier.width(NAMES.dp), style = muted)
  Box(Modifier.weight(1f)) { value() }
}

@Composable
private fun Said(text: String, dim: String?) {
  val quiet = Kit.colors.inkMuted
  BasicText(buildAnnotatedString {
    append(text)
    if (dim != null) withStyle(SpanStyle(color = quiet, fontSize = Kit.type.secondary.fontSize)) { append(" $dim") }
  }, style = ink)
}

@Composable
private fun LabelChip(text: String) = BasicText(
  text, Modifier.background(Kit.colors.surfaceControl, RoundedCornerShape(KitRadius.dp.control)).padding(horizontal = S.s2, vertical = S.s0_5), style = Kit.type.secondary.copy(color = Kit.colors.ink),
)

private val boxShape = RoundedCornerShape(KitRadius.dp.control)

/** The whole text as it goes: it is not read as Markdown, so that nothing of it is hidden. */
@Composable
private fun TextBox(text: String, room: Dp?, color: Color) = Box(Modifier.fillMaxWidth().background(Kit.colors.surfaceSunken, boxShape).border(KitSpace.stroke, Kit.colors.border, boxShape).clip(boxShape)) {
  SelectionContainer {
    BasicText(remember(text) { visible(text, tabs = true) }, Modifier.fillMaxWidth().then(if (room == null) Modifier else Modifier.heightIn(max = room).verticalScroll(rememberScrollState())).padding(horizontal = S.s3, vertical = S.s2), style = Kit.type.body.copy(color = color))
  }
}

/** The lines of an edit that change, each with its sign. */
@Composable
private fun DiffBox(lines: List<IssueDiffLine>) = Column(
  Modifier.fillMaxWidth().background(Kit.colors.surfaceSunken, boxShape).border(KitSpace.stroke, Kit.colors.border, boxShape).clip(boxShape).padding(vertical = S.s0_5),
) {
  for (line in lines) BasicText(
    (if (line.sign == '-') "−" else line.sign.toString()) + " " + visible(line.text, tabs = true),
    Modifier.fillMaxWidth().background(Kit.colors.diffAdded?.takeIf { line.sign == '+' } ?: Color.Transparent).padding(horizontal = S.s3),
    style = Kit.type.code.copy(color = if (line.sign == '-') Kit.colors.danger else Kit.colors.ink),
  )
}

// The board of the project.

@Composable
private fun BoardOf(ask: BoardPickerCardState, answerable: Boolean, pick: suspend (GitHubBoardOption?) -> Unit, later: suspend () -> Unit, look: suspend () -> Unit) {
  var busy by remember { mutableStateOf(false) }
  val scope = rememberCoroutineScope()
  fun act(work: suspend () -> Unit) {
    if (busy || !answerable) return
    busy = true
    scope.launch {
      try { work() }
      finally { busy = false }
    }
  }
  BoardCard(ask, answerable && !busy, onPick = { act { pick(it) } }, onLater = { act(later) }, onLook = { act(look) }, onTerminal = { j3.settings.ghInTerminal("auth", "refresh", "-s", "project") })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BoardCard(state: BoardPickerCardState, enabled: Boolean, onPick: (GitHubBoardOption?) -> Unit, onLater: () -> Unit, onLook: () -> Unit, onTerminal: () -> Unit) = GitHubCard(state.heading) {
  BasicText(state.heading, style = Kit.type.bodyStrong.copy(color = Kit.colors.ink))
  val command = state.scopeCommand
  BasicText(state.subtitle, style = if (command != null) ink else muted)
  if (command != null) Row(Modifier.fillMaxWidth().background(Kit.colors.surfaceSunken, boxShape).padding(horizontal = S.s2, vertical = S.s0_5), verticalAlignment = Alignment.CenterVertically) {
    SelectionContainer(Modifier.weight(1f)) { BasicText(command, style = Kit.type.code.copy(color = Kit.colors.ink)) }
    IconButton(COPY_ICON, issueWord("board.copy"), { copyToClipboard(command) }, size = IconButtonSize.Row)
  }
  state.ask.problem?.let { BasicText(it, style = Kit.type.body.copy(color = Kit.colors.warning)) }
  if (command == null) Column(Modifier.fillMaxWidth().heightIn(max = ChatPanelSize.choicesHeight).verticalScroll(rememberScrollState())) {
    for (board in state.ask.boards) key(board.id) { BoardRow(visible(board.title), state.facts(board), enabled && board.hasStatusField) { onPick(board) } }
    if (state.ask.boards.isNotEmpty()) Box(Modifier.fillMaxWidth().padding(vertical = S.s2).height(KitSpace.stroke).background(Kit.colors.border))
    BoardRow(issueWord("board.none"), null, enabled) { onPick(null) }
  }
  FlowRow(horizontalArrangement = Arrangement.spacedBy(S.s2), verticalArrangement = Arrangement.spacedBy(S.s1)) {
    if (command != null) KitButton(issueWord("board.terminal"), onTerminal, enabled = enabled)
    if (command != null || state.ask.problem != null) KitButton(issueWord("board.look"), onLook, enabled = enabled)
    KitButton(issueWord("board.later"), onLater, enabled = enabled)
  }
}

/** A board that can be picked, with its [facts] at the right, or under its name where there is no room. */
@Composable
private fun BoardRow(name: String, facts: String?, enabled: Boolean, onPick: () -> Unit) {
  val state = rememberRowShown()
  val shown = state.partShown()
  Box(
    Modifier.fillMaxWidth().heightIn(min = Kit.size.row1.dp).kitFocusRing(shown.ring, boxShape).clip(boxShape).background(if (enabled && shown.hovered) Kit.colors.surfaceControl else Color.Transparent, boxShape)
      .kitPress(state, listOfNotNull(name, facts).joinToString(", "), Role.Button, enabled, onClick = onPick).padding(start = S.s8, end = S.s2, top = S.s1, bottom = S.s1),
    contentAlignment = Alignment.CenterStart,
  ) {
    val words: @Composable (Modifier) -> Unit = { BasicText(name, it, style = Kit.type.body.copy(color = if (enabled) Kit.colors.ink else Kit.colors.inkSubtle)) }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
      if (facts == null) words(Modifier)
      else if (maxWidth >= FACTS_BESIDE.dp) Row(horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
        words(Modifier.weight(1f))
        BasicText(facts, style = muted, maxLines = 1)
      }
      else Column {
        words(Modifier)
        BasicText(facts, style = muted)
      }
    }
  }
}

// What came of it.

/** The line of a change that ended, with what can still be done. */
@Composable
internal fun IssueEndLine(state: IssueEndState, press: suspend (id: String, IssueCardAction) -> Unit) {
  val scope = rememberCoroutineScope()
  var busy by remember { mutableStateOf(false) }
  GitHubLine(
    when (state.record.status) {
      IssueChangeStatus.SUCCEEDED -> GitHubMark.GOOD
      IssueChangeStatus.CANCELLED -> GitHubMark.QUIET
      IssueChangeStatus.NOT_KNOWN -> GitHubMark.WARN
      else -> GitHubMark.BAD
    },
    state.words,
    state.link?.let { issueWord(when (it) { IssueLink.OPEN -> "link.open"; IssueLink.AGAIN -> "link.again"; IssueLink.SIGN_IN -> "link.signIn"; IssueLink.PICK_BOARD -> "link.pick" }) },
  ) {
    when (state.link) {
      IssueLink.OPEN -> state.url?.let { com.intellij.ide.BrowserUtil.browse(it) }
      IssueLink.SIGN_IN -> j3.settings.ghInTerminal("auth", "login")
      IssueLink.AGAIN -> if (!busy) {
        busy = true
        scope.launch {
          try { press(state.record.id, IssueCardAction.TRY_AGAIN) }
          finally { busy = false }
        }
      }
      else -> {}
    }
  }
}

/** `Not moved. shop has no board.` */
@Composable
internal fun NoBoardLine(words: String, look: suspend () -> Unit) {
  val scope = rememberCoroutineScope()
  GitHubLine(GitHubMark.QUIET, words, issueWord("link.pick")) { scope.launch { look() } }
}
