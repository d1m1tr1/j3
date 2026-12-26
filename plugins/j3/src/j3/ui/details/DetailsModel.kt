package j3.ui.details

import j3.agents.AgentDefinitions
import j3.form
import j3.setup.SetupGroupView
import j3.threads.J3Thread
import j3.threads.Scratch
import j3.threads.TranscriptItem
import j3.threads.documentsOf
import j3.threads.lookAt
import j3.threads.threadDocuments
import j3.threads.visibleItems
import j3.ui.panel.ThreadPanelState
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/** What the window is asked to show: the thread in front as the panel knows it, or with none the project that is picked. */
data class DetailsAsk(
  val state: ThreadPanelState?, val setup: List<SetupGroupView>,
  /** The project of the filter of the thread list, and the one picked in this window. */
  val filter: String?, val picked: String?,
  /** The workspace of this window; null when it is not known. */
  val space: WindowSpace? = null,
)

/** The workspace [id] of a window, its [name], every workspace ([all]), and the projects its window has ([projects]). */
data class WindowSpace(val id: String, val name: String, val all: List<j3.workspaces.Workspace>, val projects: List<String> = emptyList())

/** The window's workspace [id] among [all], with [projectsOf] its projects. */
fun windowSpaceOf(id: String, all: List<j3.workspaces.Workspace>, projectsOf: () -> List<String>): WindowSpace {
  // A workspace that is no longer in the store lists no project: never those of the other workspaces.
  val space = all.firstOrNull { it.id == id } ?: return WindowSpace(id, id, all, emptyList())
  return WindowSpace(id, space.name, all, projectsOf())
}

/** The key of the message that started a turn, with the number of the turn. */
private val MESSAGE_KEY = Regex("^t(\\d+)-u$")

/** The agents' own commands for a terminal, by the id of the agent. */
private val AGENT_CLI = mapOf("claude" to "claude", "codex" to "codex")

/** The folders of the agents' setups in the home, by the id of the agent. */
private val AGENT_FOLDER = mapOf("claude" to ".claude", "codex" to ".codex")

/** Whether the folder a thread was fetched with ([fetched]) is the folder the panel shows for it ([panel]). */
internal fun sameFolder(fetched: String, panel: String): Boolean = fetched == panel

/** The setup files of [SETUP_FILES] that [folder] has, by name; null for a folder that cannot be asked. Never a file's content. */
internal fun setupFilesIn(folder: String): Set<String>? = try {
  val root = Path.of(folder)
  if (!Files.isDirectory(root)) null
  else SETUP_FILES.filterTo(HashSet()) { name ->
    try {
      // Asked so that a failure is told from an absence: a file that cannot be looked at is not called missing.
      Files.readAttributes(root.resolve(name), java.nio.file.attribute.BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS).isRegularFile
    }
    catch (_: java.nio.file.NoSuchFileException) {
      false
    }
  }
}
catch (_: IOException) {
  null
}
catch (_: SecurityException) {
  null
}
catch (_: java.nio.file.InvalidPathException) {
  null
}

/** The branch a repository is on, `detached at 3f2a9c1` for one that is on none, or null when git did not say. Runs git. */
internal fun branchNote(root: String): String? = try {
  val branch = j3.git.runGit(root, "symbolic-ref", "--short", "-q", "HEAD").takeIf { it.ok }?.output?.trim()?.takeIf { it.isNotEmpty() }
  branch ?: j3.git.runGit(root, "rev-parse", "--short=7", "HEAD").takeIf { it.ok }?.output?.trim()?.takeIf { it.matches(Regex("[0-9a-f]{7,40}")) }?.let { "detached at $it" }
}
catch (_: Exception) {
  null
}

/**
 * Makes [DetailsFacts] from the threads, the transcript and the disk. Everything here reads files or runs git:
 * never on the UI thread. [threads], [transcript] and the others are how it asks, so that a test asks them of nothing real.
 */
/** A path of a document shorter than this is shown whole ([lookAt]). */
private const val SHOWN_WHOLE = 200
private val LIMIT_CLOCK = java.time.format.DateTimeFormatter.ofPattern("HH:mm")

