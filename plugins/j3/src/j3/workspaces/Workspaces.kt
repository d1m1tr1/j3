package j3.workspaces

import j3.threads.J3Thread
import java.nio.file.Path
import java.util.Locale

/** The id of the workspace of today's j3 window: its folder is `<j3 home>/workspace`, and it cannot be deleted. */
const val DEFAULT_ID: String = "default"

/** The name the migration gives [DEFAULT_ID]. */
const val DEFAULT_NAME: String = "Default"

/** The longest id j3 makes. */
private const val ID_MAX = 40

/** The longest name a workspace may have. */
const val NAME_MAX: Int = 60

private val ID = Regex("[a-z0-9-]{1,$ID_MAX}")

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

/**
 * What the window says when [action] (`rename`, `delete`) of the workspace [name] did not work, or null when it did.
 * [result] is what the store gave: a throw is the reason. False from a rename means nothing changed, as the record is
 * written whole or not at all. False from a delete can come after some files were removed, and the words say so.
 */
fun workspaceActionProblem(result: Result<Boolean>, action: String, name: String): String? {
  val error = result.exceptionOrNull()
  val reason = when {
    error != null -> error.message?.trim()?.trimEnd('.')?.takeIf { it.isNotEmpty() } ?: error.javaClass.simpleName
    result.getOrNull() == false && action == "delete" ->
      return "Could not delete \"$name\" completely: j3 could not remove all of it. Some of its files may be gone."
    result.getOrNull() == false -> "nothing was changed"
    else -> return null
  }
  return "Could not $action \"$name\": $reason."
}

/** What the window says when the workspaces cannot be read: [error] is the reason. */
fun workspaceReadProblem(error: Throwable): String =
  "Could not read the workspaces: ${error.message?.trim()?.trimEnd('.')?.takeIf { it.isNotEmpty() } ?: error.javaClass.simpleName}."

/** The status line: a failed action first, then a failed read, then the [note] of the version and the work. */
fun workspaceStatus(actionProblem: String?, readProblem: String?, note: String): String = actionProblem ?: readProblem ?: note

/** The workspaces of a j3 home of before workspaces: one, [DEFAULT_NAME], with every project. */
fun migrated(projects: List<String>): List<Workspace> = listOf(Workspace(DEFAULT_ID, DEFAULT_NAME, projects.distinct(), null))

/**
 * Whether a thread of [threadProject] shows in the window of [workspace]: a thread with no project ([threadProject]
 * null) shows in every workspace; a thread whose project is in [workspace] shows there; a thread whose project is in
 * none of [all] shows in [DEFAULT_ID], so that no thread is ever out of reach. A thread of a folder the user took out
 * of j3 ([removed]) shows in no workspace, also while a record still has its folder.
 */
fun shownIn(threadProject: String?, workspace: Workspace, all: List<Workspace>, removed: Set<String> = emptySet()): Boolean {
  if (threadProject == null) return true
  if (j3.projects.hiddenByRemoval(threadProject, removed)) return false
  val project = samePlace(threadProject)
  if (workspace.projects.any { samePlace(it) == project }) return true
  return workspace.id == DEFAULT_ID && all.none { other -> other.projects.any { samePlace(it) == project } }
}

/**
 * The internal folder of the workspace [id]: `home/workspace` for [DEFAULT_ID], `home/workspaces/<id>` otherwise.
 * Null for an id that is not one j3 makes (`[a-z0-9-]{1,40}`), so no id read from a file leads out of the home.
 */
fun folderOf(home: Path, id: String): Path? {
  if (!isWorkspaceId(id)) return null
  return if (id == DEFAULT_ID) home.resolve("workspace") else home.resolve("workspaces").resolve(id)
}

/**
 * The id of the workspace whose internal folder is [folder] in the j3 home [home] ([folderOf]); null for any other
 * folder. By the path alone: nothing is read.
 */
fun idOfFolder(home: Path, folder: Path): String? {
  val written = folder.toString()
  if (written.split('/').any { it == ".." || it == "." }) return null
  val root = home.toAbsolutePath().normalize()
  val place = folder.toAbsolutePath().normalize()
  if (place == root.resolve("workspace")) return DEFAULT_ID
  if (place.parent != root.resolve("workspaces")) return null
  val id = place.fileName.toString()
  return id.takeIf { isWorkspaceId(it) && it != DEFAULT_ID }
}

/**
 * The threads of [threads] that the window of [workspace] shows ([shownIn]). A thread whose folder [noProject] says is
 * no project (a scratch folder, a workspace's folder) is a thread with no project. None of a folder of [removed].
 */
fun threadsIn(threads: List<J3Thread>, workspace: Workspace, all: List<Workspace>, noProject: (String) -> Boolean, removed: Set<String> = emptySet()): List<J3Thread> =
  threads.filter { shownIn(it.projectPath.takeIf { path -> !noProject(path) }, workspace, all, removed) }

/**
 * The projects the window of [workspace] has: its own; for [DEFAULT_ID] also each of [registered] (`projects.json`)
 * that is in no workspace of [all] and that [noProject] does not take for j3's own folder. Their threads show there
 * too ([shownIn]). A folder of [removed] is no window's project, also while a record still has it.
 */
fun projectsOf(workspace: Workspace, all: List<Workspace>, registered: List<String>, noProject: (String) -> Boolean, removed: Set<String> = emptySet()): List<String> {
  if (workspace.id != DEFAULT_ID) return workspace.projects.filterNot { j3.projects.hiddenByRemoval(it, removed) }
  val inSome = all.flatMap { it.projects }.map(::samePlace).toSet()
  val loose = registered.map(::samePlace).filter { it !in inSome && !noProject(it) }
  return (workspace.projects.map(::samePlace) + loose).distinct().filterNot { j3.projects.hiddenByRemoval(it, removed) }
}

/**
 * The id of the workspace whose window is opened on [folder]: [idOfFolder], and only when [folderOf] (the store's
 * [WorkspaceStore.folder]) gives that very folder for the id. A folder named right but with no record, or a link, is
 * no window of j3.
 */
fun windowWorkspace(home: Path, folder: Path, folderOf: (String) -> Path?): String? {
  val id = idOfFolder(home, folder) ?: return null
  return id.takeIf { folderOf(id)?.toAbsolutePath()?.normalize() == folder.toAbsolutePath().normalize() }
}

/**
 * The workspace to open for [wanted] and its folder, as [folderOf] (the store's) gives them: Default for a workspace
 * that cannot be opened; null when Default cannot be opened either. No other folder is ever put in its place.
 */
fun openTarget(wanted: String, folderOf: (String) -> Path?): Pair<String, Path>? {
  if (wanted != DEFAULT_ID) folderOf(wanted)?.let { return wanted to it }
  return folderOf(DEFAULT_ID)?.let { DEFAULT_ID to it }
}

/** Whether [id] has the form of the ids j3 makes. */
fun isWorkspaceId(id: String): Boolean = ID.matches(id)

/** A folder as written, without the slash at its end, so `/x/a/` and `/x/a` are one project. */
internal fun samePlace(path: String): String = path.trimEnd('/').ifEmpty { "/" }

/**
 * The name of the workspace [id] for the title bar, from [all] as read last: shown with one workspace too. Before
 * the workspaces are read, Default's window says [DEFAULT_NAME]. Null for a workspace that is not known.
 */
fun barWorkspaceName(all: List<Workspace>?, id: String): String? {
  if (all == null) return if (id == DEFAULT_ID) DEFAULT_NAME else null
  return all.firstOrNull { it.id == id }?.name
}
