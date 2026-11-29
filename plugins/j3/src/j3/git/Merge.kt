package j3.git

import j3.worktrees.WorktreeManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.nio.file.Path

/**
 * What j3 read before a merge of the thread's [branch] into its [base] branch. [branchId] and [baseId] are the
 * commits the two are at. [baseFolder] is the folder where [base] is checked out; null when it is checked out
 * nowhere. [ahead] counts the commits of [branch] that [base] lacks, and [behind] the other way round.
 * [baseDirty], [baseBusy] and [threadWorksThere] are about [baseFolder]: tracked files with uncommitted changes, a
 * merge or a rebase in progress, and a thread whose turn runs there. [conflicts] are the files both sides change
 * in the same lines; null when git could not tell. [uncommittedHere] counts the uncommitted files of the thread's
 * own folder [workDir], and [turnRunsHere] says a turn of the thread runs.
 */
data class MergeFacts(
  val branch: String, val branchId: String, val base: String, val baseId: String, val baseFolder: String?, val ahead: Int,
  val baseDirty: Boolean, val baseBusy: Boolean, val threadWorksThere: Boolean, val conflicts: List<String>?, val uncommittedHere: Int,
  val behind: Int = 0, val turnRunsHere: Boolean = false, val workDir: String = "",
  /** [base] is checked out in more than one folder, which git allows only when it is forced. */
  val baseTwice: Boolean = false,
)

/** A merge that can run, or why none can. */
sealed interface MergePlan {
  /** [question] is what the user is asked. [withoutCheckout]: the base is checked out nowhere and only moves forward. */
  data class Ready(val facts: MergeFacts, val question: String, val withoutCheckout: Boolean = false) : MergePlan
  data class Refused(val reason: String) : MergePlan
}

private fun count(number: Int, one: String, many: String): String = if (number == 1) "1 $one" else "$number $many"

/** The most conflicting files a refusal names. */
private const val NAMED_CONFLICTS = 2

/**
 * Whether the merge that [facts] describe can run, and the question for it. The first refusal that applies is
 * given. A base that is checked out nowhere is merged into only when it can move forward to the branch: nothing
 * is combined then, and no folder shows the base.
 */
fun mergePlan(facts: MergeFacts): MergePlan {
  val branch = facts.branch
  val base = facts.base
  val folder = facts.baseFolder
  fun question(first: String, second: String) = listOfNotNull(
    first, second,
    facts.uncommittedHere.takeIf { it > 0 }?.let { "${count(it, "uncommitted file", "uncommitted files")} in the thread's folder ${if (it == 1) "is" else "are"} not part of the merge." },
    "Nothing is pushed. The branch $branch and its worktree stay.",
  ).joinToString("\n")
  val go = "${count(facts.ahead, "commit goes", "commits go")} into $base"
  return when {
    facts.turnRunsHere -> MergePlan.Refused("A turn is running in this thread. Merge when it ends.")
    facts.ahead == 0 -> MergePlan.Refused("$base already has every commit of $branch.")
    // A merge in one of the folders would move the branch under the other.
    facts.baseTwice -> MergePlan.Refused("$base is checked out in more than one folder, so j3 does not merge into it.")
    folder == null && facts.behind > 0 ->
      MergePlan.Refused("$base is not checked out in any folder, and it has commits that $branch does not have, so j3 cannot merge into it. Check it out in the project folder, then merge again.")
    folder == null -> MergePlan.Ready(
      facts, question("Merge $branch into $base without a checkout?", "$go. $base is not checked out in any folder: it moves forward to $branch, and no file changes."), withoutCheckout = true,
    )
    facts.threadWorksThere -> MergePlan.Refused("A thread is working in $folder now. Merge when its turn ends.")
    facts.baseBusy -> MergePlan.Refused("A merge or rebase is in progress in $folder. Finish it in a terminal first.")
    facts.baseDirty -> MergePlan.Refused("$folder has uncommitted changes. Commit or put them away there, then merge again. j3 does not touch them.")
    facts.conflicts == null -> MergePlan.Refused("j3 could not check for conflicts (git 2.38 or newer is needed), so it did not merge.")
    facts.conflicts.isNotEmpty() -> {
      val named = facts.conflicts.take(NAMED_CONFLICTS).joinToString(", ")
      val more = (facts.conflicts.size - NAMED_CONFLICTS).takeIf { it > 0 }?.let { " (and $it more)" }.orEmpty()
      MergePlan.Refused("$branch and $base change the same lines in: $named$more. Merge $base into the branch and resolve there, then merge again.")
    }
    else -> MergePlan.Ready(facts, question("Merge $branch into $base?", "$go in $folder."))
  }
}

