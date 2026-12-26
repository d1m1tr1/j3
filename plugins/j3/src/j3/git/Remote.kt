package j3.git

import j3.worktrees.WorktreeManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.net.URLEncoder

/** How a branch stands against [base]: commits it has that the base has not, and the other way round. */
data class BranchState(val ahead: Int, val behind: Int, val base: String)

/** `2 ahead, 0 behind main`, or `0 ahead, 0 behind the start (feebd708)`; empty when the state is not known. */
fun branchStateText(state: BranchState?): String = if (state == null) "" else "${state.ahead} ahead, ${state.behind} behind ${state.base}"

/**
 * A remote address as it is shown: without the user name and password it may carry, and without anything after a
 * `?` or a `#`, where a token can ride. Only the place is left.
 */
fun shownRemote(url: String): String = url.trim().replace(Regex("://[^@/\\s]*@"), "://").replace(Regex("[?#]\\S*"), "")

/** [text] of git with every address in it cut down as [shownRemote] does. */
internal fun withoutSecrets(text: String): String = text.replace(Regex("://[^@/\\s']*@"), "://").replace(Regex("[?#][^\\s']*"), "")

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

  /** The branch was pushed. [warning] says what else j3 found, and is shown with the success. */
  data class Warned(val warning: String) : PushResult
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

/** Exactly what a push would do: the [branch] it sends, to which [remote], at which address ([url], without the user name). */
data class PushTarget(val remote: String, val url: String, val branch: String)

/**
 * A push that can run, or why none can. [address] is the remote's address as git has it. It never holds a password
 * or a token: [pushPlan] refuses such an address ([carriesSecret]).
 */
sealed interface PushPlan {
  data class Ready(val target: PushTarget, val address: String) : PushPlan
  data class Refused(val reason: String) : PushPlan
}

private val SSH_SCHEMES = setOf("ssh", "git+ssh", "ssh+git")
private val PLAIN_SCHEMES = SSH_SCHEMES + setOf("file", "git")

/**
 * Why j3 does not push to [url]: the address holds a password, or something that can be a token. Null for an address
 * that holds neither. The user name of an SSH address is no secret. A name in any other address can be a token, and
 * so can anything after a `?` or a `#`.
 */
internal fun secretIn(url: String): String? {
  // `<helper>::<address>` hands the address to a helper: what counts is the address.
  val address = url.trim().replace(Regex("^(?:[A-Za-z0-9][A-Za-z0-9+.-]*::)+"), "")
  val match = Regex("^([A-Za-z][A-Za-z0-9+.-]*)://([^/?#]*)(.*)$", RegexOption.DOT_MATCHES_ALL).matchEntire(address) ?: return null
  val scheme = match.groupValues[1].lowercase()
  val authority = match.groupValues[2]
  if ('@' in authority) {
    if (':' in authority.substringBeforeLast('@')) return "The remote's address contains a password. j3 does not push with it; use a credential helper or SSH."
    if (scheme !in SSH_SCHEMES) return MAY_HOLD_TOKEN
  }
  if (scheme !in PLAIN_SCHEMES && match.groupValues[3].any { it == '?' || it == '#' }) return MAY_HOLD_TOKEN
  return null
}

private const val MAY_HOLD_TOKEN =
  "The remote's address may contain a token. j3 does not push with it; take the user name and anything after ? or # out of the address, and use a credential helper or SSH."

/** Whether [url] holds something that lets one sign in. */
internal fun carriesSecret(url: String): Boolean = secretIn(url) != null

/**
 * What pushing the thread's branch [branch] from [workDir] would do. Reading only. A push is planned only for the
 * branch the folder is on, and only to a remote named `origin` that is already there. An address with a password or
 * a token is refused, and the answer does not hold it.
 */