internal class DetailsModel(
  private val thread: (String) -> J3Thread?,
  private val threads: () -> List<J3Thread>,
  private val transcript: (String) -> List<TranscriptItem>,
  private val projects: () -> List<String>,
  private val repos: (String) -> List<j3.repos.Repo>,
  private val home: String = j3.userHome(),
  /** Where the notes of a thread are, by its id; null for nowhere. Names a path. */
  private val notes: (String) -> Path? = { null },
  /** The rows of the Artifacts window for a thread (reads its conversation and looks at files); null for none read. */
  private val artifacts: (J3Thread) -> List<j3.artifacts.ArtifactRow>? = { null },
  /** What the session of a thread says of its models and its mode; nothing for none. */
  private val choices: (J3Thread) -> ThreadChoices = { ThreadChoices() },
  /** What is known of the version that a thread runs; null for a caller that says none. */
  private val version: (J3Thread) -> VersionFacts? = { null },
  /** Whether the reviewer of a thread can review (reads a file); null for a thread that has none, and for a caller that does not look. */
  private val reviewer: (J3Thread) -> j3.review.ReviewFit? = { null },
  /** The background runs of a thread (`runs.json`); empty for a caller that does not read them. */
  private val runs: (String) -> List<j3.threads.RunRecord> = { emptyList() },
  /** The waiting messages of other threads (`waiting-messages.json`); empty for a caller that does not read them. */
  private val waitingFiles: (String) -> List<j3.threads.WaitingMessage> = { emptyList() },
  /** The changed files of the thread for Results › Files; null for a caller that does not read git. */
  private val changes: (J3Thread) -> j3.changes.ThreadChanges? = { null },
  /** Per-thread cleared cutoff for earlier tasks (turns <= cutoff are excluded). */
  private val clearedBeforeTurn: (String) -> Int = { 0 },
) {
  /** The findings of the last ended review that was looked at, with when it changed: its conversation can stand on disk, and Details looks every second. */
  @Volatile private var lastFindings: Triple<String, Long, Int?>? = null

  private fun findingsOf(review: J3Thread): Int? {
    val changed = review.lastEndAt ?: review.updatedAt
    lastFindings?.let { (id, at, count) -> if (id == review.id && at == changed) return count }
    return reviewFindings(visibleItems(transcript(review.id))).also { lastFindings = Triple(review.id, changed, it) }
  }

  fun facts(ask: DetailsAsk, nowMs: Long = System.currentTimeMillis()): DetailsFacts {
    val state = ask.state
    val shown = state?.let { thread(it.threadId) }
    if (state == null || shown == null) return withoutThread(ask)
    // The thread works in another folder than the panel says: it got its worktree since. Nothing is made of the
    // two together; the facts are made when the panel has caught up.
    if (!sameFolder(shown.workDir, state.folder)) return DetailsFacts(title = state.title, threadId = shown.id)
    val items = visibleItems(transcript(shown.id))
    val turns = j3.ui.chat.turnOf(items)
    val started = turns > 0 || !j3.ui.isDraft(shown)
    val folder = Path.of(shown.workDir)
    val documents = threadDocuments(documentsOf(items, shown.workDir), j3.threads.DOCUMENTS_LOOKED_AT).map { document ->
      val found = j3.threads.lookAtFile(folder, document.path)
      val look = found.look
      // One file is one row, however its path is spelled and however long it is: where it really is says which file it
      // is. A path that is not inside has no such place: shown cut it says too little, so the path as given does.
      (found.real ?: if (look.relative.length < SHOWN_WHOLE) look.relative else document.path) to DocumentRow(documentTitle(document.title, look.relative), look.relative, document.turn, look.state)
    }
      // A file the agent named in two ways is one file: the newest row of it stays. Counted after that.
      .distinctBy { it.first }.take(j3.threads.DOCUMENTS_LISTED).map { it.second }
    val agentId = j3.setup.devSetup?.takeIf { !System.getProperty("j3.home").isNullOrBlank() }?.first ?: shown.agentId
    val agent = AgentDefinitions.byId(shown.agentId)
    val worktree = shown.worktreePath
    val missing = if (worktree == null || state.scratch || ask.setup.isEmpty()) emptyList() else missingSetupFiles(setupFilesIn(shown.projectPath), setupFilesIn(worktree))
    val setup = if (ask.setup.isEmpty() || j3.ui.hasNoAgent(shown)) null else Setup(
      agent = detailsAgentName(agentId, AgentDefinitions.byId(agentId)?.name ?: agent?.name ?: shown.agentId), groups = ask.setup, used = usedSkills(items), missing = missing, summary = setupSummary(ask.setup),
      cli = AGENT_CLI[agentId], folder = AGENT_FOLDER[agentId]?.let { j3.setup.setupHome(System.getProperty("j3.home"), home).resolve(it) },
    )
    // By the number in the key of the message, as the label of a snapshot has it. After a turn was cut away, that
    // number is not the place of the turn among the turns that are shown.
    val messages = HashMap<Int, String>()
    for (item in items) {
      val turn = MESSAGE_KEY.find(item.key)?.groupValues?.get(1)?.toIntOrNull() ?: continue
      when (item) {
        is TranscriptItem.UserMessage -> messages[turn] = item.text.take(400)
        is TranscriptItem.FromThread -> if (!item.steer) messages[turn] = (if (item.j3) j3.threads.ownWordsLabel(item.text) else item.text).take(400)
        else -> {}
      }
    }
    val card = needsYou(shown, items, nowMs)
    val agents = j3.ui.threadAgents(shown, items) { AgentDefinitions.byId(it)?.name }
    val place = ask.space?.let { space -> SpacePlace(space.name, if (state.scratch) "" else alsoIn(shown.projectPath, space.id, space.all)) }
    val evidence = j3.ui.chat.evidenceRows(items, state.scripts, nowMs, live = shown.state == j3.threads.ThreadState.WORKING || shown.state == j3.threads.ThreadState.WAITING)
    val allThreads = threads()
    val reviewerFit = reviewer(shown)
    val threadChanges = if (started) changes(shown) else null
    val changesProblem = threadChanges?.problem
    val changedFiles = if (threadChanges != null && changesProblem == null) {
      threadChanges.files.map { ChangedFileRow(it.path, it.added, it.removed) }
    }
    else emptyList()
    val totalChangedCount = if (threadChanges != null && changesProblem == null) {
      threadChanges.files.size + threadChanges.notListed + threadChanges.unnamed
    }
    else 0
    val lineTotals = threadChanges?.let { j3.changes.lineTotals(it) }
    val workFiles = if (totalChangedCount > 0) {
      j3.threads.WorkFiles(totalChangedCount, lineTotals?.first ?: 0, lineTotals?.second ?: 0, totalsKnown = lineTotals != null)
    }
    else null
    val liveTurn = shown.state == j3.threads.ThreadState.WORKING || shown.state == j3.threads.ThreadState.WAITING
    val pick = shown.reviewer
    val matchingReviews = if (pick == null) emptyList() else allThreads.filter { it.reviewOf?.threadId == shown.id && it.agentId == pick.agent.id }
    val runningRev = matchingReviews.firstOrNull { it.state != j3.threads.ThreadState.SETTLED && (it.state == j3.threads.ThreadState.WORKING || it.state == j3.threads.ThreadState.WAITING) }
    val endedRev = matchingReviews.filter { it.outcome == j3.threads.TurnOutcome.DONE }.maxByOrNull { it.lastEndAt ?: it.updatedAt }
    val reviewThreadId = runningRev?.id ?: endedRev?.id
    val reviewTarget = shown.reviewOf?.let { rev ->
      val liveTitle = thread(rev.threadId)?.title ?: rev.title
      val count = if (shown.outcome == j3.threads.TurnOutcome.DONE) findingsOf(shown) else null
      ReviewTargetInfo(rev.threadId, liveTitle, count)
    }
    val work = threadWork(
      thread = shown,
      items = items,
      evidence = evidence,
      runs = runs(shown.id),
      waitingFiles = waitingFiles(shown.id),
      files = workFiles,
      reviewerFit = reviewerFit,
      reviews = allThreads,
      findings = ::findingsOf,
      threadTitle = { id -> thread(id)?.title },
      clearedBeforeTurn = clearedBeforeTurn(shown.id),
    )
    val noAgent = j3.ui.hasNoAgent(shown)
    val agentDisplay = if (noAgent) j3.ui.noAgentName() else detailsAgentName(shown.agentId, agent?.name ?: shown.agentId)
    val nowSec = nowMs / 1000
    val isLimited = j3.usage.isLimited(shown, nowSec)
    val limitNote = if (isLimited) {
      j3.usage.limitBanner(shown, agentDisplay, nowSec)?.text ?: "$agentDisplay's usage limit is reached"
    }
    else null
    val limitResetAt = if (isLimited) {
      shown.limitedUntil?.let { LIMIT_CLOCK.format(java.time.Instant.ofEpochSecond(it).atZone(java.time.ZoneId.systemDefault())) }
    }
    else null
    val failedProblem = if (shown.outcome == j3.threads.TurnOutcome.FAILED) {
      shown.problem?.takeIf { it.isNotBlank() } ?: "The turn failed."
    }
    else null
    return quietFacts(DetailsFacts(
      title = state.title, threadId = shown.id,
      agentId = if (noAgent) "" else shown.agentId,
      agentName = if (noAgent) agentDisplay else agent?.name ?: shown.agentId,
      needsYou = card,
      activity = activityHeader(shown, turns, started, nowMs),
      lastSaid = shown.lastSaid?.lineSequence()?.firstOrNull()?.let { j3.ui.chat.visible(j3.git.shownLine(it)) }?.takeIf { it.isNotBlank() },
      workspace = workspace(state, home, commandRows(state.scripts, emptyMap()), place),
      waits = shown.waits.filter { it.outcome == null }.map { WaitRow(it.id, j3.talk.waitTarget(it), it.startedAt, j3.ui.chat.githubLink(it.url), it.lastErrorAt != null) },
      now = nowBesideCard(now(shown, items, nowMs, evidence), card),
      documents = documents,
      // The notes of a thread that has started: read here, bounded, never through a link. Show a short preview of open items on request.
      notes = (if (started) notes(shown.id) else null)?.takeIf { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) }
        ?.let { file -> notesRow(j3.threads.readNotes(file), j3.threads.notesChangedIn(items, file.form()), shown.notesTold) },
      setup = setup,
      usage = usage(shown.usage, nowSec, agent?.usageCommand?.takeIf { started }, turns, agents),
      snapshots = snapshots(state.snapshots, messages, worktree != null),
      thread = threadRows(shown, agentDisplay, turns, nowMs, java.time.ZoneId.systemDefault(), started, choices(shown), agents, version(shown)?.let(::versionRow),
                          reviewer = null),
      started = started,
      artifacts = (if (started) artifacts(shown) else null)?.let { detailsArtifacts(it) },
      work = work,
      changedFiles = changedFiles,
      waitingBackgroundKeys = waitingBackgroundKeys(items, liveTurn),
      turnsWithoutUser = shown.autoContinueCount,
      reviewTarget = reviewTarget,
      reviewThreadId = reviewThreadId,
      reviewerSignIn = (reviewerFit as? j3.review.ReviewFit.No)?.why == j3.review.ReviewNo.SIGNED_OUT,
      failedProblem = failedProblem,
      isLimited = isLimited,
      limitNote = limitNote,
      limitResetAt = limitResetAt,
      limitScheduled = isLimited && shown.continueAt != null,
      outcome = shown.outcome,
      changesProblem = changesProblem,
      changesNotListed = if (changesProblem == null) (threadChanges?.notListed ?: 0) + (threadChanges?.unnamed ?: 0) else 0,
      currentTurn = maxEarlierTaskTurn(items),
      visit = shown.visit?.state,
    ))
  }

  /**
   * With no thread to show: the project of the chooser, else the one that was picked in this window, the only project
   * there is, or all of them as rows. The chooser goes before a pick made here earlier: the window never says
   * another project than the chooser.
   */
  private fun withoutThread(ask: DetailsAsk): DetailsFacts {
    val space = ask.space
    // The projects of the window's workspace when it is known; else every project of j3.
    val known = (space?.projects ?: projects()).map { j3.noEndSlash(it) }.distinct()
    val all = threads()
    fun name(path: String) = path.substringAfterLast('/').ifEmpty { path }
    fun of(path: String) = all.filter { !Scratch.isScratch(it.projectPath) && j3.noEndSlash(it.projectPath) == path }
    // A chooser that names no known project, as the one for threads with no project, shows no project in its place.
    // In a workspace, no project chosen is `All projects`: never one project in its place.
    // In a workspace the title bar alone chooses: a row pressed here chooses there too.
    val path = if (ask.filter != null) ask.filter.takeIf { it in known } else if (space != null) null else ask.picked?.takeIf { it in known } ?: known.singleOrNull()
    if (space != null) {
      val rows = known.map { project ->
        ProjectRow(project, name(project), j3.ui.projectColor(name(project)), spaceRowWords(of(project)), "", chosen = project == path)
      }
      val spaceFacts = SpaceFacts(space.name, rows)
      if (path == null) return DetailsFacts(title = "${space.name} · All projects", space = spaceFacts, footer = SPACE_FOOTER)
      return projectFacts(path, of(path)).let { project -> DetailsFacts(title = "${space.name} · ${project.name}", project = project, space = spaceFacts, footer = SPACE_FOOTER) }
    }
    if (path == null) {
      val rows = known.map { project -> threadCounts(of(project)).let { (said, dim) -> ProjectRow(project, name(project), j3.ui.projectColor(name(project)), said, dim) } }
      return DetailsFacts(title = if (rows.isEmpty()) "" else "${rows.size} projects", projects = rows, footer = NONE_FOOTER.takeIf { rows.isNotEmpty() })
    }
    val project = projectFacts(path, of(path))
    return DetailsFacts(title = projectTitle(project.name, j3.repos.repoCount(repos(path))), project = project, footer = NONE_FOOTER)
  }

  /** The project [path] with its [threads], its repositories and its commands. Asks git: off the UI thread. */
  private fun projectFacts(path: String, threads: List<J3Thread>): ProjectFacts {
    val found = repos(path)
    val branches = HashMap<String, String>()
    for (repo in found) if (repo.initialised) branchNote(repo.root)?.let { branches[repo.root] = it }
    val actions = try { j3.actions.ProjectActions.load(path) } catch (_: Exception) { null }
    val (said, dim) = threadCounts(threads)
    return ProjectFacts(
      path.substringAfterLast('/').ifEmpty { path }, path, j3.ui.panel.shortPath(path, home, max = 200), said, dim, repoRows(found, branches),
      commandRows(actions?.scripts.orEmpty(), emptyMap()), canEdit = Files.isDirectory(Path.of(path)), problem = actions?.problem,
    )
  }
}