private val COMMIT_ID = Regex("[0-9a-fA-F]{7,64}")

private fun real(folder: String): String = try { Path.of(folder).toRealPath().toString() } catch (_: Exception) { folder }

/** The folders where [branch] is checked out, from `git worktree list --porcelain`. More than one only when a checkout was forced. */
internal fun foldersOfBranch(listing: String, branch: String): List<String> {
  val folders = ArrayList<String>()
  var folder: String? = null
  for (line in listing.lines()) {
    if (line.startsWith("worktree ")) folder = line.removePrefix("worktree ")
    else if (line == "branch refs/heads/$branch") folder?.let { folders += it }
  }
  return folders
}

/** The first folder where [branch] is checked out; null when it is checked out nowhere. */
internal fun folderOfBranch(listing: String, branch: String): String? = foldersOfBranch(listing, branch).firstOrNull()

/**
 * Reads what a merge of [branch] into [base] would meet. [workDir] is the thread's folder. [busyFolders] are the
 * folders where a turn of a thread runs now. Reading only: nothing of the repository changes, and no program that
 * the repository names is run. Null when a name is none that j3 gives to git, a branch is missing, or git does not answer.
 */
internal fun readMergeFacts(
  workDir: String, branch: String, base: String, busyFolders: Set<String>, turnRunsHere: Boolean = false, environment: Map<String, String> = emptyMap(),
): MergeFacts? {
  try {
    if (!isBranchName(branch) || !isBranchName(base) || branch == base) return null
    if (!WorktreeManager().isRepository(workDir)) return null
    fun id(name: String) = showGit(workDir, "show-ref", "--verify", "--hash", "refs/heads/$name", extraEnvironment = environment).takeIf { it.ok }?.output?.takeIf { COMMIT_ID.matches(it) }
    val branchId = id(branch) ?: return null
    val baseId = id(base) ?: return null
    val counted = showGit(workDir, "rev-list", "--left-right", "--count", "$baseId...$branchId", "--", extraEnvironment = environment)
    val (behind, ahead) = counted.takeIf { it.ok }?.output?.split(Regex("\\s+"))?.mapNotNull { it.toIntOrNull() }?.takeIf { it.size == 2 } ?: return null
    val listing = showGit(workDir, "worktree", "list", "--porcelain", extraEnvironment = environment).takeIf { it.ok }?.output ?: return null
    val folders = foldersOfBranch(listing, base)
    val folder = folders.firstOrNull()
    val here = showGit(workDir, "status", "--porcelain", extraEnvironment = environment).takeIf { it.ok }?.output?.lines()?.count { it.isNotBlank() } ?: return null
    var dirty = false
    var busy = false
    if (folder != null) {
      // Tracked files only: a file git does not know is not in the way of a merge, and git itself refuses one that is.
      dirty = (showGit(folder, "status", "--porcelain", "--untracked-files=no", extraEnvironment = environment).takeIf { it.ok } ?: return null).output.isNotBlank()
      busy = operationInProgress(folder, environment) ?: return null
    }
    // A base that only moves forward has nothing to combine.
    val conflicts = if (behind == 0 || ahead == 0) emptyList() else conflictsOf(workDir, baseId, branchId, environment)
    return MergeFacts(
      branch, branchId, base, baseId, folder, ahead, dirty, busy, threadWorksThere = folder != null && real(folder) in busyFolders.map { real(it) },
      conflicts = conflicts, uncommittedHere = here, behind = behind, turnRunsHere = turnRunsHere, workDir = workDir,
      baseTwice = folders.size > 1,
    )
  }
  catch (_: GitUnavailable) {
    return null
  }
}

