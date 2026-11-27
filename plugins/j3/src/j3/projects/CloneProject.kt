package j3.projects

import j3.git.GitUnavailable
import j3.git.runProcess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import java.net.URI
import java.net.URISyntaxException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

/** Where a repository is cloned from and the folder it becomes, or why the address is not taken. */
sealed interface CloneTarget {
  data class Ok(val url: String, val folder: Path) : CloneTarget
  data class Refused(val reason: String) : CloneTarget
}

/** Where cloned projects go when nothing else is said. */
fun cloneRoot(): Path = Path.of(System.getProperty("user.home"), "j3-projects")

private const val FORMS = "Use an address that starts with https:// or ssh://, the form git@host:path, or file:// with a full path."
private const val NO_CREDENTIALS = "j3 does not take a user name or a password in an address. Sign in with git's own credential helper, or use an SSH address."
private val HOST = Regex("[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?")
private val USER = Regex("[A-Za-z0-9_][A-Za-z0-9._-]*")

/** `user@host:path`, the short form of an SSH address. The user and the host cannot begin like an option. */
private val SCP_FORM = Regex("(${USER.pattern})@(${HOST.pattern}):([^-/:][^:]*|/[^:]+)")

/**
 * Accepts https://, ssh://, git@host:path and file:// URLs only; the folder is `<root>/<name>`, numbered if taken.
 * Nothing else is an address: not a path, not an option, not one of git's other transports (`ext::`, `fd::`, any
 * `name::address`), not an address with a blank or a line break in it. It asks the file system which names are
 * taken: not for the UI thread.
 */
fun cloneTarget(url: String, root: Path = cloneRoot()): CloneTarget {
  val typed = url.trim()
  if (typed.isEmpty()) return CloneTarget.Refused("Type the address of a repository.")
  if (typed.any { it.isWhitespace() || it.isISOControl() }) return CloneTarget.Refused("An address has no blanks or line breaks in it. $FORMS")
  // git reads `<name>::<address>` as "run the helper <name>": never one of the forms below, and refused by name.
  if (typed.startsWith("-") || typed.substringBefore('/').contains("::")) return CloneTarget.Refused(FORMS)
  val path = when {
    typed.startsWith("https://") || typed.startsWith("ssh://") -> {
      val uri = try { URI(typed) } catch (_: URISyntaxException) { return CloneTarget.Refused(FORMS) }
      val host = uri.host
      if (host == null || !HOST.matches(host) || uri.rawQuery != null || uri.rawFragment != null) return CloneTarget.Refused(FORMS)
      val user = uri.rawUserInfo
      if (uri.scheme == "https" && user != null) return CloneTarget.Refused(NO_CREDENTIALS)
      // An SSH address names the account to sign in as, and never a password.
      if (user != null && !USER.matches(user)) return CloneTarget.Refused(if (':' in user) NO_CREDENTIALS else FORMS)
      uri.path.orEmpty()
    }
    typed.startsWith("file://") -> {
      val uri = try { URI(typed) } catch (_: URISyntaxException) { return CloneTarget.Refused(FORMS) }
      if (!uri.host.isNullOrEmpty() || uri.rawAuthority?.isNotEmpty() == true || uri.rawQuery != null || uri.rawFragment != null) return CloneTarget.Refused(FORMS)
      uri.path.orEmpty()
    }
    else -> SCP_FORM.matchEntire(typed)?.groupValues?.last() ?: return CloneTarget.Refused(FORMS)
  }
  if (path.trim('/').isEmpty()) return CloneTarget.Refused("The address does not name a repository. $FORMS")
  return CloneTarget.Ok(typed, freeFolder(root, folderName(path)))
}

/** A folder name from the last part of [path]: letters, digits, `.`, `_` and `-`, not hidden and not like an option. */
private fun folderName(path: String): String {
  val last = path.trimEnd('/').substringAfterLast('/').substringAfterLast(':').removeSuffix(".git")
  val safe = last.map { if (it.isLetterOrDigit() && it.code < 128 || it in "._-") it else '-' }.joinToString("").trim('-', '.')
  return safe.ifEmpty { "project" }
}

/** `<root>/<name>`, or the first of `<name>-2`, `<name>-3`, … that nothing has yet. */
private fun freeFolder(root: Path, name: String): Path {
  var folder = root.resolve(name)
  var number = 2
  while (Files.exists(folder, LinkOption.NOFOLLOW_LINKS)) folder = root.resolve("$name-${number++}")
  return folder
}

