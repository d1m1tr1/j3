package j3.dev

import j3.agents.AgentDefinitions
import j3.projects.J3Projects
import j3.sessions.ThreadSessions
import j3.threads.ThreadState
import j3.threads.TranscriptItem
import j3.worktrees.CleanupItem
import j3.worktrees.CleanupResult
import j3.worktrees.CleanupCause
import j3.worktrees.WorktreeCleanupService
import j3.worktrees.WorktreeRoot
import j3.worktrees.cleanupLines
import j3.worktrees.realFolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/** The home of the dev build of the main checkout, beside the user's `.j3`. Another checkout's is `.j3-dev-<its name>`. */
internal const val DEV_HOME_NAME = ".j3-dev"

/** The name of a checkout's own dev home after `.j3-dev-`: small letters and digits, 1 to 32 of them. */
private val CHECKOUT_NAME = Regex("[a-z0-9]{1,32}")

/**
 * Why the dev commands that make or remove things do not run in this app; null when they can. They run only when
 * the `j3.home` property ([homeProperty]) is set and names a dev home in [userHome]: `.j3-dev`, or `.j3-dev-<name>`
 * of another checkout (`tools/dev-app.sh <checkout>`). The installed j3 has no such property and works in `.j3`.
 * [real] gives the folder a path names: a link to another home does not pass.
 */
internal fun devHomeProblem(homeProperty: String?, userHome: String, real: (String) -> String = ::realFolder): String? {
  if (homeProperty.isNullOrBlank()) return "the j3.home property is not set: this is not the dev home"
  val dev = Path.of(userHome, DEV_HOME_NAME).toString()
  val live = Path.of(userHome, ".j3").toString()
  val home = real(homeProperty)
  if (home == real(live) || home.startsWith(real(live) + "/")) return "the j3 home is the user's .j3"
  if (home == real(dev)) return null
  // Another checkout's own: named as such in the user's home, and that very folder.
  val asked = Path.of(homeProperty)
  val name = asked.fileName?.toString().orEmpty()
  if (asked.parent?.toString() == userHome && name.startsWith("$DEV_HOME_NAME-") && CHECKOUT_NAME.matches(name.removePrefix("$DEV_HOME_NAME-")) &&
      home == real(Path.of(userHome, name).toString())) return null
  return "the j3 home $homeProperty is not $dev or $dev-<checkout>"
}

/** The dev commands that make threads, folders or pictures of their own: they run in the dev home only. The word before the first space names a command. */
internal val DEV_HOME_ONLY: Set<String> = setOf("kit-gallery", "bars-shots", "settings-shots", "thread-list-a", "attachment-outside", "p7k", "p7l", "p7m", "p8a", "p8b", "p8c", "p8d", "p9", "palette", "p11-archive", "p11-gone", "p11-pulls", "p11-ship", "p11-review", "m5-html", "m6-copy", "p11-artifacts", "readme-shot", "pulls-rows", "pulls-none", "changes-turn", "changes-empty", "changes-more", "changes-grouped", "changes-amend", "changes-long", "threads-filter-on", "threads-scroll", "tab-icons", "background", "background-shots", "background-real",
                                               "own-turn", "own-turn-shots", "own-turn-real", "own-turn-real-supervised", "tab-line", "pictures", "subagents", "subagents-shots", "subagents-real", "worklog-shots",
                                               "panels-artifacts", "panels-details", "files-calm", "files-calm-own", "files-keep", "files-terminal", "files-shots", "model-start", "model-check-real",
                                               "mermaid-shots", "codex-background-real", "codex-background", "codex-background-shots", "split-halves", "top-bar-column",
                                               "browser-shots", "browser-pass", "browser-hand", "page-size-trial", "links-tabs-trial", "usage-shots", "tooltip-edge", "versions-shots", "versions-run", "versions-state", "fluent-run", "adapters", "visit-real", "visit-real-finish")

/** Why the dev [command] does not run in this app ([devHomeProblem]); null when it can, and for a command that is not of [DEV_HOME_ONLY]. */
internal fun devOnlyProblem(command: String, homeProperty: String?, userHome: String, real: (String) -> String = ::realFolder): String? =
  if (command.substringBefore(' ') in DEV_HOME_ONLY) devHomeProblem(homeProperty, userHome, real) else null

/** Whether [path] is [folder] or lies in it, under whatever name the two are reached. */
internal fun liesIn(path: String, folder: String): Boolean = realFolder(path).let { it == realFolder(folder) || it.startsWith(realFolder(folder) + "/") }

