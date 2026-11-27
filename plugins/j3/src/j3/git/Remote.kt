package j3.git

import j3.worktrees.WorktreeManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.net.URLEncoder

/** How a branch stands against [base]: commits it has that the base has not, and the other way round. */
data class BranchState(val ahead: Int, val behind: Int, val base: String)

/** `2 ahead · 0 behind of main`; empty when the state is not known. */
fun branchStateText(state: BranchState?): String = if (state == null) "" else "${state.ahead} ahead · ${state.behind} behind of ${state.base}"

/**
 * A remote address as it is shown: without the user name and password it may carry, and without anything after a
 * `?` or a `#`, where a token can ride. Only the place is left.
 */
fun shownRemote(url: String): String = url.trim().replace(Regex("://[^@/\\s]*@"), "://").replace(Regex("[?#]\\S*"), "")

/** [text] of git with every address in it cut down as [shownRemote] does. */
private fun withoutSecrets(text: String): String = text.replace(Regex("://[^@/\\s']*@"), "://").replace(Regex("[?#][^\\s']*"), "")

private val NAME = Regex("[A-Za-z0-9._-]+")

/** The host and the path of a remote address, for the forms git takes: a URL, and `user@host:path`. */
private fun remotePlace(remoteUrl: String): Pair<String, List<String>>? {
  val url = remoteUrl.trim()
  val match = Regex("^(?:https?|ssh|git)://(?:[^@/]*@)?([^/:@]+)(?::\\d+)?/(.+)$").matchEntire(url)
              ?: Regex("^(?:[^@/:]+@)?([^/:@]+):(?!/)(.+)$").matchEntire(url)
              ?: return null
  val names = match.groupValues[2].removeSuffix("/").removeSuffix(".git").split('/')
  if (names.size < 2 || names.any { !NAME.matches(it) || it == "." || it == ".." }) return null
  return match.groupValues[1].lowercase() to names
}

private fun encoded(text: String): String = URLEncoder.encode(text, Charsets.UTF_8).replace("+", "%20")

/**
 * The page where a pull or merge request for [branch] can be opened, for GitHub and GitLab remotes; null for anything
 * else. The link is always `https://` to the host of the remote, and never carries the credentials of the remote.
 */
fun compareUrl(remoteUrl: String, branch: String, base: String?): String? {
  val (host, names) = remotePlace(remoteUrl) ?: return null
  if (branch.isBlank()) return null
  return when (host) {
    "github.com" -> {
      if (names.size != 2) return null
      fun path(name: String) = name.split('/').joinToString("/") { encoded(it) }
      val range = if (base.isNullOrBlank()) path(branch) else "${path(base)}...${path(branch)}"
      "https://github.com/${names.joinToString("/")}/compare/$range?expand=1"
    }
    "gitlab.com" -> {
      val target = if (base.isNullOrBlank()) "" else "&merge_request%5Btarget_branch%5D=${encoded(base)}"
      "https://gitlab.com/${names.joinToString("/")}/-/merge_requests/new?merge_request%5Bsource_branch%5D=${encoded(branch)}$target"
    }
    else -> null
  }
}

/** How a push ended. */
sealed interface PushResult {
  data object Done : PushResult
  data class Refused(val reason: String) : PushResult
}

/** What git's exit code and output say about a push, in words. An address in the words is shown without credentials. */
fun pushResult(exitCode: Int, output: String): PushResult {
  if (exitCode == 0) return PushResult.Done
  val text = withoutSecrets(output)
  val reason = when {
    "[rejected]" in text || "non-fast-forward" in text || "fetch first" in text ->
      "The remote has commits that this branch does not have. Pull or rebase first, then push again. j3 never forces a push."
    "does not appear to be a git repository" in text || "No such remote" in text || "No configured push destination" in text ->
      "This repository has no remote named origin. j3 does not add one."
    "Authentication failed" in text || "Permission denied" in text || "could not read Username" in text || "could not read Password" in text ||
    "terminal prompts disabled" in text || "HTTP 401" in text || "HTTP 403" in text || "error: 403" in text ->
      "The remote did not accept the sign-in. Sign in with git in a terminal, then push again."
    else -> text.lines().lastOrNull { it.isNotBlank() }?.trim()?.removePrefix("fatal: ")?.removePrefix("error: ") ?: "git push failed."
  }
  return PushResult.Refused(reason)
}

/** Exactly what a push would do: the [branch] it sends, to which [remote], at which address ([url], without credentials). */
data class PushTarget(val remote: String, val url: String, val branch: String)