/**
 * `Copy now`: copies the setup files [names] that the [project] folder has into the [worktree], under the rules of
 * [j3.worktrees.copyToWorktree]: regular files inside the project, no link followed, nothing written over. Only
 * names of [SETUP_FILES] are taken, whatever is asked for. Reads and writes files: not for the UI thread.
 */
internal fun copySetupFiles(project: String, worktree: String, names: List<String>): j3.worktrees.CopyResult =
  j3.worktrees.copyToWorktree(Path.of(project), Path.of(worktree), SETUP_FILES.filter { it in names })

/** What is said after `Copy now` when a file was not copied; null when there is nothing to say. Names only. */
fun copyNowProblem(result: j3.worktrees.CopyResult): String? =
  j3.worktrees.refusedNotice(result)
  ?: result.missing.takeIf { it.isNotEmpty() }?.let { gone -> "Not copied: ${gone.joinToString(", ")} ${if (gone.size == 1) "is" else "are"} no longer in the project folder." }

/**
 * `Always for this project`: writes the setup files [names] into the list of files for worktrees of the `j3.json`
 * of the [project] folder. Returns why nothing was written, or null. Reads and writes a file: not for the UI thread.
 */
internal fun alwaysCopySetupFiles(project: String, names: List<String>): String? =
  j3.actions.ProjectActions.addCopyPaths(project, SETUP_FILES.filter { it in names })

/** What is said after `Always for this project` wrote [count] names. */
fun alwaysSaid(count: Int): String =
  "${j3.actions.ProjectActions.FILE_NAME} now lists $count ${if (count == 1) "file" else "files"} to copy into each new worktree of this project."
