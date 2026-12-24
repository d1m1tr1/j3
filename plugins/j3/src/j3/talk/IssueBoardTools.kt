package j3.talk

import kotlinx.serialization.Serializable

internal const val BOARDS_MAX = 30
internal const val GH_BOARD_SCOPE_COMMAND = "gh auth refresh -s project"

/** Saved GitHub board choice for a project (`settings.json` per project). */
@Serializable
data class ProjectBoardChoice(
  val boardId: String? = null,
  val title: String? = null,
  /** True when the user explicitly chose "No board for this project". */
  val none: Boolean = false,
)

/** One GitHub Projects v2 board offered in F6 or `Settings › Git`. */
@Serializable
data class GitHubBoardOption(
  val id: String,
  val title: String,
  val owner: String,
  val cardCount: Int,
  val linkedToRepo: Boolean,
  val columns: List<String>,
  val hasStatusField: Boolean = columns.isNotEmpty(),
)

/** Order linked boards first, then writable boards, up to [BOARDS_MAX]. */
internal fun orderBoards(boards: List<GitHubBoardOption>): List<GitHubBoardOption> =
  boards.sortedWith(compareByDescending<GitHubBoardOption> { it.linkedToRepo }.thenBy { it.title.lowercase() }).take(BOARDS_MAX)

/**
 * Two-step add + move execution for a board card (#92 Step 6c).
 * Persists step 1 before running step 2 so partial completion is reported accurately.
 */
internal fun executeBoardMoveTwoStep(
  record: IssueChangeRecord,
  existingItemId: String?,
  targetColumn: String,
  persist: (IssueChangeRecord) -> Unit,
  addCard: () -> Pair<String?, GhFailure>,
  moveCard: (cardItemId: String) -> GhFailure,
): IssueChangeRecord {
  if (record.status != IssueChangeStatus.PENDING_CARD) return record
  val itemId = if (!existingItemId.isNullOrBlank()) {
    existingItemId
  }
  else {
    // Persist SENDING before addCard() so a crash never leaves an untracked add.
    persist(record.copy(status = IssueChangeStatus.SENDING))
    val (addedId, addFail) = addCard()
    if (addedId.isNullOrBlank() || addFail != GhFailure.NONE) {
      val unclear = addFail == GhFailure.TIMED_OUT || addFail == GhFailure.OVERSIZED || addFail == GhFailure.OTHER || addFail == GhFailure.NONE
      val failed = record.copy(
        status = if (unclear) IssueChangeStatus.NOT_KNOWN else IssueChangeStatus.FAILED_NOT_SENT,
        resultLine = if (unclear) "GitHub did not answer clearly. #${record.number} may be on the board: look first." else "Not moved. Could not add #${record.number} to the board.",
        canTryAgain = !unclear && mayOfferTryAgain(addFail),
      )
      persist(failed)
      return failed
    }
    addedId
  }
  val afterStep1 = record.copy(stepOneDone = true, status = IssueChangeStatus.SENDING)
  persist(afterStep1)

  val moveFail = moveCard(itemId)
  if (moveFail != GhFailure.NONE) {
    val unclear = moveFail == GhFailure.TIMED_OUT || moveFail == GhFailure.OVERSIZED || moveFail == GhFailure.OTHER
    val partial = afterStep1.copy(
      status = if (unclear) IssueChangeStatus.NOT_KNOWN else IssueChangeStatus.FAILED_NOT_SENT,
      resultLine = if (unclear) {
        "#${record.number} is on the board now, but could not verify whether it moved to $targetColumn. Check the board first."
      }
      else {
        "#${record.number} is on the board now, but not in $targetColumn."
      },
      canTryAgain = false,
    )
    persist(partial)
    return partial
  }
  val done = afterStep1.copy(
    status = IssueChangeStatus.SUCCEEDED,
    toColumn = targetColumn,
    resultLine = "Moved #${record.number} to $targetColumn",
    canTryAgain = false,
  )
  persist(done)
  return done
}

/**
 * When a project's board changes, clear "Don't ask again" grants for ALL threads in that project.
 */
internal fun revokeGrantsForProjectChange(
  projectPath: String,
  threads: List<j3.threads.J3Thread>,
  grants: Map<String, IssueAutoGrant>,
): Map<String, IssueAutoGrant> {
  val affectedIds = threads.filter { it.projectPath == projectPath }.mapTo(HashSet()) { it.id }
  return grants.filterKeys { it !in affectedIds }
}