/**
 * The threads a dev run left that no dev command recorded: the app itself makes the new-thread tab of a project that
 * has had no thread, as it does for the user. Such a thread is the run's to remove when this is the dev home
 * ([inDevHome]), its project is a folder in that home ([inHome]), it never started, and it is [untouched]: nothing
 * was said or drafted in it, as far as the disk can be read ([onlyItsRecord]).
 * Anywhere else, and for any other thread, nothing is named.
 */
internal fun strayDevThreads(
  threads: List<j3.threads.J3Thread>, recorded: Set<String>, inDevHome: Boolean, inHome: (String) -> Boolean, untouched: (String) -> Boolean,
): List<j3.threads.J3Thread> =
  if (!inDevHome) emptyList()
  else threads.filter { it.id !in recorded && !j3.projects.threadStarted(it) && it.worktreePath == null && inHome(it.projectPath) && untouched(it.id) }

/**
 * Whether the folder a thread is kept in holds its record (`thread.json`) and nothing else: no conversation, no
 * draft, nothing attached. A folder that is not there or cannot be listed says nothing, and that is not "untouched".
 */
internal fun onlyItsRecord(folder: Path): Boolean = try {
  java.nio.file.Files.isDirectory(folder, java.nio.file.LinkOption.NOFOLLOW_LINKS) &&
  java.nio.file.Files.list(folder).use { entries -> entries.allMatch { it.fileName.toString() == "thread.json" } }
}
catch (_: java.io.IOException) {
  false
}

/**
 * The threads [threads] that `dev-clean` removes after the ones it [removed] by their record. In the dev home
 * ([inDevHome]) that is every other thread whose repository and folder lie in the dev home ([inHome]): only dev
 * builds open the dev home, so each such thread is a dev run's, also one that no record names (two dev apps on one
 * dev home leave such a thread). A thread of a repository outside it stays: its deletion would remove its
 * checkpoints from that repository. Outside the dev home, none.
 */
internal fun leftoverDevThreads(threads: List<j3.threads.J3Thread>, removed: Set<String>, inDevHome: Boolean, inHome: (String) -> Boolean): List<j3.threads.J3Thread> =
  if (!inDevHome) emptyList() else threads.filter { it.id !in removed && inHome(it.projectPath) && inHome(it.workDir) }

/**
 * Whether the dev [folder] must stay: a thread that is left ([threads]) has its repository or its folder in it, or a
 * worktree that was [kept] (repository to path) belongs to it or lies in it. [inside] says whether a path is a folder
 * or lies in it.
 */
internal fun folderInUse(folder: String, threads: List<j3.threads.J3Thread>, kept: List<Pair<String, String>>, inside: (String, String) -> Boolean): Boolean =
  threads.any { inside(it.projectPath, folder) || inside(it.workDir, folder) } || kept.any { (repository, path) -> inside(repository, folder) || inside(path, folder) }

/**
 * Whether the note of a dev worktree may go after [remove] ran: only when it removed the worktree. When it answers
 * false, git still lists the worktree. When it throws, [failed] gets the error and the worktree is not removed either.
 */
internal fun noteMayGo(failed: (Exception) -> Unit = {}, remove: () -> Boolean): Boolean =
  try {
    remove()
  }
  catch (e: Exception) {
    com.intellij.diagnostic.rethrowControlFlowException(e)
    failed(e)
    false
  }

/** The threads among [threads] that a dev command [recorded]: removed in the dev home only ([inDevHome]). */
internal fun recordedDevThreads(threads: List<j3.threads.J3Thread>, recorded: Set<String>, inDevHome: Boolean): List<j3.threads.J3Thread> =
  if (!inDevHome) emptyList() else threads.filter { it.id in recorded }

/**
 * Removes the stray [thread] as one step. Its tab closes ([closeTab]). The draft that the close wrote is on the
 * disk ([draftWritten]). Then [deleteIf] asks about the thread as it is now and deletes it, with nothing between:
 * it goes only if it is still in the project it was listed in and still a [stray]. False when it stays.
 */
internal suspend fun removeStray(
  thread: j3.threads.J3Thread, closeTab: suspend () -> Unit, draftWritten: suspend () -> Unit,
  deleteIf: ((j3.threads.J3Thread) -> Boolean) -> Boolean, stray: (j3.threads.J3Thread) -> Boolean,
): Boolean {
  closeTab()
  draftWritten()
  return deleteIf { now -> now.projectPath == thread.projectPath && stray(now) }
}

/** One of the three worktrees of the command. [label] is `a`, `b` or `c`. */
private class Made(val label: String, val threadId: String, val path: String, val branch: String)