internal fun pushPlan(workDir: String, branch: String, environment: Map<String, String> = emptyMap()): PushPlan {
  try {
    if (!isRepositoryTop(workDir, environment)) return PushPlan.Refused("${j3.shownFullPath(workDir)} is not a git repository.")
    val head = runGit(workDir, "symbolic-ref", "--short", "-q", "HEAD", extraEnvironment = environment)
    if (!head.ok || head.output.isEmpty()) return PushPlan.Refused("The folder is not on a branch, so there is nothing to push.")
    if (head.output != branch) return PushPlan.Refused("The folder is on the branch ${head.output}, not on the thread's branch $branch. Nothing was pushed.")
    val addresses = pushAddresses(workDir, environment) ?: return PushPlan.Refused("This repository has no remote named origin. j3 does not add one.")
    addresses.firstNotNullOfOrNull { secretIn(it) }?.let { return PushPlan.Refused(it) }
    // Only one place can be shown, so only one is pushed to.
    val address = addresses.singleOrNull() ?: return PushPlan.Refused("The remote origin sends a push to more than one address. j3 pushes to one address only.")
    return PushPlan.Ready(PushTarget("origin", shownRemote(address), branch), address)
  }
  catch (_: GitUnavailable) {
    return PushPlan.Refused("git was not found.")
  }
}

/**
 * `owner/name` of the repository on github.com that `origin` of [workDir] pushes to: the one a pull request goes to
 * (ruling 13). Null when there is no such remote, it pushes to more than one place, its address holds a secret, or
 * it is not on github.com. Reading only; runs git: not for the UI thread.
 */
internal fun originSlug(workDir: String, environment: Map<String, String> = emptyMap()): String? = try {
  pushAddresses(workDir, environment)?.singleOrNull()?.takeIf { secretIn(it) == null }?.let { j3.pulls.repoSlug(it) }
}
catch (_: GitUnavailable) {
  null
}

/**
 * Whether [workDir] is the top of a git repository, asked of git with [environment] as every other git of a push
 * plan is: in a dev home no configuration of the user's is read here either.
 */
private fun isRepositoryTop(workDir: String, environment: Map<String, String>): Boolean {
  val path = java.nio.file.Path.of(workDir)
  if (!java.nio.file.Files.isDirectory(path)) return false
  val top = runGit(workDir, "rev-parse", "--show-toplevel", extraEnvironment = environment)
  if (!top.ok || top.output.isEmpty()) return false
  return try {
    java.nio.file.Path.of(top.output).toRealPath() == path.toRealPath()
  }
  catch (_: java.io.IOException) {
    false
  }
}

/** Every address a push to `origin` goes to, as git has them; null when there is no such remote. */
private fun pushAddresses(workDir: String, environment: Map<String, String>): List<String>? {
  val urls = runGit(workDir, "remote", "get-url", "--push", "--all", "origin", extraEnvironment = environment)
  return urls.takeIf { it.ok }?.output?.lines()?.map { it.trim() }?.filter { it.isNotEmpty() }?.takeIf { it.isNotEmpty() }
}

/**
 * Pushes the commit that [branch] is at from [workDir] to the branch of the same name at [address], the address the
 * user was shown. Only when `origin` sends to [address] and nowhere else. Never with force: a push that the remote
 * rejects is reported. Only the branch is sent: no tags and no submodules, whatever the repository is set up to send.
 *
 * git gets the address itself, not the name `origin`: what `origin` means can change after j3 looked. The address is
 * given under a name made for this one push, with rules that turn that name into [address]. No rule of the
 * repository can then send the push somewhere else: git takes the rule that covers the most of a name, and no rule
 * can cover more of a name that nobody knew. When the push is done and `origin` is still [address], `origin` is
 * made the upstream of the branch, as `git push -u` does.
 *
 * The push does not take the folder's turn among the git commands ([oneGitAtATime]): it talks to a network for up to
 * [timeoutSeconds], and it reads the repository without changing the working tree.
 */
