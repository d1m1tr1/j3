package j3.threads

import j3.agents.PERMISSION_UNTITLED
import j3.agents.PermissionChoice
import j3.permissions.isPlanReview

/**
 * The words of a permission request. [asked] is the text of the request itself. A request with no words of its own
 * is about its tool call as announced, and [asked] is the title of that call. [announced] is the title of the tool
 * call when it is another text than [asked]; null when the two are the same or no call was announced.
 */
data class RequestWords(val asked: String, val announced: String?) {
  /** Whether the request says another thing than its tool call. */
  val differs: Boolean get() = announced != null
}

/** The words of [request], whose tool call is [tool]. */
fun requestWords(request: TranscriptItem.Permission, tool: TranscriptItem.ToolCall?): RequestWords {
  // Not a character is taken off either text: what is compared is what is shown and what is looked at for characters that are not drawn.
  val own = request.title
  val said = tool?.title
  if (own.isBlank() || own == PERMISSION_UNTITLED) return RequestWords(said ?: own, null)
  return RequestWords(own, said?.takeIf { it != own })
}

/**
 * Everything of an open request that the user reads before an answer: its own text, the kind j3 gave it, its paths
 * and its choices, and the title, the kind and the paths of its tool call. [plan] is the text of a plan review.
 */
data class RequestContent(
  val title: String, val kind: String?, val paths: List<String>, val choices: List<PermissionChoice>,
  val toolTitle: String?, val toolKind: String?, val toolPaths: List<String>, val plan: String?,
)

/** The content of [request], whose tool call is [tool]. */
fun requestContent(request: TranscriptItem.Permission, tool: TranscriptItem.ToolCall?): RequestContent = RequestContent(
  request.title, request.kind, request.paths, request.choices, tool?.title, tool?.kind, tool?.paths.orEmpty(),
  tool?.output?.takeIf { isPlanReview(request.kind) || isPlanReview(tool.kind) },
)

/** The revision of a request after its content went from [before] to [after]: one more when the content changed. */
fun revisionAfter(revision: Int, before: RequestContent, after: RequestContent): Int = if (before == after) revision else revision + 1

/** What the thread says when an answer names a revision that the request no longer has. */
const val REQUEST_CHANGED = "The request changed while you were answering. Look again."
