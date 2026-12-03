package j3.pulls

import j3.code.jsonObject
import java.time.Instant
import java.time.format.DateTimeParseException

/*
 * Pull requests through `gh`, the pure parts: the argv of each call, the reading of what `gh` prints, and what a
 * failure is called. `gh` is the user's own tool with its own sign-in: nothing here reads a token or an account,
 * and no field that names an account (author, assignees, reviewers) is asked for or kept.
 */

enum class PullState { OPEN, MERGED, CLOSED }

/** One pull request as the list shows it. Who opened it is not kept. [updatedAt] is in milliseconds since 1970; null when `gh` gave no time that is read. */
data class Pull(val number: Int, val title: String, val state: PullState, val draft: Boolean, val head: String, val base: String, val url: String, val updatedAt: Long?)

/** The pull request of a thread's branch as it was last read, at [readAt]. */
@kotlinx.serialization.Serializable
data class PullRef(val number: Int, val state: PullState, val draft: Boolean, val url: String, val readAt: Long)

sealed interface GhProblem {
  data object NotInstalled : GhProblem
  data object NotSignedIn : GhProblem
  data object NotThisRepository : GhProblem
  data object Network : GhProblem
  data object TimedOut : GhProblem

  /** Anything else: one line of j3's own that says how `gh` ended. Nothing of what `gh` printed. */
  data class Other(val line: String) : GhProblem
}

private const val HOST = "github.com"
private val NAME = Regex("[A-Za-z0-9_.][A-Za-z0-9._-]*")
private val URL_FORM = Regex("^(?:https|ssh)://(?:[A-Za-z0-9._-]+@)?([A-Za-z0-9.-]+)(?::(?:[1-9]\\d{0,3}|[1-5]\\d{4}|6[0-4]\\d{3}|65[0-4]\\d{2}|655[0-2]\\d|6553[0-5]))?/([^/\\s?#]+)/([^/\\s?#]+?)/?$")
private val SCP_FORM = Regex("^(?:[A-Za-z0-9._-]+@)?([A-Za-z0-9.-]+):([^/\\s?#:]+)/([^/\\s?#]+?)/?$")

private fun nameOk(name: String): Boolean = NAME.matches(name) && name != "." && name != ".." && name.length <= 100

internal fun slugOk(slug: String): Boolean {
  val parts = slug.split('/')
  return parts.size == 2 && nameOk(parts[0]) && nameOk(parts[1])
}

/**
 * `owner/name` of a remote address on github.com, in the forms git takes (`https://github.com/o/n(.git)`,
 * `ssh://git@github.com/o/n`, `git@github.com:o/n.git`); null for any other host (GitHub Enterprise, GitLab), for
 * an address with a password, a query or a fragment, and for anything that is not exactly an owner and a name.
 */
fun repoSlug(remoteUrl: String): String? {
  val url = remoteUrl.trim()
  if (url.isEmpty() || url.length > 500 || url.any { it.isWhitespace() || it.isISOControl() }) return null
  val match = URL_FORM.matchEntire(url) ?: SCP_FORM.matchEntire(url) ?: return null
  if (!match.groupValues[1].equals(HOST, ignoreCase = true)) return null
  val owner = match.groupValues[2]
  val name = match.groupValues[3].removeSuffix(".git")
  if (!nameOk(owner) || !nameOk(name) || owner.startsWith(".")) return null
  return "$owner/$name"
}

/** Whether [url] is exactly the page of pull request [number] of [slug] on github.com: the only address j3 opens or keeps for one. */
fun pullUrlOk(url: String, slug: String, number: Int): Boolean = number > 0 && slugOk(slug) && url == "https://$HOST/$slug/pull/$number"

private const val PULLS_MAX = 200
private const val TITLE_MAX = 300
private const val REF_MAX = 250

/** A text of `gh`'s on one line: control characters and line breaks made blanks, cut at [max]. */
internal fun oneLine(text: String, max: Int): String {
  val out = StringBuilder(minOf(text.length, max))
  var gap = false
  for (c in text) {
    if (out.length >= max) break
    if (c.isISOControl() || c == ' ' || c == ' ' || c == ' ') gap = out.isNotEmpty()
    else {
      if (gap) out.append(' ')
      gap = false
      out.append(c)
    }
  }
  return out.toString().take(max)
}

