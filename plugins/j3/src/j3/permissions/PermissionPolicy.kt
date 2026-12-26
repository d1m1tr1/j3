package j3.permissions

import j3.agents.PermissionChoice
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.InvalidPathException
import java.nio.file.Path

/** What the agent wants to do: the kind of tool, the files it names, and the answers it offers. */
data class PermissionRequest(val toolKind: String, val paths: List<String>, val choices: List<PermissionChoice>)

sealed interface PermissionDecision {
  /** Show the request to the user. */
  data object Ask : PermissionDecision

  /** Answer for the user with this choice. */
  data class Answer(val choiceId: String) : PermissionDecision
}

private val EDIT_KINDS = setOf("edit", "delete", "move")

/** The kind of the tool call with which an agent asks what to do with its plan: the plan review. */
const val SWITCH_MODE = "switch_mode"

/** True when [kind] names a plan review, however it is spelled. */
fun isPlanReview(kind: String?): Boolean = kind.equals(SWITCH_MODE, ignoreCase = true)

/**
 * Decides whether j3 answers a request itself.
 *
 * j3 only ever approves, and only with a one-time choice: it never rejects on the user's behalf and never picks an
 * "always allow" answer, which would change the agent's behaviour beyond this one request. A request is approved only
 * when the mode clearly covers it; see [isInside] for what counts as a file inside the thread's folder. The notes of
 * the thread ([alsoFiles]) are written as the folder is: they lie in j3's home, and are the agent's to keep.
 *
 * The decision rests on what the agent declares (the kind of tool and the files it names). An agent that declares one
 * thing and does another is outside what j3 can check.
 *
 * A plan review ([SWITCH_MODE]) is never answered here, in any mode. To accept a plan is to decide what happens next,
 * which is the user's decision and not the approval of one action.
 */
fun decide(
  mode: PermissionMode, request: PermissionRequest, projectPath: String,
  /** Single files outside the folder that the thread may write as it writes its folder: the notes of the thread, and nothing else of j3's home. */
  alsoFiles: List<String> = emptyList(),
): PermissionDecision {
  if (isPlanReview(request.toolKind)) return PermissionDecision.Ask
  val approve = request.choices.firstOrNull { it.allows && it.once }?.let { PermissionDecision.Answer(it.id) } ?: return PermissionDecision.Ask
  return when (mode) {
    // In Plan the agent is to change nothing. A request that still comes is for the user.
    PermissionMode.PLAN -> PermissionDecision.Ask
    PermissionMode.SUPERVISED -> PermissionDecision.Ask
    // In Auto the agent reviews its own actions; a request that still reaches j3 is one it wants a person to see.
    PermissionMode.AUTO -> PermissionDecision.Ask
    PermissionMode.FULL_ACCESS -> approve
    PermissionMode.AUTO_ACCEPT_EDITS ->
      if (request.toolKind in EDIT_KINDS && request.paths.isNotEmpty() && request.paths.all { !inGitFolder(it) && (isInside(it, projectPath) || isOneOf(it, alsoFiles)) }) approve
      else PermissionDecision.Ask
  }
}

/**
 * True when any segment of [path] is `.git`, whatever its case, as the path is written and once links are followed.
 * A worktree has a `.git` file in place of the folder, and that file counts too. Git runs the hooks and the config
 * of a `.git` folder at the next commit, so an edit there is code that runs without the user. A path that cannot be
 * parsed or resolved counts as one. On [windows] the other spellings of that name do too ([j3.disk.isGitName]).
 */
internal fun inGitFolder(path: String, windows: Boolean = j3.agents.ON_WINDOWS): Boolean {
  try {
    val written = Path.of(path)
    if (written.any { j3.disk.isGitName(it.toString(), windows) }) return true
    return real(written.normalize()).any { j3.disk.isGitName(it.toString(), windows) }
  }
  catch (_: InvalidPathException) {
    return true
  }
  catch (_: IOException) {
    return true
  }
}