/**
 * A clean-up of real worktrees, from the making to the removal, through the services the UI uses. In the dev home
 * only ([devHomeProblem]), in the dev repository only ([repository] makes it; [madeByDev] says that a dev command
 * made it). Three Replay threads get a worktree each: `a` with nothing of its own, `b` with an untracked file, `c`
 * with a commit that only its branch has. All are settled. The clean-up is asked for its plan, then it runs for the
 * worktrees it offered, then the thread of `b` is deleted and the plan is asked for again.
 *
 * The lines for the log, all at the end: the script that drives the app takes the first line for the end of a command.
 */
internal suspend fun worktreeCleanReal(repository: () -> String, madeByDev: () -> Boolean, remember: (String) -> Unit): List<String> {
  val name = "j3 dev worktree-clean-real"
  devHomeProblem(System.getProperty("j3.home"), System.getProperty("user.home"))?.let { return listOf("$name: not run: $it") }
  val home = j3.J3Paths.home().toString()
  if (!liesIn(WorktreeRoot.current().toString(), home)) return listOf("$name: not run: worktrees are made in ${WorktreeRoot.current()}, outside the dev home")
  val repo = withContext(Dispatchers.IO) { repository() }
  if (!madeByDev() || !liesIn(repo, home)) return listOf("$name: not run: the dev repository was not made by a dev command")

  val lines = ArrayList<String>()
  val errors = ArrayList<String>()
  val sessions = ThreadSessions.getInstance()
  val store = sessions.store
  val cleanup = WorktreeCleanupService.getInstance()
  fun git(dir: String, vararg args: String) = j3.git.runProcess(dir, listOf("git", "-c", "user.name=j3", "-c", "user.email=j3@example.invalid") + args, 30)

  J3Projects().add(repo)
  val made = ArrayList<Made>()
  for (label in listOf("a", "b", "c")) {
    val thread = store.create(repo, AgentDefinitions.replay.id, null, "clean-real $label", wantsWorktree = true)
    remember(thread.id)
    val session = sessions.get(thread.id)
    // Asked before each worktree is made: the folder it is made in must be a folder of the dev home, not a link out of it.
    val parent = WorktreeRoot.current().resolve(Path.of(repo).fileName.toString()).toString()
    if (!liesIn(parent, home)) {
      lines += "$name: $label: not made: worktrees would be made in ${realFolder(parent)}, outside the dev home"
      errors += "$label has no worktree"
      continue
    }
    // The first turn makes the worktree, as for any thread, and starts the agent in it.
    session.send("pwd")
    // A second turn in `a`: its session has a connection in the folder when the clean-up comes.
    if (label == "a") session.send("count")
    session.awaitSnapshots()
    val after = store.get(thread.id)
    val path = after?.worktreePath
    val branch = after?.branch
    if (path == null || branch == null || !liesIn(path, home)) {
      lines += "$name: $label: no worktree in the dev home was made: path=$path branch=$branch"
      errors += "$label has no worktree"
      continue
    }
    withContext(Dispatchers.IO) {
      if (label == "b") Files.writeString(Path.of(path, "uncommitted.txt"), "not committed\n")
      if (label == "c") {
        Files.writeString(Path.of(path, "committed.txt"), "only on this branch\n")
        if (!git(path, "add", "-A").ok || !git(path, "commit", "-q", "-m", "only here").ok) errors += "c: the commit failed"
      }
    }
    made += Made(label, thread.id, realFolder(path), branch)
    lines += "$name: made $label: thread=${thread.id.take(8)} path=$path branch=$branch connection=${session.connectionFolder?.let { realFolder(it) == realFolder(path) }}"
  }
  for (one in made) store.update(one.threadId) { it.copy(state = ThreadState.SETTLED) }

  fun labelOf(item: CleanupItem) = made.firstOrNull { it.path == realFolder(item.worktree.path) }?.label
  fun planLines(step: String, items: List<CleanupItem>) {
    val shown = cleanupLines(items)
    lines += "$name: $step: ${shown.remove.size} offered for removal, ${shown.keep.size} kept"
    for (item in items) {
      val label = labelOf(item) ?: continue
      val text = cleanupLines(listOf(item))
      lines += "$name: $step: $label " + when {
        item.gone -> "is gone"
        item.keep == null -> "offered for removal: ${text.remove.single()}"
        else -> "kept: ${text.keep.single()}"
      }
    }
  }

  val plan = cleanup.plan()
  planLines("plan", plan)
  val offered = plan.filter { it.keep == null && !it.gone && labelOf(it) != null }

  // As the Worktrees page does it after the question: only what was shown for removal, one worktree at a time here.
  val tookMs = HashMap<String, Long>()
  val results = HashMap<String, CleanupResult>()
  var last: List<CleanupResult> = emptyList()
  for (item in offered) {
    val from = System.nanoTime()
    last = cleanup.clean(CleanupCause.entries.toSet(), only = setOf(item.worktree.path))
    val label = labelOf(item)!!
    tookMs[label] = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - from)
    last.firstOrNull { it.item.worktree.path == item.worktree.path }?.let { results[label] = it }
  }
  if (offered.isEmpty()) last = cleanup.clean(CleanupCause.entries.toSet(), only = emptySet())
  for (result in last) labelOf(result.item)?.let { results.putIfAbsent(it, result) }

  val listed = withContext(Dispatchers.IO) { git(repo, "worktree", "list", "--porcelain").output.lines().filter { it.startsWith("worktree ") }.map { realFolder(it.removePrefix("worktree ")) } }
  val removed = ArrayList<String>()
  val kept = ArrayList<String>()
  var branches = 0
  for (one in made) {
    val result = results[one.label]
    val folder = withContext(Dispatchers.IO) { Files.exists(Path.of(one.path), java.nio.file.LinkOption.NOFOLLOW_LINKS) }
    val branch = withContext(Dispatchers.IO) { git(repo, "show-ref", "--verify", "--quiet", "refs/heads/${one.branch}").ok }
    val inList = one.path in listed
    val thread = store.get(one.threadId)
    val notice = store.transcript(one.threadId).filterIsInstance<TranscriptItem.Notice>().lastOrNull()?.text
    val why = result?.problem ?: result?.item?.keep
    lines += "$name: result ${one.label}: removed=${yesNo(result?.removed == true)} folder exists=${yesNo(folder)} branch exists=${yesNo(branch)} git worktree list names it=${yesNo(inList)} " +
             "took=${tookMs[one.label]?.let { "$it ms" } ?: "not asked"}" + (why?.let { " reason=[$it]" } ?: "")
    lines += "$name: thread ${one.label}: state=${thread?.state} worktreePath=${thread?.worktreePath} wantsWorktree=${thread?.wantsWorktree} branch=${thread?.branch} workDir=${thread?.workDir} notice=[$notice]"
    if (branch) branches++ else errors += "${one.label}: its branch is gone"
    when {
      result == null -> errors += "${one.label}: the clean-up did not name it"
      result.removed -> {
        removed += one.label
        if (folder) errors += "${one.label}: said removed, and its folder exists"
        if (inList) errors += "${one.label}: said removed, and git lists it"
        if (thread?.worktreePath != null) errors += "${one.label}: said removed, and its thread names it"
        result.problem?.let { errors += "${one.label}: $it" }
      }
      else -> {
        kept += "${one.label}: ${why ?: "no reason"}"
        if (!folder || !inList) errors += "${one.label}: kept, and its folder or its entry in git is gone"
        if (thread?.worktreePath == null) errors += "${one.label}: kept, and its thread does not name it"
        // Offered and then not removed.
        if (one.label in tookMs) errors += "${one.label}: offered and not removed: $why"
      }
    }
  }

  // The thread of `b` goes, as Delete does it: its worktree is noted, and the note is what the clean-up has of it.
  made.firstOrNull { it.label == "b" }?.let { b ->
    sessions.closeAndDelete(b.threadId)?.join()
    if (store.get(b.threadId) != null) errors += "b: its thread was not deleted"
    val again = cleanup.plan()
    planLines("plan after b's thread was deleted", again)
    val item = again.firstOrNull { labelOf(it) == "b" }
    if (item == null || item.keep == null || item.worktree.cause != CleanupCause.DELETED) errors += "b: not kept as the worktree of a deleted thread"
  }

  for (error in errors) lines += "$name: error: $error"
  lines += "$name: removed=$removed kept=$kept branches kept=$branches errors=${errors.size}"
  return lines
}

private fun yesNo(value: Boolean) = if (value) "yes" else "no"

/**
 * Whether [folder] is the folder of output files that the dev command `background` made in the j3 home [home], so
 * that the command may write there and the clean-up may remove it. [marked] says that the command left its mark in
 * this home: without the mark the folder is somebody else's. The real path of the folder must be
 * `<real home>/run/background`: a link at `run`, or at the folder, leads into another home and is refused. A folder
 * that is not there yet is taken by the real path of what is there of it. A path that cannot be read is refused.
 */
internal fun backgroundFixturesAreOurs(folder: java.nio.file.Path, home: java.nio.file.Path, marked: Boolean): Boolean {
  if (!marked) return false
  return try {
    val wanted = home.toRealPath().resolve("run").resolve("background")
    var there = folder
    val missing = ArrayDeque<java.nio.file.Path>()
    while (!java.nio.file.Files.exists(there, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
      missing.addFirst(there.fileName ?: return false)
      there = there.parent ?: return false
    }
    missing.fold(there.toRealPath()) { real, name -> real.resolve(name) } == wanted
  }
  catch (_: java.io.IOException) {
    false
  }
}