/**
 * The files that a merge of the commits [baseId] and [branchId] would leave in conflict: none when it is clean,
 * null when git cannot tell. The merge is worked out in the object store alone (`git merge-tree --write-tree`): no
 * index and no working tree is touched.
 */
private fun conflictsOf(workDir: String, baseId: String, branchId: String, environment: Map<String, String>): List<String>? {
  val run = showGit(workDir, "merge-tree", "--write-tree", "--name-only", "-z", "--no-messages", baseId, branchId, extraEnvironment = environment)
  if (run.ok) return emptyList()
  // With conflicts git prints the tree it made and then the files. With anything else wrong it prints no tree.
  val fields = run.fields()
  if (fields.firstOrNull()?.let { COMMIT_ID.matches(it) } != true) return null
  return fields.drop(1).distinct().ifEmpty { listOf("files that git did not name") }
}

/** How a merge ended. [from] and [to] are the commits the base was at before and is at now. */
sealed interface MergeResult {
  data class Done(val branch: String, val base: String, val from: String, val to: String) : MergeResult
  data class Refused(val reason: String) : MergeResult
}

/** What the Changes window says of a merge that was made. */
fun mergeDoneText(done: MergeResult.Done): String = "Merged ${done.branch} into ${done.base} (${done.from.take(7)} → ${done.to.take(7)}). Nothing was pushed."

/** Why a merge did not happen, in words. [output] is what git and its hooks printed. */
fun mergeRefusal(output: String, base: String, timedOut: Boolean, stopped: Boolean): String {
  if (stopped) return "Stopped. Nothing was merged."
  if (timedOut) return "The merge did not finish in 10 minutes and was stopped. A hook may be waiting for input."
  if ("Not possible to fast-forward" in output) return "Your git is set to fast-forward only, and $base has commits the branch does not have. Merge $base into the branch first."
  // git's advice to finish the merge by hand does not hold: j3 takes a merge that failed back.
  val last = lastLines(output) { it.startsWith("Not committing merge;") }
  return if (last.isEmpty()) "The merge was refused. git or a hook said nothing." else "The merge was refused. git or a hook said:\n" + last.joinToString("\n")
}

private const val MERGE_TIMEOUT_SECONDS = 600L

/**
 * Runs the merge that [plan] describes, and no other: everything is read again first, and a branch that moved
 * since the user looked, or anything that refuses a merge now, ends it with nothing changed.
 *
 * The merge runs in the folder where the base is checked out, with the user's own git: its settings, identity,
 * signing and hooks. The branch goes to git as the id of its commit. A merge that fails is taken back there with
 * `git merge --abort`, only when this merge left one in progress. A base that is checked out nowhere is moved
 * forward with `git update-ref`, which moves it only from the commit that was read.
 *
 * Nothing is pushed. No branch, worktree or file is removed. An interruption of the calling thread stops the merge.
 */
