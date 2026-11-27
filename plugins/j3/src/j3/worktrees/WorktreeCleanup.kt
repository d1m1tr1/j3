package j3.worktrees

import j3.J3Paths
import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/** Why a worktree is no longer needed. */
enum class CleanupCause(val text: String) { SETTLED("settled thread"), DELETED("deleted thread") }

/** A worktree j3 made for a thread, as j3's own records have it: a thread, or the note a deleted thread left. */
data class MadeWorktree(val threadId: String, val title: String, val repository: String, val path: String, val branch: String?, val cause: CleanupCause)

/** The worktree of a thread that was deleted: what j3 keeps of it, so the worktree can be removed later. */
@Serializable
data class LeftWorktree(val threadId: String, val title: String, val repository: String, val path: String, val branch: String? = null)

/**
 * What a look at a worktree's folder found. [link]: the path is a symbolic link. [linked]: it is a worktree beside
 * a repository, where `.git` is a file; the checkout a repository lives in has a folder there. [status] is null
 * when git could not say what is in it, and [problem] then says why. [branch] is the branch it is on, empty for
 * none and null when git could not say. [ofRepository]: it belongs to the repository that the records name.
 */
data class WorktreeLook(
  val exists: Boolean, val link: Boolean, val linked: Boolean, val status: WorktreeStatus?, val problem: String? = null,
  val branch: String? = null, val ofRepository: Boolean = false,
)

/**
 * One worktree of a clean-up. [keep] says why it stays; null for one that is removed. [gone]: the folder is not
 * there any more, so nothing is removed. [ignoredEntries] are deleted with a worktree that is removed.
 */
data class CleanupItem(val worktree: MadeWorktree, val keep: String?, val gone: Boolean = false, val ignoredEntries: Int = 0)

/** [path] without `..` and without a slash at its end. A path that is not whole stays as it is. */
private fun normal(path: String): String {
  val lexical = try { Path.of(path).normalize().toString() } catch (_: java.nio.file.InvalidPathException) { path }
  return lexical.trimEnd('/').ifEmpty { "/" }
}

/**
 * The folder [path] names, whatever name it is reached by: links in it are followed and its letters are as the disk
 * has them. For a path that is not there, the part that is there is resolved.
 */
fun realFolder(path: String): String {
  var known = try { Path.of(path).toAbsolutePath().normalize() } catch (_: Exception) { return path }
  val rest = ArrayDeque<String>()
  while (true) {
    try {
      var real = known.toRealPath()
      for (name in rest) real = real.resolve(name)
      return real.toString()
    }
    catch (_: java.io.IOException) {
      val name = known.fileName ?: return path
      rest.addFirst(name.toString())
      known = known.parent ?: return path
    }
  }
}

private fun inside(inner: String, outer: String): Boolean = inner.startsWith(if (outer == "/") "/" else "$outer/")

private fun count(n: Int, one: String, many: String): String = "$n ${if (n == 1) one else many}"

/** Which worktrees are removed without a question, as the settings say. */
fun cleanupCauses(settings: j3.settings.WorktreeSettings): Set<CleanupCause> =
  setOfNotNull(CleanupCause.SETTLED.takeIf { settings.cleanSettled }, CleanupCause.DELETED.takeIf { settings.cleanDeleted })

/**
 * The rule of the clean-up. A worktree is removed only when all of this holds: j3's records name it as the
 * worktree of a thread that is settled or deleted, by a whole path; no thread works in it; it is no project's
 * folder, holds none and lies in none, under whatever name the folders are reached; it is a worktree beside a
 * repository and no link; git says that nothing in it is uncommitted or untracked and that no commit exists only
 * there; and it is still the checkout j3 made: of the repository and on the branch that the records name.
 * Everything else is kept, with the reason.
 * The rule goes by the records and never by what lies in a folder.
 */
