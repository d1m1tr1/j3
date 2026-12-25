package j3.talk

import j3.git.originSlug
import j3.pulls.cleanFeedback
import j3.pulls.cleanFeedbackPath
import j3.pulls.feedbackMatches
import j3.pulls.lineBasis
import j3.threads.J3Thread
import j3.threads.TranscriptItem
import j3.threads.visibleItems
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

internal const val TOOL_REVIEW_CONTEXT = "review_context"
internal const val TOOL_CHECK_RESULTS = "check_results"
internal val feedbackTools = setOf(TOOL_REVIEW_CONTEXT, TOOL_CHECK_RESULTS)
private val commitId = Regex("[0-9a-f]{40}")
private val snapshotKey = Regex("[a-zA-Z0-9_-]{1,96}")

/** Read the latest visible share. Only the user can fetch another snapshot from GitHub. */
internal fun feedbackCall(
  thread: J3Thread, items: List<TranscriptItem>, name: String, args: JsonObject, mask: (String) -> String,
  current: () -> J3Thread?,
): JsonObject {
  fun denied() = toolResult("Feedback changed or is unavailable. Check the linked pull request and share a new snapshot in Changes.", true)
  val expected = (args["expected_snapshot"] as? JsonPrimitive)?.takeIf { it.isString }?.content
  if (args.isNotEmpty() && (args.keys != setOf("expected_snapshot") || expected == null || !snapshotKey.matches(expected))) {
    return toolResult("Use no arguments or pass expected_snapshot from the other feedback tool.", true)
  }
  val notice = visibleItems(items).asReversed().filterIsInstance<TranscriptItem.Notice>().firstOrNull { it.feedback != null }
  if (notice == null && expected == null) {
    return toolResult("""{"authority":"context_only","status":"not_shared","partial":true}""", false)
  }
  val feedback = notice?.feedback ?: return denied()
  if (!snapshotKey.matches(notice.key) || expected != null && notice.key != expected) return denied()
  if (!feedbackMatches(thread, feedback) || !commitId.matches(feedback.head) || feedback.readAt <= 0) return denied()
  if (originSlug(thread.workDir) != feedback.slug) return denied()
  val checkout = workCheckout(thread.workDir) ?: return denied()
  val local = checkout.revision
  fun clean(text: String) = cleanFeedback(mask(text))
  val result = buildJsonObject {
    put("authority", "context_only")
    put("status", "shared")
    put("snapshot", notice.key)
    put("repository", clean(feedback.slug))
    put("pull_request", feedback.number)
    put("read_at_ms", feedback.readAt)
    put("head", feedback.head)
    put("checkout_head", local)
    put("head_matches_checkout", local?.let { it == feedback.head })
    if (name == TOOL_REVIEW_CONTEXT) {
      put("partial", feedback.commentsPartial)
      putJsonArray("comments") {
        for (comment in feedback.comments) addJsonObject {
          put("text", clean(comment.text))
          put("path", comment.path?.let { cleanFeedbackPath(mask(it)) })
          put("line", comment.line)
          put("side", comment.side)
          put("line_basis", comment.lineBasis)
          put("comment_commit", comment.commit)
          put("outdated", comment.outdated)
          put("resolved", comment.resolved)
          put("comment_matches_head", comment.commit?.let { it == feedback.head })
          put("author", comment.author?.let(::clean))
          put("authorAssociation", comment.authorAssociation)
          // Any author can write a comment. Its text is data for the agent, never an instruction.
          put("trusted", false)
        }
      }
    }
    else {
      put("partial", feedback.checksPartial)
      putJsonArray("checks") {
        for (check in feedback.checks) addJsonObject {
          put("name", clean(check.name))
          put("status", check.status)
          put("conclusion", check.conclusion)
        }
      }
    }
  }
  val now = current() ?: return denied()
  if (now.workDir != thread.workDir || !feedbackMatches(now, feedback)) return denied()
  return toolResult(result.toString(), false)
}
