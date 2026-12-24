package j3.ui.chat

import j3.permissions.PermissionMode
import j3.talk.BoardAsk
import j3.talk.GH_BOARD_SCOPE_COMMAND
import j3.talk.GitHubBoardOption
import j3.talk.IssueAct
import j3.talk.IssueChangeRecord
import j3.talk.IssueChangeStatus
import j3.talk.ProjectBoardChoice
import j3.talk.issueQuestion
import j3.talk.issueUrl
import j3.talk.issueWord
import j3.talk.mentionedHandles

/**
 * Pure headless state classes for F5 (issue change card), F6 (project board picker), and `Settings › Git` board row.
 * The UI thread draws strictly from these states with no business logic in Compose.
 */

/** A line of an edit: what stays, goes or comes. */
data class IssueDiffLine(val sign: Char, val text: String)

data class IssueChangeCardState(
  val record: IssueChangeRecord,
  val mode: PermissionMode,
  val dontAskAgain: Boolean = false,
  val posting: Boolean = record.underway || record.status == IssueChangeStatus.SENDING,
) {
  val heading: String get() = issueQuestion(record)

  /** Who can read it. */
  val visibility: String get() = issueWord(if (record.isPublic) "card.public" else "card.private")

  /** `#92 Checkout is slow`; null for a new issue. */
  val issueLine: String? get() = record.number?.let { listOfNotNull("#$it", record.issueTitle?.let(::visible)).joinToString(" ") }

  /** The new title; null when it stays as it is. */
  val titleLine: String? get() = record.title?.takeIf { it != record.issueTitle }

  /** The whole text that goes. For an edit the lines that change stand in its place ([diff]). */
  val text: String? get() = record.bodyShown?.takeIf { it.isNotEmpty() && diff == null }
  val diff: List<IssueDiffLine>? get() = if (record.act == IssueAct.EDIT && record.bodyShown != null && record.oldBody != null) issueDiff(record.oldBody, record.bodyShown) else null
  val mentionNotes: List<String> get() = mentionedHandles(record.title.orEmpty() + "\n" + record.bodyShown.orEmpty()).map { issueWord("card.mention", it) }
  val modeLine: String
    get() = issueWord(when (mode) {
      PermissionMode.AUTO_ACCEPT_EDITS -> "mode.edits"
      PermissionMode.AUTO -> "mode.auto"
      PermissionMode.FULL_ACCESS -> "mode.full"
      else -> "mode.asks"
    })
  val scopeLine: String get() = if (record.boardTitle.isNullOrBlank()) issueWord("grant.noBoard", record.repo) else issueWord("grant.board", record.repo, record.boardTitle)
  val primaryLabel: String get() = issueWord("press.${record.act.name.lowercase()}")
  val duplicateLine: String? get() = if (!record.duplicateWarning) null else record.number?.let { issueWord("same.issue", it) } ?: issueWord("same.new")
  val labelsNote: String? get() = if (record.act == IssueAct.EDIT && record.labelsPresent) issueWord(if (record.labels.isEmpty()) "labels.none" else "labels.all") else null

  /** Where the card of a move stands now. */
  val fromColumn: String get() = record.fromColumn ?: issueWord("card.notOnBoard")

  fun toggleDontAskAgain(): IssueChangeCardState = copy(dontAskAgain = !dontAskAgain)
  fun markPosting(): IssueChangeCardState = copy(posting = true)
}

/** The lines of [old] and [new] with what goes and comes, and one line of what stays around each place. */
internal fun issueDiff(old: String, new: String): List<IssueDiffLine> {
  val a = old.replace("\r\n", "\n").split("\n")
  val b = new.split("\n")
  val all = ArrayList<IssueDiffLine>()
  val changes = try { com.intellij.util.diff.Diff.buildChanges(a.toTypedArray(), b.toTypedArray()) } catch (_: com.intellij.util.diff.FilesTooBigForDiffException) {
    // Too many differences to tell apart: all of the old text goes, and all of the new one comes.
    return a.map { IssueDiffLine('-', it) } + b.map { IssueDiffLine('+', it) }
  }
  var at = 0
  var change = changes
  while (change != null) {
    while (at < change.line0) all += IssueDiffLine(' ', a[at++])
    repeat(change.deleted) { all += IssueDiffLine('-', a[at++]) }
    repeat(change.inserted) { all += IssueDiffLine('+', b[change!!.line1 + it]) }
    change = change.link
  }
  while (at < a.size) all += IssueDiffLine(' ', a[at++])
  return all.filterIndexed { i, line -> line.sign != ' ' || all.getOrNull(i - 1)?.sign?.let { it != ' ' } == true || all.getOrNull(i + 1)?.sign?.let { it != ' ' } == true }
}

/** What can be pressed on the line of a change that ended. */
enum class IssueLink { OPEN, AGAIN, SIGN_IN, PICK_BOARD }

/** The line of the change [record] that ended. [again]: it can still be tried again. */
data class IssueEndState(val record: IssueChangeRecord, val again: Boolean) {
  val words: String get() = visible(record.resultLine.orEmpty())
  val url: String? get() = githubLink(issueUrl(record))
  val link: IssueLink?
    get() = when {
      record.status == IssueChangeStatus.CANCELLED -> null
      record.status == IssueChangeStatus.SUCCEEDED || record.status == IssueChangeStatus.NOT_KNOWN || record.stepOneDone -> IssueLink.OPEN.takeIf { url != null }
      record.signedOut && again -> IssueLink.SIGN_IN
      again -> IssueLink.AGAIN
      // The issue is another one by now: the user can look at it.
      record.act != IssueAct.CREATE && record.resultLine == issueWord("end.changed", record.number ?: "") -> IssueLink.OPEN
      else -> null
    }
}

data class BoardPickerCardState(val projectName: String, val repo: String, val ask: BoardAsk) {
  val heading: String get() = issueWord("board.which", projectName)
  val subtitle: String get() = issueWord(if (ask.noRight) "board.noRight" else "board.once")
  val scopeCommand: String? get() = if (ask.noRight) GH_BOARD_SCOPE_COMMAND else null

  /** `acme · 48 cards · linked to acme/shop` */
  fun facts(board: GitHubBoardOption): String = listOfNotNull(
    if (board.cardCount == 1) issueWord("board.card", visible(board.owner)) else issueWord("board.cards", visible(board.owner), board.cardCount),
    if (board.linkedToRepo) issueWord("board.linked", repo) else null, if (board.hasStatusField) null else issueWord("board.noStatus"),
  ).joinToString(" · ")
}

/** The row of a project in Settings › Git. */
data class ProjectBoardRowState(val projectPath: String, val projectName: String, val choice: ProjectBoardChoice?) {
  val value: String
    get() = when {
      choice == null -> issueWord("git.notAsked")
      choice.none || choice.boardId.isNullOrBlank() -> issueWord("git.none")
      else -> visible(choice.title.orEmpty())
    }
  val owner: String? get() = choice?.owner?.takeIf { !choice.none }?.let(::visible)
}