object WorktreeCleanup {
  /** The worktrees of settled threads with no turn running, and of deleted threads ([left]); each path once. */
  fun candidates(threads: List<J3Thread>, left: List<LeftWorktree>, causes: Set<CleanupCause>): List<MadeWorktree> {
    val settled = if (CleanupCause.SETTLED !in causes) emptyList() else threads
      .filter { it.state == ThreadState.SETTLED && it.turnStartedAt == null && it.worktreePath != null }
      .map { MadeWorktree(it.id, it.title, normal(it.projectPath), normal(it.worktreePath!!), it.branch, CleanupCause.SETTLED) }
    val ids = threads.map { it.id }.toSet()
    val deleted = if (CleanupCause.DELETED !in causes) emptyList() else left
      // A thread that is there is not deleted, whatever a note says.
      .filter { it.threadId !in ids }
      .map { MadeWorktree(it.threadId, it.title, normal(it.repository), normal(it.path), it.branch, CleanupCause.DELETED) }
    return (settled + deleted).distinctBy { it.path }
  }

  /**
   * Why the records say that [worktree] stays; null when they do not. [real] gives the folder a path names
   * ([realFolder]): a project is the same folder under any of its names.
   */
  fun recordReason(worktree: MadeWorktree, threads: List<J3Thread>, projects: List<String>, real: (String) -> String = { it }): String? {
    // A path that is not whole names one folder for j3 and another for git, which runs in the repository.
    if (!worktree.path.startsWith("/")) return "Its path is not a whole path."
    val path = normal(real(worktree.path))
    val folders = (projects + worktree.repository + threads.map { it.projectPath }).map { normal(real(it)) }.distinct()
    folders.firstOrNull { it == path }?.let { return "It is the folder of the project $it." }
    folders.firstOrNull { inside(it, path) }?.let { return "The project $it lies in it." }
    folders.firstOrNull { inside(path, it) }?.let { return "It lies in the project $it." }
    val user = threads.firstOrNull { other ->
      val own = other.id == worktree.threadId && worktree.cause == CleanupCause.SETTLED
      val work = normal(real(other.workDir))
      !own && (work == path || inside(work, path))
    }
    if (user != null) return "The thread “${user.title}” works in it."
    return null
  }

  /** Why what was found in the folder says that [worktree] stays; null when it can be removed. */
  fun lookReason(worktree: MadeWorktree, look: WorktreeLook): String? {
    if (look.link) return "It is a link to another place."
    if (!look.linked) return "It is not a worktree of a repository: it may be the repository itself."
    val status = look.status ?: return "git could not say what is in it" + (look.problem?.let { ": $it" } ?: "")
    val parts = listOfNotNull(
      status.uncommittedFiles.takeIf { it > 0 }?.let { count(it, "uncommitted or untracked file", "uncommitted or untracked files") },
      status.unsavedCommits.takeIf { it > 0 }?.let { count(it, "commit that exists nowhere else", "commits that exist nowhere else") },
    )
    parts.joinToString(" and ").ifEmpty { null }?.let { return it }
    // Clean, and still not j3's to remove when it is another checkout than the one j3 made at this path.
    if (!look.ofRepository) return "It is not a worktree of ${worktree.repository}."
    val made = worktree.branch ?: return "j3 has no note of the branch it made it on."
    return when (look.branch) {
      null -> "git could not say which branch it is on."
      made -> null
      "" -> "It is on no branch. j3 made it on $made."
      else -> "It is on the branch ${look.branch}. j3 made it on $made."
    }
  }

  /** Every candidate with what happens to it. [look] is asked only about a worktree that the records let go. */
  fun plan(
    threads: List<J3Thread>, left: List<LeftWorktree>, projects: List<String>, causes: Set<CleanupCause>, look: (MadeWorktree) -> WorktreeLook,
    real: (String) -> String = { it },
  ): List<CleanupItem> =
    candidates(threads, left, causes).map { worktree ->
      recordReason(worktree, threads, projects, real)?.let { return@map CleanupItem(worktree, it) }
      val found = look(worktree)
      if (!found.exists) CleanupItem(worktree, null, gone = true)
      else CleanupItem(worktree, lookReason(worktree, found), ignoredEntries = found.status?.ignoredEntries ?: 0)
    }
}

/** What settling a thread does about its worktree when the settings do not remove such a worktree without a question. */
sealed interface SettleOffer {
  /** Nothing to ask and nothing to say: the thread has no worktree that a clean-up would look at, or the folder is gone. */
  data object None : SettleOffer

  /** The rule of the clean-up lets the worktree go: the user is asked. */
  data class Ask(val item: CleanupItem) : SettleOffer