internal fun mergeBranch(
  plan: MergePlan.Ready, busyFolders: () -> Set<String> = { emptySet() }, turnRunsHere: () -> Boolean = { false },
  environment: Map<String, String> = emptyMap(), timeoutSeconds: Long = MERGE_TIMEOUT_SECONDS,
  /** For tests: runs after git merge ended and before j3 looks at the folder again. */
  afterMerge: () -> Unit = {},
): MergeResult {
  val was = plan.facts
  val moved = "${was.base} or ${was.branch} moved since you looked. Press Merge into ${was.base}… again."
  var started = false
  val folder = was.baseFolder

  /**
   * The commit of the merge that is open in the folder of the base, when it is a merge of one commit; null when
   * none is open, and for a merge of several commits: such a merge is never j3's.
   */
  fun openMerge(): String? {
    val gitDir = folder?.let { showGit(it, "rev-parse", "--absolute-git-dir", extraEnvironment = environment).takeIf { run -> run.ok }?.output }?.takeIf { it.startsWith("/") } ?: return null
    val heads = try { java.nio.file.Files.readAllLines(Path.of(gitDir, "MERGE_HEAD")).map { it.trim() }.filter { it.isNotEmpty() } } catch (_: Exception) { return null }
    return heads.singleOrNull()?.substringBefore(' ')?.substringBefore('\t')
  }

  /**
   * Takes back the merge that this call left open, and no other: a merge of another commit that is open there is
   * someone else's. Says whether the folder is still in the middle of this merge after that. A second Stop does
   * not cut it short.
   */
  fun leftOpen(): Boolean {
    if (!started || folder == null) return false
    repeat(3) {
      try {
        // What cannot be read is not known to be closed: the user is told to look.
        val open = operationInProgress(folder, environment) ?: return true
        if (!open || openMerge() != was.branchId) return false
        // Taken back only while the base is where it was: a base that moved may have the merge, and that is never undone.
        val baseNow = showGit(folder, "show-ref", "--verify", "--hash", "refs/heads/${was.base}", extraEnvironment = environment).takeIf { it.ok }?.output
        if (baseNow != was.baseId) return true
        runGit(folder, "merge", "--abort", extraEnvironment = environment, gentleStopMs = GENTLE_STOP_MS)
        return operationInProgress(folder, environment) != false && openMerge() == was.branchId
      }
      catch (_: InterruptedException) {
        Thread.interrupted()
      }
      catch (_: GitUnavailable) {
        return true
      }
    }
    return true
  }
  /**
   * How the merge ended, by what the repository says; null when it was not made and nothing else is to be said.
   * Merged: the base has the branch now. A base that did not move in a folder
   * that is on another branch by now: someone switched the folder between the last look and the merge, and what
   * git then did is not j3's to undo. A second Stop does not cut the look short.
   */
  fun inspect(refusedByGit: Boolean = false): MergeResult? {
    if (folder == null) return null
    repeat(3) {
      try {
        val baseNow = showGit(folder, "show-ref", "--verify", "--hash", "refs/heads/${was.base}", extraEnvironment = environment).takeIf { it.ok }?.output?.takeIf { COMMIT_ID.matches(it) }
        val landed = baseNow != null && baseNow != was.baseId && showGit(folder, "merge-base", "--is-ancestor", was.branchId, baseNow, extraEnvironment = environment).ok
        val on = showGit(folder, "symbolic-ref", "--short", "-q", "HEAD", extraEnvironment = environment).takeIf { it.ok }?.output
        return when {
          // git said no: a base that has the branch all the same was moved by someone else, and is not this merge.
          refusedByGit -> null
          // Landed is landed, whatever is open in the folder by now: nothing is taken back after it.
          landed -> MergeResult.Done(was.branch, was.base, was.baseId, baseNow!!)
          on != was.base -> MergeResult.Refused("The folder $folder was switched to another branch while j3 merged. Look at it in a terminal before you go on.")
          else -> null
        }
      }
      catch (_: InterruptedException) {
        Thread.interrupted()
      }
      catch (_: GitUnavailable) {
        return null
      }
    }
    return null
  }
  fun refused(reason: String) = MergeResult.Refused(if (leftOpen()) "$reason The folder $folder is left in the middle of this merge: run git merge --abort there in a terminal." else reason)
  try {
    val now = readMergeFacts(was.workDir, was.branch, was.base, busyFolders(), turnRunsHere(), environment)
              ?: return MergeResult.Refused("j3 could not read the branches again, so it did not merge.")
    if (now.branchId != was.branchId || now.baseId != was.baseId) return MergeResult.Refused(moved)
    when (val again = mergePlan(now)) {
      is MergePlan.Refused -> return MergeResult.Refused(again.reason)
      // The question that was answered is no longer the question: the base was checked out, or is not any more.
      is MergePlan.Ready -> if (again.withoutCheckout != plan.withoutCheckout || now.baseFolder?.let { real(it) } != folder?.let { real(it) }) {
        return MergeResult.Refused("Where ${was.base} is checked out changed since you looked. Press Merge into ${was.base}… again.")
      }
    }
    if (folder == null) {
      // Forward only, and only from the commit that was read: git refuses when the base is anywhere else by now.
      val forward = showGit(was.workDir, "merge-base", "--is-ancestor", was.baseId, was.branchId, extraEnvironment = environment)
      if (!forward.ok) return MergeResult.Refused(moved)
      val run = runGit(was.workDir, "update-ref", "-m", "merge ${was.branch}: Fast-forward", "refs/heads/${was.base}", was.branchId, was.baseId, extraEnvironment = environment + ENGLISH)
      return if (run.ok) MergeResult.Done(was.branch, was.base, was.baseId, was.branchId) else MergeResult.Refused(mergeRefusal(run.output + "\n" + run.errors, was.base, timedOut = false, stopped = false))
    }
    var stopped = false
    started = true
    // An ignored file of the folder that the branch has as a tracked file is not written over: git refuses the merge then.
    val command = listOf("git", "merge", "--no-edit", "--no-overwrite-ignore", "--message=Merge branch '${was.branch}'", was.branchId)
    val run = try {
      runProcess(folder, command, timeoutSeconds, mapOf("GIT_TERMINAL_PROMPT" to "0") + ENGLISH + environment, gentleStopMs = GENTLE_STOP_MS)
    }
    catch (_: InterruptedException) {
      // Stop was pressed: git and what it started are killed by now. The flag is taken off for the commands below.
      Thread.interrupted()
      stopped = true
      null
    }
    val timedOut = run != null && !run.ok && run.errors.endsWith("did not finish within $timeoutSeconds seconds.")
    afterMerge()
    // git ended and its answer could not be read to its end: a hook held the output open, or printed without end.
    val unread = run != null && !run.ok && (run.errors.endsWith(LEFT_BEHIND) || " printed more than " in run.errors)
    // When git itself said no, the merge was not made. The repository is asked when git said yes, and when nobody heard how it ended.
    inspect(refusedByGit = run != null && !run.ok && !timedOut && !unread)?.let { return it }
    return refused(mergeRefusal(run?.let { it.output + "\n" + it.errors }.orEmpty(), was.base, timedOut, stopped))
  }
  catch (_: GitUnavailable) {
    return refused("git was not found.")
  }
  catch (_: InterruptedException) {
    // Stop was pressed while j3 read the branches or waited for its turn. A merge that was made by then is a merge.
    Thread.interrupted()
    if (started) inspect()?.let { return it }
    return refused(mergeRefusal("", was.base, timedOut = false, stopped = true))
  }
}