internal fun pushBranch(
  workDir: String, branch: String, address: String, timeoutSeconds: Long = PUSH_TIMEOUT_SECONDS, environment: Map<String, String> = emptyMap(),
  /** For tests: runs after `origin` was looked at and before git pushes. */
  beforePush: () -> Unit = {},
  /** For tests: runs after j3 read the tracking ref and before it writes it. */
  betweenReadAndWrite: () -> Unit = {},
): PushResult {
  secretIn(address)?.let { return PushResult.Refused(it) }
  val commit: String
  val heads: Heads
  val run = try {
    val now = pushAddresses(workDir, environment) ?: return PushResult.Refused("This repository has no remote named origin. j3 does not add one.")
    if (now != listOf(address)) {
      return PushResult.Refused("The remote origin is not what was shown any more. Press Push again to see where the push goes.")
    }
    commit = runGit(workDir, "rev-parse", "--verify", "--quiet", "refs/heads/$branch^{commit}", extraEnvironment = environment)
               .takeIf { it.ok }?.output?.takeIf { COMMIT_ID.matches(it) }
             ?: return PushResult.Refused("The branch $branch has no commit to push.")
    beforePush()
    val name = "j3-confirmed://${java.util.UUID.randomUUID()}/"
    // A remote made for this push, with the made-up address and no fetch mapping. Since git 2.56 a push writes the tracking
    // ref of the remote it goes to, through that remote's fetch mapping: with none, git writes no tracking ref at all.
    val remote = "j3-push-${java.util.UUID.randomUUID()}"
    heads = localHeads(workDir, environment)
    heads.problem?.let { return PushResult.Refused("j3 could not read the local branches, so it did not push: $it") }
    // git's own words are read to tell why a push was refused: they are asked for in English.
    runProcess(
      workDir, listOf("git", "push", "--no-follow-tags", "--recurse-submodules=no", remote, "$commit:refs/heads/$branch"), timeoutSeconds,
      mapOf("GIT_TERMINAL_PROMPT" to "0", "LANGUAGE" to "en") + environment +
      withConfig(environment, "remote.$remote.url" to name, "url.$address.insteadOf" to name, "url.$address.pushInsteadOf" to name),
    )
  }
  catch (_: GitUnavailable) {
    return PushResult.Refused("git was not found.")
  }
  val warnings = ArrayList<String>()
  // No push moves a local branch. One that moved anyway is told, with what the push did.
  try {
    val after = localHeads(workDir, environment)
    if (after.problem != null) warnings += "j3 could not check that no other local branch changed: ${after.problem}"
    else {
      val before = heads.refs!!
      val changed = (before.keys + after.refs!!.keys).sorted().mapNotNull { name ->
        when {
          name !in before -> "$name (added)"
          name !in after.refs -> "$name (deleted)"
          before[name] != after.refs[name] -> "$name (moved)"
          else -> null
        }
      }
      if (changed.isNotEmpty()) warnings += "Another local branch changed during the push: ${changed.joinToString(", ")}."
    }
  }
  catch (_: GitUnavailable) {
    warnings += "j3 could not check that no other local branch changed: git was not found."
  }
  if (run.ok) {
    try {
      makeOriginUpstream(workDir, branch, address, commit, environment, betweenReadAndWrite)?.let { warnings += it }
    }
    catch (_: GitUnavailable) {
    }
  }
  if (!run.ok) return pushResult(1, run.output + "\n" + run.errors).let { failed ->
    if (warnings.isEmpty() || failed !is PushResult.Refused) failed else PushResult.Refused(failed.reason + " " + warnings.joinToString(" "))
  }
  return if (warnings.isEmpty()) PushResult.Done else PushResult.Warned("The branch was pushed. ${warnings.joinToString(" ")}")
}

/** The local branches with their commits, or why they could not be read. */
private class Heads(val refs: Map<String, String>?, val problem: String?)

private fun localHeads(workDir: String, environment: Map<String, String>): Heads {
  val run = runGit(workDir, "for-each-ref", "--format=%(refname) %(objectname)", "refs/heads", extraEnvironment = environment)
  if (!run.ok) return Heads(null, run.reason())
  return Heads(run.output.lines().filter { it.isNotBlank() }.associate { it.substringBefore(' ') to it.substringAfter(' ') }, null)
}

/**
 * The variables that give one git command the settings [pairs] on top of the ones it gets through its environment
 * already. Unlike `-c`, a key given this way may hold a `=`.
 */
private fun withConfig(environment: Map<String, String>, vararg pairs: Pair<String, String>): Map<String, String> {
  val already = (environment["GIT_CONFIG_COUNT"] ?: System.getenv("GIT_CONFIG_COUNT"))?.toIntOrNull()?.takeIf { it > 0 } ?: 0
  val variables = LinkedHashMap<String, String>()
  pairs.forEachIndexed { index, (key, value) ->
    variables["GIT_CONFIG_KEY_${already + index}"] = key
    variables["GIT_CONFIG_VALUE_${already + index}"] = value
  }
  variables["GIT_CONFIG_COUNT"] = (already + pairs.size).toString()
  return variables
}