  /** The rule keeps the worktree: nothing is asked, and [reason] is shown. */
  data class Kept(val reason: String) : SettleOffer
}

/** What to do about the worktree of the thread [threadId] that was settled a moment ago, by the [plan] of a clean-up. */
fun settleOffer(plan: List<CleanupItem>, threadId: String): SettleOffer {
  val item = plan.firstOrNull { it.worktree.threadId == threadId && it.worktree.cause == CleanupCause.SETTLED } ?: return SettleOffer.None
  return when {
    item.gone -> SettleOffer.None
    item.keep != null -> SettleOffer.Kept(item.keep)
    else -> SettleOffer.Ask(item)
  }
}

/** The question about the worktree of a thread that was settled. Asked only of a worktree the rule lets go. */
fun settleQuestion(item: CleanupItem): String =
  "The worktree of \u201c${item.worktree.title}\u201d has nothing uncommitted and no commits that exist only there. Remove its folder? The branch ${item.worktree.branch} is kept." +
  if (item.ignoredEntries > 0) "\n\n${count(item.ignoredEntries, "ignored file or folder", "ignored files or folders")} in it (build output, or local files such as .env) will be deleted with it." else ""

/** What the user is shown before a clean-up: the worktrees that go, and the ones that stay with the reason. */
data class CleanupLines(val remove: List<String>, val keep: List<String>)

fun cleanupLines(items: List<CleanupItem>): CleanupLines {
  fun who(item: CleanupItem) = "${item.worktree.path} — ${item.worktree.cause.text} “${item.worktree.title}”"
  val remove = items.filter { it.keep == null && !it.gone }.map { item ->
    who(item) + (item.worktree.branch?.let { ", branch $it is kept." } ?: ".") +
    (if (item.ignoredEntries > 0) " ${count(item.ignoredEntries, "ignored file or folder is", "ignored files or folders are")} deleted with it." else "")
  }
  return CleanupLines(remove, items.filter { it.keep != null }.map { "${who(it)}: ${it.keep}" })
}

/** The question before a clean-up by hand: what goes and what stays. */
fun cleanupQuestion(lines: CleanupLines): String {
  val go = if (lines.remove.isEmpty()) "No worktree can be removed."
           else "${if (lines.remove.size == 1) "This worktree is" else "These ${lines.remove.size} worktrees are"} removed. Nothing in ${if (lines.remove.size == 1) "it" else "them"} is uncommitted or untracked, and no commit exists only there:\n\n" +
                lines.remove.joinToString("\n")
  val stay = if (lines.keep.isEmpty()) "" else "\n\n${if (lines.keep.size == 1) "This one stays" else "These stay"}:\n\n" + lines.keep.joinToString("\n")
  return go + stay
}

/** What a clean-up by hand did, for the user. */
fun cleanupSummary(results: List<CleanupResult>): String {
  val removed = results.count { it.removed }
  val failed = results.filter { !it.removed }
  // Removed, and something after it went wrong: said too.
  val half = results.filter { it.removed && it.problem != null }
  val first = (if (removed == 0) "No worktree was removed." else "Removed ${count(removed, "worktree", "worktrees")}. The branches are kept.") +
              if (half.isEmpty()) "" else "\n\n" + half.joinToString("\n") { "${it.item.worktree.path}: ${it.problem}" }
  return first + if (failed.isEmpty()) "" else "\n\nNot removed:\n" + failed.joinToString("\n") { "${it.item.worktree.path}: ${it.problem ?: it.item.keep ?: "it is no longer there"}" }
}

/** The notes that deleted threads left about their worktrees, in one file of j3's home. */
class LeftWorktrees(private val file: Path = J3Paths.home().resolve("left-worktrees.json")) {
  private val json = Json { ignoreUnknownKeys = true }
  private val serializer = ListSerializer(LeftWorktree.serializer())

  /** Null when the file is there and cannot be read: it is then left as it is. */
  private fun read(): List<LeftWorktree>? {
    if (!Files.exists(file)) return emptyList()
    return try {
      json.decodeFromString(serializer, Files.readString(file))
    }
    catch (_: Exception) {
      null
    }
  }

  private fun write(notes: List<LeftWorktree>) {
    Files.createDirectories(file.parent)
    val temp = file.resolveSibling(file.fileName.toString() + ".tmp")
    Files.writeString(temp, json.encodeToString(serializer, notes))
    Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
  }