/** A push that can run, or why none can. [address] is the remote's address as git has it. */
sealed interface PushPlan {
  data class Ready(val target: PushTarget, val address: String) : PushPlan
  data class Refused(val reason: String) : PushPlan
}

/**
 * What pushing the thread's branch [branch] from [workDir] would do. Reading only. A push is planned only for the
 * branch the folder is on, and only to a remote named `origin` that is already there.
 */
internal fun pushPlan(workDir: String, branch: String, environment: Map<String, String> = emptyMap()): PushPlan {
  try {
    if (!WorktreeManager().isRepository(workDir)) return PushPlan.Refused("$workDir is not a git repository.")
    val head = runGit(workDir, "symbolic-ref", "--short", "-q", "HEAD", extraEnvironment = environment)
    if (!head.ok || head.output.isEmpty()) return PushPlan.Refused("The folder is not on a branch, so there is nothing to push.")
    if (head.output != branch) return PushPlan.Refused("The folder is on the branch ${head.output}, not on the thread's branch $branch. Nothing was pushed.")
    val addresses = pushAddresses(workDir, environment) ?: return PushPlan.Refused("This repository has no remote named origin. j3 does not add one.")
    // Only one place can be shown, so only one is pushed to.
    val address = addresses.singleOrNull() ?: return PushPlan.Refused("The remote origin sends a push to more than one address. j3 pushes to one address only.")
    return PushPlan.Ready(PushTarget("origin", shownRemote(address), branch), address)
  }
  catch (_: GitUnavailable) {
    return PushPlan.Refused("git was not found.")
  }
}

/** Every address a push to `origin` goes to, as git has them; null when there is no such remote. */
private fun pushAddresses(workDir: String, environment: Map<String, String>): List<String>? {
  val urls = runGit(workDir, "remote", "get-url", "--push", "--all", "origin", extraEnvironment = environment)
  return urls.takeIf { it.ok }?.output?.lines()?.map { it.trim() }?.filter { it.isNotEmpty() }?.takeIf { it.isNotEmpty() }
}

/**
 * Pushes [branch] from [workDir] to the branch of the same name on `origin`, and makes it the upstream. Only when
 * `origin` still sends to [address] and nowhere else: that is the address the user was shown. Never with force: a
 * push that the remote rejects is reported. The branch is given as a full ref on both sides, so nothing in the
 * repository's configuration can make the push send another branch or force it.
 *
 * The push does not take the folder's turn among the git commands ([oneGitAtATime]): it talks to a network for up to
 * [timeoutSeconds], and it reads the repository without changing the working tree.
 */
internal fun pushBranch(
  workDir: String, branch: String, address: String, timeoutSeconds: Long = PUSH_TIMEOUT_SECONDS, environment: Map<String, String> = emptyMap(),
): PushResult {
  val run = try {
    val now = pushAddresses(workDir, environment) ?: return PushResult.Refused("This repository has no remote named origin. j3 does not add one.")
    if (now != listOf(address)) {
      return PushResult.Refused("The remote origin is not what was shown any more. Press Push again to see where the push goes.")
    }
    // git's own words are read to tell why a push was refused: they are asked for in English.
    runProcess(
      workDir, listOf("git", "push", "-u", "origin", "refs/heads/$branch:refs/heads/$branch"), timeoutSeconds,
      mapOf("GIT_TERMINAL_PROMPT" to "0", "LANGUAGE" to "en") + environment,
    )
  }
  catch (_: GitUnavailable) {
    return PushResult.Refused("git was not found.")
  }
  return pushResult(if (run.ok) 0 else 1, run.output + "\n" + run.errors)
}

private const val PUSH_TIMEOUT_SECONDS = 120L

/**
 * How the branch that [workDir] is on stands against the thread's base: the local branch [baseBranch], or the commit
 * [baseCommit] the thread started from when there is no such branch. Null when it cannot be told. Reading only.
 */
internal fun readBranchState(workDir: String, baseBranch: String?, baseCommit: String?): BranchState? {
  try {
    // Only commit ids go onto the command line: a branch is looked up as a ref first.
    val branchCommit = baseBranch?.takeIf { it.isNotBlank() }?.let { name ->
      // show-ref --verify takes a full ref name and nothing else: `main~1` is no branch.
      runGit(workDir, "show-ref", "--verify", "--hash", "refs/heads/$name").takeIf { it.ok }?.output?.takeIf { COMMIT_ID.matches(it) }
    }
    val base = branchCommit ?: baseCommit?.takeIf { COMMIT_ID.matches(it) } ?: return null
    val counted = runGit(workDir, "rev-list", "--left-right", "--count", "$base...HEAD", "--")
    if (!counted.ok) return null
    val (behind, ahead) = counted.output.split(Regex("\\s+")).mapNotNull { it.toIntOrNull() }.takeIf { it.size == 2 } ?: return null
    return BranchState(ahead, behind, if (branchCommit != null) baseBranch!! else "the start (${base.take(8)})")
  }
  catch (_: GitUnavailable) {
    return null
  }
}