/**
 * The pull requests `gh pr list --json number,title,state,isDraft,headRefName,baseRefName,url,updatedAt` printed for
 * [slug]; null for anything but a JSON array. An entry that is not a pull request of that repository (its `url`
 * fails [pullUrlOk]) or lacks a field is dropped; at most 200 are kept. Any other field is not read.
 */
fun parsePulls(json: String, slug: String): List<Pull>? {
  val text = json.trim()
  if (!text.startsWith("[") || !text.endsWith("]") || text.length > 4_000_000) return null
  val list = jsonObject("{\"list\":$text}")?.takeIf { it.size == 1 }?.get("list") as? List<*> ?: return null
  val out = ArrayList<Pull>()
  for (item in list) {
    if (out.size >= PULLS_MAX) break
    val entry = item as? Map<*, *> ?: continue
    val raw = entry["number"] as? Double ?: continue
    val number = raw.toInt()
    if (number <= 0 || number.toDouble() != raw) continue
    val url = entry["url"] as? String ?: continue
    if (!pullUrlOk(url, slug, number)) continue
    val state = when (entry["state"]) { "OPEN" -> PullState.OPEN; "MERGED" -> PullState.MERGED; "CLOSED" -> PullState.CLOSED; else -> continue }
    val head = (entry["headRefName"] as? String)?.let { oneLine(it, REF_MAX) } ?: continue
    val base = (entry["baseRefName"] as? String)?.let { oneLine(it, REF_MAX) } ?: continue
    val title = oneLine(entry["title"] as? String ?: continue, TITLE_MAX)
    val updated = (entry["updatedAt"] as? String)?.let {
      try {
        Instant.parse(it).toEpochMilli()
      }
      catch (_: DateTimeParseException) {
        null
      }
      catch (_: ArithmeticException) {
        null
      }
    }
    out += Pull(number, title, state, entry["isDraft"] == true, head, base, url, updated)
  }
  return out
}

/**
 * What a call of `gh` that did not end well is: by whether it ran out of time, could not be started ([exit] null,
 * or the shell's 127 with no word of `gh`'s own), and by the words of its errors. Null when it ended well.
 *
 * Nothing of the errors is kept: `gh` names the account it is signed in as in many of its lines, and no pattern
 * takes every such name out. An unknown failure says only how `gh` ended.
 */
fun ghProblem(exit: Int?, errors: String, timedOut: Boolean): GhProblem? {
  if (timedOut) return GhProblem.TimedOut
  if (exit == 0) return null
  if (exit == null) return GhProblem.NotInstalled
  val text = errors.take(20_000).lowercase()
  return when {
    exit == 127 && (text.isBlank() || "not found" in text || "no such file" in text) -> GhProblem.NotInstalled
    "dial tcp" in text || "no such host" in text || "connection refused" in text || "network is unreachable" in text || "i/o timeout" in text || "tls handshake" in text ||
    "could not resolve host" in text -> GhProblem.Network
    "gh auth login" in text || "not logged in" in text || "http 401" in text || "bad credentials" in text || "authentication required" in text -> GhProblem.NotSignedIn
    "none of the git remotes" in text || "could not resolve to a repository" in text || "no git remotes found" in text -> GhProblem.NotThisRepository
    else -> GhProblem.Other("gh failed with exit code $exit. Run it in a terminal to see why.")
  }
}

/** One sentence for the place that asked. */
fun ghSentence(problem: GhProblem): String = when (problem) {
  GhProblem.NotInstalled -> "gh is not installed. Pull requests open on the compare page instead."
  GhProblem.NotSignedIn -> "gh is not signed in."
  GhProblem.NotThisRepository -> "gh does not know this repository on github.com."
  GhProblem.Network -> "GitHub could not be reached."
  GhProblem.TimedOut -> "gh did not answer in 30 s."
  is GhProblem.Other -> problem.line
}

/** What j3 sets for `gh`, and nothing else: no prompt, no notice of a new version, no colour, no pager. `GH_TOKEN`, `GITHUB_TOKEN` and `GH_HOST` are neither set nor read. */
fun ghEnvironment(): Map<String, String> = mapOf("GH_PROMPT_DISABLED" to "1", "GH_NO_UPDATE_NOTIFIER" to "1", "NO_COLOR" to "1", "CLICOLOR" to "0", "GH_PAGER" to "cat")

