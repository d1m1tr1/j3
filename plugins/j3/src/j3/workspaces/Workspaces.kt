package j3.workspaces

import java.util.Locale

/** The id of the workspace of today's j3 window: its folder is `<j3 home>/workspace`, and it cannot be deleted. */
const val DEFAULT_ID: String = "default"

/** The name the migration gives [DEFAULT_ID]. */
const val DEFAULT_NAME: String = "Default"

/** The longest id j3 makes. */
private const val ID_MAX = 40

/** The longest name a workspace may have. */
const val NAME_MAX: Int = 60

/**
 * A named set of the user's projects, with a window of its own. [projects] are absolute folders; [lastUsed] is when
 * its window was last opened or brought to the front, in milliseconds, null before that.
 */
data class Workspace(val id: String, val name: String, val projects: List<String>, val lastUsed: Long?)

/**
 * The id of a new workspace named [name]: its name in lower case, every run of other characters than `a`–`z` and
 * `0`–`9` one `-`, no `-` at either end, 40 characters at most; `workspace` when nothing is left. An id in [taken]
 * gets `-2`, `-3`… with the number inside the 40.
 */
fun workspaceId(name: String, taken: Set<String>): String {
  val base = name.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "-").trim('-').take(ID_MAX).trimEnd('-').ifEmpty { "workspace" }
  if (base !in taken) return base
  var number = 2
  while (true) {
    val suffix = "-$number"
    val id = base.take(ID_MAX - suffix.length).trimEnd('-') + suffix
    if (id !in taken) return id
    number++
  }
}

/** What is wrong with [name] for a workspace among [others] (the names of the other workspaces); null when nothing is. */
fun nameProblem(name: String, others: List<String>): String? {
  val wanted = name.trim()
  if (wanted.isEmpty()) return "Give the workspace a name."
  if (wanted.length > NAME_MAX) return "Keep the name to $NAME_MAX characters."
  val same = others.firstOrNull { it.trim().equals(wanted, ignoreCase = true) } ?: return null
  return "There is already a workspace named ${same.trim()}."
}

/** The workspaces of a j3 home of before workspaces: one, [DEFAULT_NAME], with every project. */
fun migrated(projects: List<String>): List<Workspace> = listOf(Workspace(DEFAULT_ID, DEFAULT_NAME, projects.distinct(), null))

/**
 * Whether a thread of [threadProject] shows in the window of [workspace]: a thread with no project ([threadProject]
 * null) shows in every workspace; a thread whose project is in [workspace] shows there; a thread whose project is in
 * none of [all] shows in [DEFAULT_ID], so that no thread is ever out of reach.
 */
fun shownIn(threadProject: String?, workspace: Workspace, all: List<Workspace>): Boolean {
  if (threadProject == null) return true
  val project = samePlace(threadProject)
  if (workspace.projects.any { samePlace(it) == project }) return true
  return workspace.id == DEFAULT_ID && all.none { other -> other.projects.any { samePlace(it) == project } }
}

/** A folder as written, without the slash at its end, so `/x/a/` and `/x/a` are one project. */
internal fun samePlace(path: String): String = path.trimEnd('/').ifEmpty { "/" }