  fun list(): List<LeftWorktree> = synchronized(FILES) { read().orEmpty() }

  fun add(note: LeftWorktree) = synchronized(FILES) {
    val notes = read() ?: return@synchronized
    if (notes.none { normal(it.path) == normal(note.path) }) write(notes + note)
  }

  fun remove(path: String) = synchronized(FILES) {
    val notes = read() ?: return@synchronized
    val rest = notes.filterNot { normal(it.path) == normal(path) }
    if (rest.size != notes.size) write(rest)
  }

  private companion object {
    /** One read or write of the notes at a time in this process. */
    val FILES = Any()
  }
}

/**
 * Deletes the thread [id] and, when it had a worktree, leaves a note of it in [records]. The note is written after
 * the deletion: a deletion that fails leaves none.
 */
fun deleteRecording(store: ThreadStore, records: LeftWorktrees, id: String) {
  val thread = store.get(id)
  store.delete(id)
  val path = thread?.worktreePath ?: return
  try {
    records.add(LeftWorktree(thread.id, thread.title, thread.projectPath, path, thread.branch))
  }
  catch (_: Exception) {
    // Without the note the worktree stays where it is, as it did before there were notes.
  }
}

/** What a look at the folder of [worktree] finds. Runs git: not for the UI thread. */
fun lookAt(worktree: MadeWorktree, manager: WorktreeManager): WorktreeLook {
  val path = worktree.path
  val folder = Path.of(path)
  val none = LinkOption.NOFOLLOW_LINKS
  if (!Files.exists(folder, none)) return WorktreeLook(false, false, false, null)
  if (Files.isSymbolicLink(folder)) return WorktreeLook(true, true, false, null)
  val linked = Files.isDirectory(folder, none) && Files.isRegularFile(folder.resolve(".git"), none)
  if (!linked) return WorktreeLook(true, false, false, null)
  return try {
    val status = manager.status(path)
    val checkout = manager.checkout(path)
    val repository = manager.checkout(worktree.repository)
    WorktreeLook(true, false, true, status, branch = checkout?.first, ofRepository = checkout != null && repository != null && checkout.second == repository.second)
  }
  catch (e: WorktreeException) {
    WorktreeLook(true, false, true, null, e.message)
  }
}

/** What became of one worktree of a clean-up. [problem] says why one that was to be removed is still there. */
data class CleanupResult(val item: CleanupItem, val removed: Boolean, val problem: String? = null)

/** One clean-up at a time in this process. */
private val CLEANING = Any()

/**
 * Removes the worktrees that [WorktreeCleanup] lets go. Each is removed by `git worktree remove` without force,
 * which itself refuses a worktree with changes, and its branch is kept. Runs git: not for the UI thread.
 */