/** How many open pull requests `gh pr list` is asked for: a list of this size may be cut short. */
internal const val LIST_LIMIT = 50
private const val LIST_FIELDS = "number,title,state,isDraft,headRefName,baseRefName,url,updatedAt"
private const val VIEW_FIELDS = "number,title,body,state,isDraft,headRefName,headRefOid,baseRefName,url"

private fun repo(slug: String): String {
  require(slugOk(slug) && !slug.startsWith("-")) { "not a repository" }
  return slug
}

/** A branch's name as one argument: nothing that `gh` could take for an option, and nothing git does not allow in a name. */
private fun branch(name: String): String {
  require(name.isNotEmpty() && name.length <= REF_MAX && !name.startsWith("-") && ".." !in name && name.none { it.isWhitespace() || it.isISOControl() || it in "~^:?*[\\" }) { "not a branch" }
  return name
}

private fun number(number: Int): String {
  require(number > 0) { "not a pull request's number" }
  return number.toString()
}

/** Every call is an argv list for `runProcess`, never a shell string, and names its repository with `--repo`. */
fun listArgs(slug: String, mine: Boolean): List<String> =
  listOf("gh", "pr", "list", "--repo", repo(slug), "--state", "open", "--limit", LIST_LIMIT.toString(), "--json", LIST_FIELDS) + if (mine) listOf("--author", "@me") else emptyList()

fun branchArgs(slug: String, branch: String): List<String> = listOf("gh", "pr", "list", "--repo", repo(slug), "--head", branch(branch), "--state", "all", "--limit", "5", "--json", LIST_FIELDS)

/** The body is not among the arguments: it goes in on the input (`--body-file -`). */
fun createArgs(slug: String, head: String, base: String, title: String, draft: Boolean): List<String> {
  require(title.isNotBlank() && title.length <= 1_000 && title.none { it.isISOControl() }) { "not a title" }
  return listOf("gh", "pr", "create", "--repo", repo(slug), "--head", branch(head), "--base", branch(base), "--title", title, "--body-file", "-") + if (draft) listOf("--draft") else emptyList()
}

fun viewArgs(slug: String, number: Int): List<String> = listOf("gh", "pr", "view", number(number), "--repo", repo(slug), "--json", VIEW_FIELDS)

fun diffArgs(slug: String, number: Int): List<String> = listOf("gh", "pr", "diff", number(number), "--repo", repo(slug))

/** The comment's text is not among the arguments: it goes in on the input. */
fun commentArgs(slug: String, number: Int): List<String> = listOf("gh", "pr", "comment", number(number), "--repo", repo(slug), "--body-file", "-")

/** The chip of a thread: `#41 merged`, `#44 open`, `#45 draft`, `#12 closed`; `no PR` only when `gh` was asked and answered with none for a thread that has a branch; null otherwise. */
fun pullChip(ref: PullRef?, asked: Boolean, branch: String?): String? {
  if (ref == null) return if (asked && !branch.isNullOrEmpty()) "no PR" else null
  val word = when (ref.state) {
    PullState.MERGED -> "merged"
    PullState.CLOSED -> "closed"
    PullState.OPEN -> if (ref.draft) "draft" else "open"
  }
  return "#${ref.number} $word"
}

/** The number of the pull request `gh pr create` made: from the last line of its [output] that is exactly a pull request's address in [slug]. */
fun createdNumber(output: String, slug: String): Int? {
  if (!slugOk(slug)) return null
  val prefix = "https://$HOST/$slug/pull/"
  // Output longer than gh's is not read: a line that was cut could be another number's.
  if (output.length > 100_000) return null
  for (line in output.lines().asReversed()) {
    val text = line.trim()
    if (!text.startsWith(prefix)) continue
    val digits = text.substring(prefix.length)
    if (digits.isEmpty() || digits.length > 9 || digits.any { it !in '0'..'9' }) continue
    val number = digits.toInt()
    if (pullUrlOk(text, slug, number)) return number
  }
  return null
}
