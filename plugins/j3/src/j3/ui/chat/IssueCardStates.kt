package j3.ui.chat

import j3.permissions.PermissionMode
import j3.talk.GH_BOARD_SCOPE_COMMAND
import j3.talk.GitHubBoardOption
import j3.talk.IssueAct
import j3.talk.IssueChangeRecord
import j3.talk.ProjectBoardChoice
import j3.talk.mentionedHandles

/**
 * Pure headless state classes for F5 (issue change card), F6 (project board picker), and `Settings › Git` board row.
 * The UI thread draws strictly from these states with no business logic in Compose.
 */

data class IssueChangeCardState(
  val record: IssueChangeRecord,
  val mode: PermissionMode,
  val boardTitle: String? = null,
  val dontAskAgain: Boolean = false,
  val duplicateWarning: Boolean = false,
  val posting: Boolean = false,
) {
  val heading: String
    get() = when (record.act) {
      IssueAct.CREATE -> "Create an issue on GitHub?"
      IssueAct.EDIT -> "Edit #${record.number}?"
      IssueAct.COMMENT -> "Comment on #${record.number}?"
      IssueAct.CLOSE -> "Close #${record.number}?"
      IssueAct.REOPEN -> "Reopen #${record.number}?"
      IssueAct.MOVE -> "Move #${record.number}?"
    }
  val whereLine: String
    get() = if (record.isPublic) "${record.repo} · public, everyone can read it" else "${record.repo} · private"
  val mentionNotes: List<String>
    get() = mentionedHandles(record.bodyShown).map { "$it gets a message from GitHub." }
  val modeLine: String
    get() = when (mode) {
      PermissionMode.AUTO_ACCEPT_EDITS -> "Auto-accept edits · this is no file, so j3 asks"
      PermissionMode.AUTO -> "Auto · j3 asks, because others can see it"
      PermissionMode.FULL_ACCESS -> "Full access · asking because a similar change is not known"
      else -> "Supervised · j3 asks before each change"
    }
  val scopeLine: String
    get() = if (!boardTitle.isNullOrBlank()) {
      "For ${record.repo} and the board $boardTitle only. Details › Thread takes it back."
    }
    else {
      "For ${record.repo} only. Details › Thread takes it back."
    }
  val primaryLabel: String
    get() = when (record.act) {
      IssueAct.CREATE, IssueAct.COMMENT -> "Post"
      IssueAct.EDIT -> "Save"
      IssueAct.CLOSE -> "Close issue"
      IssueAct.REOPEN -> "Reopen issue"
      IssueAct.MOVE -> "Move"
    }
  val duplicateLine: String?
    get() = when {
      !duplicateWarning -> null
      record.number != null -> "The same text may be on #${record.number} already."
      else -> "A similar issue may already exist on GitHub."
    }
  val labelsNote: String?
    get() = if (record.act == IssueAct.EDIT && record.labelsPresent) {
      if (record.labels.isEmpty()) "Removes all labels from this issue."
      else "Replaces all existing labels on this issue."
    }
    else null
  val statusLine: String?
    get() = if (posting) "Posting… · It cannot be stopped now." else record.resultLine

  fun toggleDontAskAgain(): IssueChangeCardState = copy(dontAskAgain = !dontAskAgain)
  fun markPosting(): IssueChangeCardState = copy(posting = true)
}

data class BoardPickerCardState(
  val projectName: String,
  val boards: List<GitHubBoardOption>,
  val missingScope: Boolean = false,
  val dismissedForThread: Boolean = false,
) {
  val heading: String get() = "Which GitHub board belongs to $projectName?"
  val subtitle: String get() = "j3 asks once for a project. You can change it in Settings › Git. Picking moves nothing."
  val scopeWarning: String?
    get() = if (missingScope) "gh on this computer may not read boards yet. Issues work without it." else null
  val scopeCommand: String? get() = if (missingScope) GH_BOARD_SCOPE_COMMAND else null
  val noneOptionLabel: String get() = "No board for this project"
  val laterButtonLabel: String get() = "Not now"

  fun dismissForNow(): BoardPickerCardState = copy(dismissedForThread = true)
}

data class ProjectBoardRowState(
  val projectName: String,
  val choice: ProjectBoardChoice?,
) {
  val valueLabel: String
    get() = when {
      choice == null -> "Not asked yet"
      choice.none -> "None"
      !choice.title.isNullOrBlank() -> choice.title
      else -> "None"
    }
  val actionLabel: String get() = "Change…"
}