/** Where the merge of one thread is. */
sealed interface MergeState {
  data object Idle : MergeState

  /** The facts are being read. */
  data object Reading : MergeState

  /** The user is asked [question]. Nothing ran yet. */
  data class Asking(val question: String, val base: String, val withoutCheckout: Boolean) : MergeState
  data class Running(val base: String) : MergeState
  data class Done(val text: String) : MergeState
  data class Failed(val reason: String) : MergeState
}

/**
 * The merges of the threads. A merge takes two acts of the user: [ask] reads what a merge would meet and shows the
 * question, [confirm] runs exactly that merge. One merge per thread at a time. [plan] and [merge] run git: [ask]
 * and [confirm] are not for the UI thread.
 */
class Merges(
  private val plan: (workDir: String, branch: String, base: String) -> MergePlan,
  private val merge: (MergePlan.Ready) -> MergeResult,
) {
  private val asked = HashMap<String, MergePlan.Ready>()
  private val runners = HashMap<String, Thread>()
  private val _states = MutableStateFlow<Map<String, MergeState>>(emptyMap())

  /** The state of each thread that has one. */
  val states: StateFlow<Map<String, MergeState>> = _states

  fun stateOf(threadId: String): MergeState = _states.value[threadId] ?: MergeState.Idle

  private fun set(threadId: String, state: MergeState) {
    _states.value = if (state == MergeState.Idle) _states.value - threadId else _states.value + (threadId to state)
  }

  private fun busy(threadId: String) = stateOf(threadId).let { it is MergeState.Running || it is MergeState.Reading }

  /** Reads what a merge of [branch] into [base] would meet. Nothing is merged. Does nothing while a merge of the thread is read or runs. */
  fun ask(threadId: String, workDir: String, branch: String, base: String) {
    synchronized(this) {
      // A question that is shown is not replaced under the user: it is answered or taken back first.
      if (busy(threadId) || stateOf(threadId) is MergeState.Asking) return
      asked.remove(threadId)
      set(threadId, MergeState.Reading)
    }
    val planned = try {
      plan(workDir, branch, base)
    }
    catch (e: Exception) {
      if (e is InterruptedException) Thread.currentThread().interrupt()
      MergePlan.Refused("j3 could not read the branches, so it did not merge.")
    }
    synchronized(this) {
      when (planned) {
        is MergePlan.Ready -> {
          asked[threadId] = planned
          set(threadId, MergeState.Asking(planned.question, planned.facts.base, planned.withoutCheckout))
        }
        is MergePlan.Refused -> set(threadId, MergeState.Failed(planned.reason))
      }
    }
  }

  /** Runs the merge that [ask] showed, and no other. Null, and nothing runs, when none is shown. */
  fun confirm(threadId: String): MergeResult? {
    val mine = synchronized(this) {
      if (stateOf(threadId) !is MergeState.Asking) return null
      val taken = asked.remove(threadId) ?: return null
      runners[threadId] = Thread.currentThread()
      set(threadId, MergeState.Running(taken.facts.base))
      taken
    }
    val result = try {
      merge(mine)
    }
    catch (e: Exception) {
      // What went wrong inside is not shown: it can hold an address with a secret in it.
      MergeResult.Refused("The merge did not finish.")
    }
    synchronized(this) {
      runners.remove(threadId)
      // A Stop that came after the merge ended is not left for whatever this thread does next.
      Thread.interrupted()
      set(threadId, when (result) {
        is MergeResult.Done -> MergeState.Done(mergeDoneText(result))
        is MergeResult.Refused -> MergeState.Failed(result.reason)
      })
    }
    return result
  }

  /** Stops the merge of the thread that runs: git and what it started are killed, and a merge left open is taken back. */
  fun stop(threadId: String) = synchronized(this) { runners[threadId]?.interrupt() }

  /** Takes back the question, or clears a result. A merge that is read or runs goes on. */
  fun dismiss(threadId: String) = synchronized(this) {
    if (busy(threadId)) return@synchronized
    asked.remove(threadId)
    set(threadId, MergeState.Idle)
  }

  /** Forgets every thread that [keep] does not accept and that has no merge running. */
  fun retain(keep: (String) -> Boolean) = synchronized(this) {
    for (threadId in ArrayList(_states.value.keys)) if (!keep(threadId) && !busy(threadId)) {
      asked.remove(threadId)
      set(threadId, MergeState.Idle)
    }
  }
}