/**
 * git's arguments for the clone. Hooks are off for the run, so nothing a template or the repository brings is run;
 * submodules are not fetched; the address comes after `--`, so nothing in it is read as an option.
 */
fun cloneCommand(target: CloneTarget.Ok): List<String> =
  listOf("-c", "core.hooksPath=/dev/null", "clone", "--no-recurse-submodules", "--", target.url, target.folder.toString())

sealed interface CloneOutcome {
  data class Done(val folder: Path) : CloneOutcome

  /** [reason] is the last line of what git said. */
  data class Failed(val reason: String) : CloneOutcome
}

private const val CLONE_TIMEOUT_SECONDS = 600L

/**
 * Why a clone failed, from what git wrote: its first `fatal:` line, which names the cause. The lines after it are
 * general advice. Null when git wrote no such line.
 */
fun cloneFailure(errors: String): String? = errors.lines().firstOrNull { it.startsWith("fatal: ") }?.removePrefix("fatal: ")?.trim()?.takeIf { it.isNotEmpty() }

/**
 * Clones [target]. j3 makes the folder itself, so the folder is j3's to remove: when the clone fails, takes longer
 * than [timeoutSeconds], or is cancelled, git is stopped and the half-made folder removed. A folder that was there
 * already is never cloned into and never removed. Nothing from the repository is run. [command] and [environment]
 * are for tests.
 */
@OptIn(ExperimentalPathApi::class)
suspend fun cloneProject(
  target: CloneTarget.Ok, environment: Map<String, String> = emptyMap(),
  command: List<String> = listOf("git") + cloneCommand(target), timeoutSeconds: Long = CLONE_TIMEOUT_SECONDS,
): CloneOutcome = runInterruptible(Dispatchers.IO) {
  val root = target.folder.parent
  val madeRoot = !Files.exists(root)
  try {
    Files.createDirectories(root)
    Files.createDirectory(target.folder)
  }
  catch (_: FileAlreadyExistsException) {
    return@runInterruptible CloneOutcome.Failed("${target.folder} is there already.")
  }
  catch (e: java.io.IOException) {
    if (madeRoot) removeIfEmpty(root)
    return@runInterruptible CloneOutcome.Failed("${target.folder} could not be made: ${e.message}")
  }
  var done = false
  try {
    val run = try {
      runProcess(root.toString(), command, timeoutSeconds, mapOf("GIT_TERMINAL_PROMPT" to "0") + environment)
    }
    catch (_: GitUnavailable) {
      return@runInterruptible CloneOutcome.Failed("git was not found.")
    }
    done = run.ok
    if (run.ok) CloneOutcome.Done(target.folder) else CloneOutcome.Failed(cloneFailure(run.errors) ?: run.reason())
  }
  finally {
    // Also when this was interrupted: git has been stopped by then.
    if (!done) {
      removeTree(target.folder)
      if (madeRoot) removeIfEmpty(root)
    }
  }
}

/** Removes a folder j3 made, without following links out of it. A process that was just stopped may still be letting go of files. */
@OptIn(ExperimentalPathApi::class)
private fun removeTree(folder: Path) {
  // The thread may carry an interruption, and file calls refuse to work while it does.
  val interrupted = Thread.interrupted()
  try {
    repeat(5) {
      try {
        folder.deleteRecursively()
        return
      }
      catch (_: java.io.IOException) {
        try { Thread.sleep(100) } catch (_: InterruptedException) {}
      }
    }
  }
  finally {
    if (interrupted) Thread.currentThread().interrupt()
  }
}

private fun removeIfEmpty(folder: Path) {
  val interrupted = Thread.interrupted()
  try {
    Files.deleteIfExists(folder)
  }
  catch (_: java.io.IOException) {
    // Not empty, or not removable: it stays.
  }
  finally {
    if (interrupted) Thread.currentThread().interrupt()
  }
}

/** The line at the foot of the thread list about a clone: running, or failed with [problem]. */
data class CloneNotice(val name: String, val problem: String? = null) {
  val text: String get() = if (problem == null) "Cloning $name…" else "$name was not cloned: $problem"
  val button: String get() = if (problem == null) "Cancel" else "Dismiss"
}

/** The ways "Add Project…" offers, in the order shown. */
val ADD_PROJECT_WAYS = listOf("Choose a folder…", "Clone from a URL…", "No project")
