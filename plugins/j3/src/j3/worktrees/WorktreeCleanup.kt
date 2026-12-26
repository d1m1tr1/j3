package j3.worktrees

import j3.J3Paths
import j3.form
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
enum class CleanupCause(val text: String) {
  SETTLED("settled thread"), DELETED("deleted thread"),
  /**
   * A clean-up took the worktree from its thread and could not remove it, and the thread did not take it back: the
   * thread is there and no longer names it. Listed and removed with the worktrees of deleted threads.
   */
  LEFT("thread that no longer uses it"),
}

/** A worktree j3 made for a thread, as j3's own records have it: a thread, or a note of a worktree that no thread names. */
data class MadeWorktree(val threadId: String, val title: String, val repository: String, val path: String, val branch: String?, val cause: CleanupCause)

/** The worktree of a thread that was deleted: what j3 keeps of it, so the worktree can be removed later. */
@Serializable
data class LeftWorktree(val threadId: String, val title: String, val repository: String, val path: String, val branch: String? = null)

/**
 * What a look at a worktree's folder found. [link]: the path is a symbolic link. [linked]: it is a worktree beside
 * a repository, where `.git` is a file; the checkout a repository lives in has a folder there. [status] is null
 * when git could not say what is in it, and [problem] then says why. [branch] is the branch it is on, empty for
 * none and null when git could not say. [ofRepository]: it belongs to the repository that the records name.
 * [head] is the commit it is on, null when git could not say.
 */
data class WorktreeLook(
  val exists: Boolean, val link: Boolean, val linked: Boolean, val status: WorktreeStatus?, val problem: String? = null,
  val branch: String? = null, val ofRepository: Boolean = false, val head: String? = null,
)

/**
 * One worktree of a clean-up. [keep] says why it stays; null for one that is removed. [gone]: the folder is not
 * there any more, so nothing is removed. [ignoredEntries] are deleted with a worktree that is removed. [head] is
 * the commit the worktree was on when it was looked at: it is removed only while it is still on that commit.
 */
data class CleanupItem(val worktree: MadeWorktree, val keep: String?, val gone: Boolean = false, val ignoredEntries: Int = 0, val head: String? = null)

/** [path] without `..` and without a slash at its end. A path that is not whole stays as it is. */
private fun normal(path: String, windows: Boolean = j3.agents.ON_WINDOWS): String {
  val lexical = try { Path.of(path).normalize().toString() } catch (_: java.nio.file.InvalidPathException) { path }
  return j3.noEndSlash(j3.pathForm(lexical, windows), windows)
}

/**
 * A path of the records as the rule compares it. A whole path with a step in it (`.` or `..`) is the folder that
 * [real] says it leads to: a step up after a link starts from where the link leads. Any other path is taken as it
 * is written, and a path that is not whole is never made whole.
 */
private fun recorded(path: String, real: (String) -> String): String =
  if (j3.isWholePath(path) && j3.pathForm(path).split('/').any { it == "." || it == ".." }) normal(real(path)) else normal(path)

/**
 * The folder [path] names, whatever name it is reached by: links in it are followed and its letters are as the disk
 * has them. For a path that is not there, the part that is there is resolved. Links are followed first and `..` is
 * taken out after that: a step up after a link starts from where the link leads.
 */
fun realFolder(path: String): String {
  var known = try { Path.of(path).toAbsolutePath() } catch (_: Exception) { return path }
  val rest = ArrayDeque<String>()
  while (true) {
    try {
      var real = known.toRealPath()
      for (name in rest) real = real.resolve(name)
      // What is left to take out lies in the part that is not there, which has no links.
      return real.normalize().form()
    }
    catch (_: java.io.IOException) {
      val name = known.fileName ?: return path
      rest.addFirst(name.toString())
      known = known.parent ?: return path
    }
  }
}