/**
 * Records what `git push -u origin` records after a push of [commit] to [address]: `origin` is the upstream of
 * [branch], and the branch of `origin` is at [commit]. Nothing is recorded when `origin` does not send to [address]
 * any more: the push did not go to what `origin` is now.
 */
private fun makeOriginUpstream(workDir: String, branch: String, address: String, commit: String, environment: Map<String, String>, betweenReadAndWrite: () -> Unit = {}): String? {
  if (pushAddresses(workDir, environment) != listOf(address)) return null
  var problem: String? = null
  // The branch of the remote is written only where git itself keeps it by default.
  val fetch = runGit(workDir, "config", "--get-all", "remote.origin.fetch", extraEnvironment = environment)
  if (fetch.ok && "+refs/heads/*:refs/remotes/origin/*" in fetch.output.lines().map { it.trim() }) {
    val ref = "refs/remotes/origin/$branch"
    // Each step names the value it read: a ref that someone else changed meanwhile is not overwritten.
    val symbolic = runGit(workDir, "symbolic-ref", "-q", ref, extraEnvironment = environment).takeIf { it.ok }?.output
    val old = runGit(workDir, "for-each-ref", "--format=%(objectname)", ref, extraEnvironment = environment).output.takeIf { symbolic == null }.orEmpty()
    betweenReadAndWrite()
    val none = "0".repeat(commit.length)
    val first = if (symbolic != null) runGit(workDir, "update-ref", "--no-deref", "--stdin", extraEnvironment = environment, stdin = "start\nsymref-delete $ref $symbolic\ncommit\n".toByteArray()) else null
    val wrote = if (first != null && !first.ok) first
                else runGit(workDir, "update-ref", "--no-deref", "--stdin", extraEnvironment = environment, stdin = "start\nupdate $ref $commit ${old.ifEmpty { none }}\ncommit\n".toByteArray())
    if (!wrote.ok) problem = "The ref $ref was changed by someone else, so it is not set: ${wrote.reason()}"
  }
  runGit(workDir, "config", "branch.$branch.remote", "origin", extraEnvironment = environment)
  runGit(workDir, "config", "branch.$branch.merge", "refs/heads/$branch", extraEnvironment = environment)
  return problem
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
      showGit(workDir, "show-ref", "--verify", "--hash", "refs/heads/$name").takeIf { it.ok }?.output?.takeIf { COMMIT_ID.matches(it) }
    }
    val base = branchCommit ?: baseCommit?.takeIf { COMMIT_ID.matches(it) } ?: return null
    val counted = showGit(workDir, "rev-list", "--left-right", "--count", "$base...HEAD", "--")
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
  /** [workDir] is the repository the push would run in. */
  data class Asking(val target: PushTarget, val workDir: String = "") : PushState
  data class Running(val target: PushTarget) : PushState

  /** [link] is the page where a pull request can be opened, when the remote is one j3 knows. */
  data class Pushed(val target: PushTarget, val link: String?, val warning: String? = null) : PushState
  data class Failed(val reason: String) : PushState
}

/**
 * The pushes of the threads. A push takes two acts of the user: [ask] works out what a push would do and shows it,
 * [confirm] runs exactly that. One push per thread runs at a time. [plan] and [push] run git: [ask] and [confirm]
 * are not for the UI thread.
 */
class Pushes(
  private val plan: (workDir: String, branch: String) -> PushPlan,
  /** [address] is the remote's address that the user was shown, as git has it. It holds no password and no token. */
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
          set(threadId, PushState.Asking(planned.target, workDir))
        }
        is PushPlan.Refused -> {
          asked.remove(threadId)
          set(threadId, PushState.Failed(planned.reason))
        }
      }
    }
  }

  /** Runs the push that [ask] showed, and no other. Does nothing when none is shown, or when one runs. */
  fun confirm(threadId: String, shown: PushState.Asking? = null) {
    val mine = synchronized(this) {
      if (stateOf(threadId) !is PushState.Asking) return
      // The user confirmed [shown]: a push that was asked for since, from another repository or to another place, is not that one.
      if (shown != null && (stateOf(threadId) != shown || asked[threadId]?.workDir != shown.workDir)) return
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
        is PushResult.Warned -> PushState.Pushed(target, compareUrl(mine.ready.address, target.branch, mine.base), result.warning)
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
