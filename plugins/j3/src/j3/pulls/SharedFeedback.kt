package j3.pulls

import j3.threads.J3Thread
import kotlinx.serialization.Serializable
import java.security.MessageDigest
import java.util.HexFormat

/** The data the user inspected and shared. All text from GitHub is untrusted. */
@Serializable
data class PullFeedback(
  val slug: String,
  val number: Int,
  val head: String,
  val readAt: Long,
  val comments: List<PullFeedbackComment>,
  val checks: List<PullFeedbackCheck>,
  val commentsPartial: Boolean = false,
  val checksPartial: Boolean = false,
  val branch: String = "",
  val branchId: String? = null,
)

@Serializable
data class PullFeedbackComment(
  val text: String,
  val path: String? = null,
  val line: Int? = null,
  val commit: String? = null,
  val outdated: Boolean = false,
  val resolved: Boolean = false,
  val side: String? = null,
  /** The GitHub login of the author. Null for a deleted account, a login that is not safe, or an older share. */
  val author: String? = null,
  /** GitHub's relation of the author to the repository, as OWNER, MEMBER or NONE. */
  val authorAssociation: String? = null,
)

@Serializable
data class PullFeedbackCheck(val name: String, val status: String, val conclusion: String? = null)

internal fun branchId(branch: String): String =
  HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(branch.toByteArray()))

/** A reply can refer to a different commit from the line that GitHub shows today. */
internal val PullFeedbackComment.lineBasis: String?
  get() = when {
    line == null -> null
    side == "LEFT" -> if (outdated) "original_base" else "base"
    side == "RIGHT" -> if (outdated) "original_head" else "head"
    else -> null
  }

internal fun feedbackMatches(thread: J3Thread, feedback: PullFeedback): Boolean {
  if (thread.archivedAt != null || feedback.number <= 0 || !slugOk(feedback.slug) || feedback.branch.isBlank()) return false
  val review = thread.reviewOfPull
  if (review != null) {
    return review.number == feedback.number && review.slug == feedback.slug && pullUrlOk(review.url, feedback.slug, feedback.number)
  }
  val pull = thread.pull ?: return false
  val branch = thread.branch ?: return false
  val same = feedback.branchId?.let { branchId(branch) == it } ?: (branch == feedback.branch)
  return same && pull.number == feedback.number && pullUrlOk(pull.url, feedback.slug, feedback.number)
}