private fun inside(inner: String, outer: String): Boolean = inner.startsWith(if (outer.endsWith("/")) outer else "$outer/")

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
  /**
   * The worktrees of settled threads with no turn running, and the noted ones that no thread names ([left]): of a
   * deleted thread, and of a thread that is there and no longer names the worktree. Each path once. [real] gives
   * the folder that a path with a step up in it leads to ([realFolder]).
   */
  fun candidates(threads: List<J3Thread>, left: List<LeftWorktree>, causes: Set<CleanupCause>, real: (String) -> String = { it }): List<MadeWorktree> {
    val settled = if (CleanupCause.SETTLED !in causes) emptyList() else threads
      .filter { it.state == ThreadState.SETTLED && it.turnStartedAt == null && it.worktreePath != null }
      .map { MadeWorktree(it.id, it.title, recorded(it.projectPath, real), recorded(it.worktreePath!!, real), it.branch, CleanupCause.SETTLED) }
    val byId = threads.associateBy { it.id }
    val noted = if (CleanupCause.DELETED !in causes) emptyList() else left.mapNotNull { note ->
      val path = recorded(note.path, real)
      val thread = byId[note.threadId]
      val cause = when {
        thread == null -> CleanupCause.DELETED
        // A thread that is there and names the worktree has it, whatever a note says.
        names(thread, path, real) -> return@mapNotNull null
        else -> CleanupCause.LEFT
      }
      MadeWorktree(note.threadId, note.title, recorded(note.repository, real), path, note.branch, cause)
    }
    return (settled + noted).distinctBy { it.path }
  }

  /** Whether [thread] names the worktree at [path], a path as the rule compares it. */
  fun names(thread: J3Thread, path: String, real: (String) -> String = { it }): Boolean = thread.worktreePath?.let { recorded(it, real) } == path

  /**
   * Why the records say that [worktree] stays; null when they do not. [real] gives the folder a path names
   * ([realFolder]): a project is the same folder under any of its names.
   */
  fun recordReason(
    worktree: MadeWorktree, threads: List<J3Thread>, projects: List<String>, windows: Boolean = j3.agents.ON_WINDOWS, real: (String) -> String = { it },
  ): String? {
    // A path that is not whole names one folder for j3 and another for git, which runs in the repository.
    if (!j3.isWholePath(worktree.path, windows)) return "Its path is not a whole path."
    val path = normal(real(worktree.path), windows)
    val folders = (projects + worktree.repository + threads.map { it.projectPath }).map { normal(real(it), windows) }.distinct()
    folders.firstOrNull { it == path }?.let { return "It is the folder of the project ${j3.shownFullPath(it, windows)}." }
    folders.firstOrNull { inside(it, path) }?.let { return "The project ${j3.shownFullPath(it, windows)} lies in it." }
    folders.firstOrNull { inside(path, it) }?.let { return "It lies in the project ${j3.shownFullPath(it, windows)}." }
    val user = threads.firstOrNull { other ->
      val own = other.id == worktree.threadId && worktree.cause == CleanupCause.SETTLED
      val work = normal(real(other.workDir), windows)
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
    if (!look.ofRepository) return "It is not a worktree of ${j3.shownFullPath(worktree.repository)}."
    val made = worktree.branch ?: return "j3 has no note of the branch it made it on."
    return when (look.branch) {
      null -> "git could not say which branch it is on."
      made -> if (look.head == null) "git could not say which commit it is on." else null
      "" -> "It is on no branch. j3 made it on $made."
      else -> "It is on the branch ${look.branch}. j3 made it on $made."
    }
  }

  /** Every candidate with what happens to it. [look] is asked only about a worktree that the records let go. */
  fun plan(
    threads: List<J3Thread>, left: List<LeftWorktree>, projects: List<String>, causes: Set<CleanupCause>, look: (MadeWorktree) -> WorktreeLook,
    real: (String) -> String = { it },
  ): List<CleanupItem> =
    candidates(threads, left, causes, real).map { worktree ->
      recordReason(worktree, threads, projects, real = real)?.let { return@map CleanupItem(worktree, it) }
      val found = look(worktree)
      if (!found.exists) CleanupItem(worktree, null, gone = true)
      else CleanupItem(worktree, lookReason(worktree, found), ignoredEntries = found.status?.ignoredEntries ?: 0, head = found.head)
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

/** Why each settled thread of [plan] still has its worktree, by the id of the thread. A worktree that is gone, or that the rule lets go, has no reason. */
fun keptReasons(plan: List<CleanupItem>): Map<String, String> =
  plan.filter { it.worktree.cause == CleanupCause.SETTLED && !it.gone && it.keep != null }.associate { it.worktree.threadId to it.keep.orEmpty() }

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

/**
 * The notes about worktrees that no thread names: the worktree of a deleted thread, and a worktree that a clean-up
 * took from its thread and has not removed yet. In one file of j3's home.
 */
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

  /** The file goes with its last note: no notes and no file are the same. */
  private fun write(notes: List<LeftWorktree>) {
    if (notes.isEmpty()) {
      Files.deleteIfExists(file)
      return
    }
    Files.createDirectories(file.parent)
    val temp = file.resolveSibling(file.fileName.toString() + ".tmp")
    Files.writeString(temp, json.encodeToString(serializer, notes))
    Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
  }

  fun list(): List<LeftWorktree> = synchronized(FILES) { read().orEmpty() }

  /**
   * Notes [note]. True when it was written now; false when its path was noted already. Fails when the note is
   * not on disk after this: the file cannot be read, or cannot be written.
   */
  fun add(note: LeftWorktree): Boolean = synchronized(FILES) {
    val notes = read() ?: throw java.io.IOException("${file.fileName} cannot be read.")
    val path = recorded(note.path, ::realFolder)
    if (notes.any { recorded(it.path, ::realFolder) == path }) return@synchronized false
    write(notes + note)
    true
  }

  fun remove(path: String) = synchronized(FILES) {
    val notes = read() ?: return@synchronized
    val gone = recorded(path, ::realFolder)
    val rest = notes.filterNot { recorded(it.path, ::realFolder) == gone }
    if (rest.size != notes.size) write(rest)
  }

  private companion object {
    /** One read or write of the notes at a time in this process. */
    val FILES = Any()
  }
}

/**
 * One at a time in this process: a deletion that notes a thread's worktree, and the steps of a clean-up in which a
 * thread lets go of its worktree or gets it back. Each reads the thread and writes the note as one step, so that a
 * worktree on disk is always named by its thread or by a note.
 */
private val NOTES = Any()

/**
 * Deletes the thread [id] and, when it had a worktree, leaves a note of it in [records]. The note is written first:
 * a thread whose worktree cannot be noted is not deleted, and the failure says why. A note counts for nothing while
 * its thread is there, and it is taken back when the deletion fails.
 */
fun deleteRecording(store: ThreadStore, records: LeftWorktrees, id: String) = synchronized(NOTES) {
  val thread = store.get(id)
  val path = thread?.worktreePath
  val noted = path != null && try {
    records.add(LeftWorktree(thread.id, thread.title, thread.projectPath, path, thread.branch))
  }
  catch (e: Exception) {
    throw java.io.IOException("j3 could not note its worktree: ${e.message ?: e.javaClass.simpleName}", e)
  }
  try {
    store.delete(id)
  }
  catch (e: Exception) {
    if (noted) try { records.remove(path!!) } catch (_: Exception) {}
    throw e
  }
  // What the thread had pinned in the Artifacts window goes with it.
  j3.artifacts.dropPinsAfterDelete(id)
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
    WorktreeLook(
      true, false, true, status, branch = checkout?.first, ofRepository = checkout != null && repository != null && checkout.second == repository.second,
      head = manager.headCommit(path),
    )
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
  /** Runs when the thread no longer names the worktree, in the folder's turn, before the last look and the removal. For tests. */
  private val beforeGit: () -> Unit = {},
  /** Ends the session of a thread whose worktree was taken from it. */
  private val closeSession: (threadId: String) -> Unit = {},
  /** Whether a session's agent runs in the folder, a path as the rule compares it. */
  private val sessionIn: (path: String) -> Boolean = { false },
  /** The ends of the agents that are being stopped in the folder, a path as the rule compares it. */
  private val ending: (path: String) -> List<java.util.concurrent.CompletableFuture<j3.agents.AgentEnd>> = { emptyList() },
  /** How long the end of such an agent is waited for. */
  private val endWaitMs: Long = j3.agents.acp.STOP_LIMIT_MS + END_MARGIN_MS,
  /** The folders in which agents are being started. The same one as the sessions have. */
  private val folders: AgentFolders = AgentFolders(),
  /** Completes when the clean-up is to stop: nothing is waited for after that, and no further worktree is looked at. */
  private val stopped: java.util.concurrent.CompletableFuture<Unit> = java.util.concurrent.CompletableFuture(),
) {
  /** What a clean-up for [causes] would do now. Nothing is changed. */
  fun plan(causes: Set<CleanupCause>): List<CleanupItem> =
    WorktreeCleanup.plan(store.list(), records.list(), projects(), causes, { lookAt(it, manager) }, ::realFolder)

  /**
   * Cleans up for [causes]. With [only], no worktree but these is removed: the ones the user was shown. A note
   * whose worktree is gone is dropped.
   */
  fun clean(causes: Set<CleanupCause>, only: Set<String>? = null): List<CleanupResult> = synchronized(CLEANING) {
    plan(causes).map { item ->
      // Between two worktrees: what was begun is at its end, and its records are written.
      if (stopped.isDone) throw java.util.concurrent.CancellationException("The clean-up was stopped.")
      when {
        item.gone -> {
          // A note stays while git lists the worktree: a folder out of reach, as on a volume that is not mounted, is not a folder that is gone.
          val dropped = !manager.lists(item.worktree.repository, item.worktree.path)
          if (item.worktree.cause != CleanupCause.SETTLED && dropped) records.remove(item.worktree.path)
          CleanupResult(item, false)
        }
        item.keep != null || (only != null && item.worktree.path !in only.map { recorded(it, ::realFolder) }) -> CleanupResult(item, false)
        else -> remove(item)
      }
    }
  }

  private fun remove(item: CleanupItem): CleanupResult {
    val worktree = item.worktree
    beforeRemove()
    // The look took its time. The records are asked again: a thread may have been brought back meanwhile.
    val threads = store.list()
    // A noted worktree is let go only while no thread names it: its thread is gone, or there and without it.
    if (worktree.cause != CleanupCause.SETTLED && threads.any { it.id == worktree.threadId && WorktreeCleanup.names(it, worktree.path, ::realFolder) }) return CleanupResult(item, false, IN_USE)
    WorktreeCleanup.recordReason(worktree, threads, projects(), real = ::realFolder)?.let { return CleanupResult(item, false, it) }
    // A settled thread lets go of its worktree first, in one step with the check that it is still settled. From
    // then on whoever brings the thread back works in the project folder, and never in a folder that goes away.
    var before: J3Thread? = null
    // The thread's file says that it has no worktree.
    var written = false
    // The thread's session was ended after the thread let go.
    var closed = false
    val problem = try {
      if (worktree.cause == CleanupCause.SETTLED) {
        val taken = synchronized(NOTES) {
          // Noted before the thread lets go: a worktree that no thread names and that is still on disk is in the notes.
          val noted = records.add(LeftWorktree(worktree.threadId, worktree.title, worktree.repository, worktree.path, worktree.branch))
          val took = claim(worktree) { before = it }
          // A thread that is in use keeps its worktree and needs no note. One that is gone left the note for its worktree.
          if (!took && noted && store.get(worktree.threadId) != null) try { records.remove(worktree.path) } catch (_: Exception) {}
          took
        }
        if (!taken) return CleanupResult(item, false, IN_USE)
        written = true
        closeSession(worktree.threadId)
        closed = true
      }
      // Asked before the folder's turn is taken, and after the session of a settled thread was closed. A noted
      // worktree has no thread that could be closed first: an agent that was started in it may still run.
      if (!agentsEnded(worktree.path)) AGENT_INSIDE else removeAlone(item)
    }
    catch (e: Exception) {
      if (e is InterruptedException) Thread.currentThread().interrupt()
      (e as? WorktreeException)?.message ?: "j3 could not remove it (${e.message ?: e.javaClass.simpleName})."
    }
    // The thread was without its worktree in the running app, if only for a moment, and its record was not written.
    // Its session is closed all the same: an agent that runs in the worktree is not used again.
    if (before != null && !closed) try { closeSession(worktree.threadId) } catch (_: Exception) {}
    if (problem != null) {
      if (worktree.cause == CleanupCause.SETTLED) {
        // The note goes only when the thread names the worktree, again or still. A thread that is in use or gone
        // by now does not: the note is then all that is left of the worktree in j3's records.
        synchronized(NOTES) {
          val was = before
          // Named in the thread's file: it never said otherwise, or the give-back was written.
          val named = was == null || giveBack(worktree, was, problem) || (!written && store.get(worktree.threadId)?.worktreePath == was.worktreePath)
          if (named) try { records.remove(worktree.path) } catch (_: Exception) {}
        }
      }
      return CleanupResult(item, false, problem)
    }
    log("removed the worktree ${worktree.path} of the ${worktree.cause.text} \"${worktree.title}\"; branch ${worktree.branch ?: "(none)"} is kept")
    try {
      records.remove(worktree.path)
      if (before != null) {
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

  /**
   * The last checks and the removal, with the folder taken from the agents: none is started in it from the take to
   * the end of the removal. Why the worktree stays; null when it was removed. The wait for the agents took its
   * time: the sessions and the records are asked again here.
   */
  private fun removeAlone(item: CleanupItem): String? {
    val worktree = item.worktree
    val taken = folders.take(worktree.path) ?: return AGENT_INSIDE
    try {
      if (sessionIn(worktree.path)) return AGENT_INSIDE
      val threads = store.list()
      if (worktree.cause != CleanupCause.SETTLED && threads.any { it.id == worktree.threadId && WorktreeCleanup.names(it, worktree.path, ::realFolder) }) return IN_USE
      WorktreeCleanup.recordReason(worktree, threads, projects(), real = ::realFolder)?.let { return it }
      return removeChecked(item)
    }
    finally {
      folders.release(taken)
    }
  }

  /**
   * Waits for the agents that are being stopped in the folder, [endWaitMs] at most, and no longer than until the
   * clean-up is stopped. False when one of them has not ended by then, or its stop left a process or could not tell.
   */
  private fun agentsEnded(path: String): Boolean {
    val ends = ending(path)
    if (ends.isEmpty()) return true
    return try {
      val all = java.util.concurrent.CompletableFuture.allOf(*ends.toTypedArray())
      java.util.concurrent.CompletableFuture.anyOf(all, stopped).get(endWaitMs, java.util.concurrent.TimeUnit.MILLISECONDS)
      ends.all { it.isDone && it.getNow(null)?.allEnded == true }
    }
    catch (_: java.util.concurrent.TimeoutException) {
      false
    }
    catch (_: java.util.concurrent.ExecutionException) {
      false
    }
  }

  /**
   * The last look and the removal, as one turn of the folder: no other git of j3 runs in it between them. Why the
   * worktree stays; null when it was removed. Every part of the rule that git answers is asked again here: what
   * is in the folder, its branch, its repository, and that it is still on the commit of the first look. git that
   * others run is not held back by this: git itself refuses a worktree with changes.
   */
  private fun removeChecked(item: CleanupItem): String? = j3.git.oneGitAtATime(item.worktree.path) {
    val worktree = item.worktree
    beforeGit()
    val look = lookAt(worktree, manager)
    if (look.exists) {
      WorktreeCleanup.lookReason(worktree, look)?.let { return@oneGitAtATime it }
      if (look.head != item.head) return@oneGitAtATime CHANGED
    }
    // Without force: the manager looks again, and git itself refuses a worktree with changes.
    if (!manager.remove(worktree.repository, worktree.path)) return@oneGitAtATime MISSING
    null
  }

  /**
   * Takes the worktree from its settled thread. [taken] gets the thread as it was, in the step that takes it. False
   * when the thread is not settled any more, or gone. Fails when the thread's record could not be written: [taken]
   * was called then, and the thread no longer names the worktree in the running app.
   */
  private fun claim(worktree: MadeWorktree, taken: (J3Thread) -> Unit): Boolean {
    var took = false
    try {
      store.update(worktree.threadId) { now ->
        if (now.state != ThreadState.SETTLED || now.turnStartedAt != null || now.worktreePath?.let { recorded(it, ::realFolder) } != worktree.path) now
        else {
          took = true
          taken(now)
          now.copy(worktreePath = null, wantsWorktree = false)
        }
      }
    }
    catch (e: IllegalStateException) {
      // The thread is gone.
      if (took) throw e
      return false
    }
    return took
  }

  /**
   * The worktree was not removed: its thread names it again, unless the thread is in use by now. That thread is
   * told. True when the thread's file names the worktree after this.
   */
  private fun giveBack(worktree: MadeWorktree, before: J3Thread, reason: String): Boolean {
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
      return back
    }
    catch (_: Exception) {
      // The thread is gone, and its worktree stays on disk. Or its record could not be written: the running app
      // has the worktree back by then, and the file may not.
      return false
    }
  }

  internal companion object {
    const val IN_USE = "The thread is in use again."
    const val CHANGED = "It changed since j3 looked at it."
    const val MISSING = "Its folder is missing. git still lists it, and j3 changes nothing in git: run `git worktree prune` when the folder is gone for good."
    const val AGENT_INSIDE = "An agent still runs in it."
    private const val END_MARGIN_MS = 2_000L
  }
}

/**
 * The projects the clean-up guards: those of `projects.json` ([registered]) and those taken out of j3 ([removed],
 * issue #10). A worktree in a removed folder is kept as it was before the removal: nothing is cleaned because a
 * project was removed, and nothing is spared.
 */
fun cleanupProjects(registered: List<String>, removed: List<String>): List<String> =
  (registered + removed).map { j3.noEndSlash(it) }.distinct()