/**
 * True when [path] can be shown to be a file under [folder]. Anything that cannot be shown is "no":
 * a path that is not absolute (agents must send absolute paths; `~/x`, `file://…` and `C:\x` are not), a folder that is
 * unknown or is the whole disk, and a path that cannot be parsed.
 *
 * Links are followed as far as the path exists on disk, so a link inside the folder that points somewhere else does not
 * make that other place "inside". The part of the path that does not exist yet (a new file, a new folder) is taken as
 * written.
 *
 * This checks what the agent says it will touch. j3 cannot see what a tool then really does.
 */
private fun isInside(path: String, folder: String): Boolean {
  try {
    val root = Path.of(folder)
    val target = Path.of(path)
    if (!root.isAbsolute || !target.isAbsolute) return false
    // Where ".." leads depends on the links before it, which collapsing the text gets wrong: "folder/link/../x" reads
    // as "folder/x" and is in fact next to wherever the link points. Such a path is never approved without the user.
    if (target.any { it.toString() == ".." }) return false
    val realRoot = real(root.normalize())
    if (realRoot.parent == null) return false
    val realTarget = real(target.normalize())
    return realTarget != realRoot && realTarget.startsWith(realRoot)
  }
  catch (_: InvalidPathException) {
    return false
  }
  catch (_: IOException) {
    return false
  }
}

/**
 * True when [path] can be shown to be one of [files], each a single file: the same place once links are followed,
 * by the rules of [isInside]. A file beside it, a folder above it, and a path with `..` in it are not; and none
 * of [files] counts that is itself a link, is no plain file, or lies in a folder that is a link.
 */
private fun isOneOf(path: String, files: List<String>): Boolean {
  if (files.isEmpty()) return false
  try {
    val target = Path.of(path)
    if (!target.isAbsolute || target.any { it.toString() == ".." }) return false
    val real = real(target.normalize())
    return files.any { file ->
      val named = Path.of(file)
      // The file itself, where it is said to be: one that is a link, or lies in a folder that is one, could be any
      // file of the disk by now, and is not written without the user. Above that folder links are the user's own.
      val folder = named.parent
      named.isAbsolute && folder != null && !j3.disk.isLink(named) && !j3.disk.isLink(folder) &&
      (!Files.exists(named, LinkOption.NOFOLLOW_LINKS) || oneName(named)) && real(named.normalize()).let { own ->
        // Exactly the thread's own file: under its own name, in the folder it is named in.
        own == real && own.fileName == named.fileName && own.parent?.fileName == folder.fileName
      }
    }
  }
  catch (_: InvalidPathException) {
    return false
  }
  catch (_: IOException) {
    return false
  }
}

/**
 * True when the file at [file] is a plain file with one name: a file that has a second name (a hard link) is also
 * another file of the disk, which may be anybody's, and is not written without the user. Where the count of names
 * cannot be read, the answer is no.
 */
private fun oneName(file: Path): Boolean = try {
  Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && j3.disk.linksOf(file, LinkOption.NOFOLLOW_LINKS) == 1
}
catch (_: IOException) { false }
catch (_: UnsupportedOperationException) { false }
catch (_: IllegalArgumentException) { false }

/** [path] with links resolved for as much of it as exists; the rest appended as written. */
private fun real(path: Path): Path {
  var existing: Path? = path
  // A link counts as existing even when what it points to does not: otherwise a link to a file that is not there
  // yet would be skipped over, and writing "to the link" creates that file wherever the link points. Resolving such
  // a link fails below, and a path that cannot be resolved is not inside anything.
  while (existing != null && !Files.exists(existing, LinkOption.NOFOLLOW_LINKS)) existing = existing.parent
  if (existing == null) return path
  val resolved = existing.toRealPath()
  return if (existing == path) resolved else resolved.resolve(existing.relativize(path)).normalize()
}