class WorktreeCleaner(
  private val store: ThreadStore, private val records: LeftWorktrees, private val projects: () -> List<String>,
  private val manager: WorktreeManager = WorktreeManager(),
  private val log: (String) -> Unit = {},
  /** Runs after the look and before a removal. For tests. */
  private val beforeRemove: () -> Unit = {},
  /** Runs when the thread no longer names the worktree, before git removes it. For tests. */
  private val beforeGit: () -> Unit = {},
  /** Ends the session of a thread whose worktree was removed. */
  private val closeSession: (threadId: String) -> Unit = {},
) {
  /** What a clean-up for [causes] would do now. Nothing is changed. */
  fun plan(causes: Set<CleanupCause>): List<CleanupItem> =
    WorktreeCleanup.plan(store.list(), records.list(), projects(), causes, { lookAt(it, manager) }, ::realFolder)

  /**
   * Cleans up for [causes]. With [only], no worktree but these is removed: the ones the user was shown. The note of
   * a deleted thread whose worktree is gone is dropped.
   */
  fun clean(causes: Set<CleanupCause>, only: Set<String>? = null): List<CleanupResult> = synchronized(CLEANING) {
    plan(causes).map { item ->
      when {
        item.gone -> {
          if (item.worktree.cause == CleanupCause.DELETED) records.remove(item.worktree.path)
          CleanupResult(item, false)
        }
        item.keep != null || (only != null && item.worktree.path !in only.map(::normal)) -> CleanupResult(item, false)
        else -> remove(item)
      }
    }
  }

  private fun remove(item: CleanupItem): CleanupResult {
    val worktree = item.worktree
    beforeRemove()
    // The look took its time. The records are asked again: a thread may have been brought back meanwhile.
    val threads = store.list()
    if (worktree.cause == CleanupCause.DELETED && threads.any { it.id == worktree.threadId }) return CleanupResult(item, false, IN_USE)
    WorktreeCleanup.recordReason(worktree, threads, projects(), ::realFolder)?.let { return CleanupResult(item, false, it) }
    // A settled thread lets go of its worktree first, in one step with the check that it is still settled. From
    // then on whoever brings the thread back works in the project folder, and never in a folder that goes away.
    val before = if (worktree.cause == CleanupCause.SETTLED) claim(worktree) ?: return CleanupResult(item, false, IN_USE) else null
    if (before != null) closeSession(worktree.threadId)
    beforeGit()
    // Looked at once more, now that the thread has let go of it: the folder may be on another branch, or hold new
    // work, since the first look. git itself would only refuse the second.
    val late = try {
      lookAt(worktree, manager).takeIf { it.exists }?.let { WorktreeCleanup.lookReason(worktree, it) }
    }
    catch (e: Exception) {
      "git could not say what is in it (${e.message ?: e.javaClass.simpleName})."
    }
    if (late != null) {
      if (before != null) giveBack(worktree, before, late)
      return CleanupResult(item, false, late)
    }
    try {
      // Without force: the manager looks again, and git itself refuses a worktree with changes.
      manager.remove(worktree.repository, worktree.path)
    }
    catch (e: Exception) {
      val reason = (e as? WorktreeException)?.message ?: "git did not remove it (${e.message ?: e.javaClass.simpleName})."
      if (before != null) giveBack(worktree, before, reason)
      return CleanupResult(item, false, reason)
    }
    log("removed the worktree ${worktree.path} of the ${worktree.cause.text} \"${worktree.title}\"; branch ${worktree.branch ?: "(none)"} is kept")
    try {
      if (before == null) records.remove(worktree.path)
      else {
        store.append(worktree.threadId, TranscriptItem.Notice(
          "worktree-removed-${System.nanoTime()}",
          "The worktree folder was removed. Branch ${worktree.branch} is kept. If this thread is continued, it works in ${worktree.repository}, not on that branch.", false,
        ))
        store.flush(worktree.threadId)
      }
    }
    catch (e: Exception) {
      return CleanupResult(item, true, "It was removed, and j3 could not note that: ${e.message ?: e.javaClass.simpleName}")
    }
    return CleanupResult(item, true)
  }

  /** Takes the worktree from its settled thread. The thread as it was; null when it is not settled any more, or gone. */
  private fun claim(worktree: MadeWorktree): J3Thread? {
    var before: J3Thread? = null
    try {
      store.update(worktree.threadId) { now ->
        if (now.state != ThreadState.SETTLED || now.turnStartedAt != null || now.worktreePath?.let(::normal) != worktree.path) now
        else {
          before = now
          now.copy(worktreePath = null, wantsWorktree = false)
        }
      }
    }
    catch (_: IllegalStateException) {
      return null
    }
    return before
  }

  /** The worktree was not removed: its thread names it again, unless the thread is in use by now. That thread is told. */
  private fun giveBack(worktree: MadeWorktree, before: J3Thread, reason: String) {
    try {
      var back = false
      store.update(worktree.threadId) { now ->
        if (now.state == ThreadState.SETTLED && now.turnStartedAt == null && now.worktreePath == null) {
          back = true
          now.copy(worktreePath = before.worktreePath, wantsWorktree = before.wantsWorktree)
        }
        else now
      }
      if (!back) {
        store.append(worktree.threadId, TranscriptItem.Notice(
          "worktree-kept-${System.nanoTime()}", "The worktree ${worktree.path} was not removed and stays on disk: $reason This thread works in ${worktree.repository} now.", false,
        ))
        store.flush(worktree.threadId)
      }
    }
    catch (_: Exception) {
      // The thread is gone. Its worktree stays on disk.
    }
  }

  private companion object {
    const val IN_USE = "The thread is in use again."
  }
}
