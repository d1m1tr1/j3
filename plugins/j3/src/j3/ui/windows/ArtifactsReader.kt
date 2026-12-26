package j3.ui.windows

import j3.artifacts.ArtifactFacts
import j3.artifacts.ArtifactPlace
import j3.artifacts.ArtifactRow
import j3.artifacts.artifactFacts
import j3.artifacts.artifactsOf
import j3.artifacts.threadsOf
import j3.form
import j3.threads.DocState
import j3.threads.J3Thread
import j3.threads.ThreadStore
import j3.threads.visibleItems
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/** What one look of the window read: the [rows], and for each thread whose page links were more than it takes, its id and the line that says so. */
internal data class ArtifactsRead(val rows: List<ArtifactRow>, val more: List<Pair<String, String>>)

/** The most threads whose conversations are read for one look of the window: the newest. */
internal const val ARTIFACT_THREADS_MAX = 200

/** How long what was read of a thread that did not change is kept: a file can go without the thread changing. */
private const val KEPT_MS = 20_000L

/**
 * Reads what the Artifacts window shows from what j3 already has: the conversations, the notes and the projects'
 * `j3.json`. Nothing is written and nothing is kept on disk. It reads files: not for the UI thread.
 */
internal class ArtifactsReader(
  private val store: ThreadStore, private val clock: () -> Long = System::currentTimeMillis, private val deleting: (String) -> Boolean = { false },
  /** The hosts whose links are pages (Settings › Artifacts). */
  private val hosts: () -> List<String> = { runCatching { j3.settings.J3SettingsService.getInstance().values.value.artifactHosts }.getOrDefault(j3.artifacts.DEFAULT_PAGE_HOSTS) },
) {
  /** [memory] is the transcript as it was in memory at the read: every item a turn appends makes another list. [hosts] are those it was read for. */
  private class Kept(val updatedAt: Long, val folder: String, val at: Long, val facts: ArtifactFacts, val memory: List<j3.threads.TranscriptItem>?, val hosts: List<String>)

  private val kept = java.util.concurrent.ConcurrentHashMap<String, Kept>()

  /**
   * The rows at [place], the newest thread first; each carries the folder its thread worked in at this read. [goOn]
   * is asked before each thread: when it says no, the look is given up, nothing more is read, and there are no rows (null).
   */
  fun rows(place: ArtifactPlace, goOn: () -> Boolean = { true }): List<ArtifactRow>? = read(place, goOn)?.rows

  /** As [rows], with the line of each thread whose page links were more than the window takes: its id and `and 250 more links in «…»`. */
  fun read(place: ArtifactPlace, goOn: () -> Boolean = { true }): ArtifactsRead? {
    val asked = hosts()
    val threads = threadsOf(place, j3.projects.shownThreads(store.list()).filter { !deleting(it.id) }, { it.id }, { it.projectPath }).take(ARTIFACT_THREADS_MAX)
    val now = clock()
    kept.keys.retainAll(threads.mapTo(HashSet()) { it.id })
    val facts = ArrayList<ArtifactFacts>(threads.size)
    for (thread in threads) {
      if (!goOn()) return null
      val memory = store.transcriptInMemory(thread.id)
      val known = kept[thread.id]?.takeIf { it.updatedAt == thread.updatedAt && it.folder == thread.workDir && it.memory === memory && it.hosts == asked && now - it.at in 0 until KEPT_MS }
      // Looked at before the read: a transcript that changes during the read is read again at the next look.
      facts += known?.facts?.copy(threadTitle = thread.title) ?: factsOf(thread, now, asked).also { kept[thread.id] = Kept(thread.updatedAt, thread.workDir, now, it, memory, asked) }
    }
    return ArtifactsRead(artifactsOf(facts), facts.mapNotNull { thread -> j3.artifacts.moreLine(thread)?.let { thread.threadId to it } })
  }

  private fun factsOf(thread: J3Thread, now: Long, hosts: List<String>): ArtifactFacts {
    val items = visibleItems(store.peekTranscript(thread.id))
    val folder = Path.of(thread.workDir)
    // The notes of the thread: read here, bounded, never through a link; only counted.
    val notes = runCatching { store.notesFile(thread.id) }.getOrNull()?.takeIf { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(it.parent) }
    val scripts = if (j3.threads.Scratch.isScratch(thread.projectPath)) emptyList() else runCatching {
      fun has(at: String?) = at != null && Files.isRegularFile(Path.of(at, j3.actions.ProjectActions.FILE_NAME))
      j3.actions.ProjectActions.load(j3.ui.chat.commandsFolder(thread.projectPath, thread.worktreePath, has(thread.worktreePath), has(thread.projectPath))).scripts
    }.getOrDefault(emptyList())
    val pages = j3.artifacts.artifactPages(items, hosts)
    val built = facts(thread, items, scripts, notes, folder, now)
    // A picture is listed only when it lies inside the folder, also through what its path passes: never through a link out of it.
    val picsByPath = LinkedHashMap<String, j3.artifacts.FileFacts>()
    for (picture in built.pictures + j3.artifacts.picturesOf(items, thread.workDir)) {
      // Listed only when it was seen to lie inside: a look that failed lists nothing.
      val checked = when (val look = runCatching { j3.ui.right.lookInside(folder, picture.path) }.getOrNull()) {
        is j3.ui.right.Inside.Found -> picture.copy(removed = runCatching { !Files.isRegularFile(look.file.file, LinkOption.NOFOLLOW_LINKS) }.getOrDefault(false))
        else -> null
      } ?: continue
      val prev = picsByPath[checked.path]
      if (prev == null || checked.turn > prev.turn) picsByPath[checked.path] = checked
      else if (checked.turn == prev.turn) picsByPath[checked.path] = prev.copy(
        title = prev.title.ifBlank { checked.title },
        subagent = prev.subagent || checked.subagent,
        changedDuringTurn = prev.changedDuringTurn || checked.changedDuringTurn,
        removed = prev.removed && checked.removed,
      )
    }
    return built.copy(pages = pages.pages, moreLinks = pages.more, moreAtLeast = pages.moreAtLeast, pictures = picsByPath.values.toList())
  }

  private fun facts(thread: J3Thread, items: List<j3.threads.TranscriptItem>, scripts: List<j3.actions.ProjectScript>, notes: Path?, folder: Path, now: Long): ArtifactFacts {
    return artifactFacts(
      thread.id, thread.title, items, scripts,
      notes = notes?.let { j3.threads.readNotes(it) }?.let { j3.threads.notesSummary(it) }, notesTurn = notes?.let { j3.threads.notesChangedIn(items, it.form()) },
      removed = { path -> runCatching { j3.threads.lookAt(folder, path).state == DocState.REMOVED }.getOrDefault(false) }, nowMs = now, workDir = thread.workDir,
      turnArtifacts = thread.turnArtifacts,
    ).copy(folder = thread.workDir)
  }

  /** The key of the message that began the turn of [row], in its thread's conversation as it is now; null for a row with no turn and a thread that is gone. */
  fun turnKey(row: ArtifactRow): String? {
    if (store.get(row.threadId) == null) return null
    return j3.artifacts.turnKey(visibleItems(store.peekTranscript(row.threadId)), row.turn)
  }
}