private val COMMIT_ID = Regex("[0-9a-fA-F]{7,64}")

/** Where the push of one thread is. */
sealed interface PushState {
  data object Idle : PushState

  /** The user asked for a push and sees what it would do. Nothing ran yet. */
  data class Asking(val target: PushTarget) : PushState
  data class Running(val target: PushTarget) : PushState

  /** [link] is the page where a pull request can be opened, when the remote is one j3 knows. */
  data class Pushed(val target: PushTarget, val link: String?) : PushState
  data class Failed(val reason: String) : PushState
}

/**
 * The pushes of the threads. A push takes two acts of the user: [ask] works out what a push would do and shows it,
 * [confirm] runs exactly that. One push per thread runs at a time. [plan] and [push] run git: [ask] and [confirm]
 * are not for the UI thread.
 */
class Pushes(
  private val plan: (workDir: String, branch: String) -> PushPlan,
  /** [address] is the remote's address that the user was shown, as git has it. */
  private val push: (workDir: String, branch: String, address: String) -> PushResult,
) {
  private class Asked(val workDir: String, val ready: PushPlan.Ready, val base: String?)

  private val asked = HashMap<String, Asked>()
  private val _states = MutableStateFlow<Map<String, PushState>>(emptyMap())

  /** The state of each thread that has one. */
  val states: StateFlow<Map<String, PushState>> = _states

  fun stateOf(threadId: String): PushState = _states.value[threadId] ?: PushState.Idle

  private fun set(threadId: String, state: PushState) {
    _states.value = if (state == PushState.Idle) _states.value - threadId else _states.value + (threadId to state)
  }

  /** Works out what a push of [branch] from [workDir] would do. Nothing is pushed. Does nothing while a push of the thread runs. */
  fun ask(threadId: String, workDir: String, branch: String, base: String?) {
    synchronized(this) { if (stateOf(threadId) is PushState.Running) return }
    val planned = plan(workDir, branch)
    synchronized(this) {
      if (stateOf(threadId) is PushState.Running) return
      when (planned) {
        is PushPlan.Ready -> {
          asked[threadId] = Asked(workDir, planned, base)
          set(threadId, PushState.Asking(planned.target))
        }
        is PushPlan.Refused -> {
          asked.remove(threadId)
          set(threadId, PushState.Failed(planned.reason))
        }
      }
    }
  }

  /** Runs the push that [ask] showed, and no other. Does nothing when none is shown, or when one runs. */
  fun confirm(threadId: String) {
    val mine = synchronized(this) {
      if (stateOf(threadId) !is PushState.Asking) return
      val taken = asked.remove(threadId) ?: return
      set(threadId, PushState.Running(taken.ready.target))
      taken
    }
    val target = mine.ready.target
    val result = try {
      push(mine.workDir, target.branch, mine.ready.address)
    }
    catch (e: Exception) {
      if (e is InterruptedException) Thread.currentThread().interrupt()
      // What went wrong inside is not shown: it can hold an address with a secret in it.
      PushResult.Refused("The push did not finish.")
    }
    synchronized(this) {
      set(threadId, when (result) {
        PushResult.Done -> PushState.Pushed(target, compareUrl(mine.ready.address, target.branch, mine.base))
        is PushResult.Refused -> PushState.Failed(result.reason)
      })
    }
  }

  /** Takes back what [ask] showed, or clears a result. A push that runs goes on. */
  fun dismiss(threadId: String) = synchronized(this) {
    if (stateOf(threadId) is PushState.Running) return@synchronized
    asked.remove(threadId)
    set(threadId, PushState.Idle)
  }

  /** Forgets every thread that [keep] does not accept and that has no push running. */
  fun retain(keep: (String) -> Boolean) = synchronized(this) {
    for (threadId in ArrayList(_states.value.keys)) if (!keep(threadId) && stateOf(threadId) !is PushState.Running) {
      asked.remove(threadId)
      set(threadId, PushState.Idle)
    }
  }
}
