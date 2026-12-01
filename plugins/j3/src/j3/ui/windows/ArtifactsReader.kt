package j3.ui.windows

import j3.artifacts.ArtifactFacts
import j3.artifacts.ArtifactPlace
import j3.artifacts.ArtifactRow
import j3.artifacts.artifactFacts
import j3.artifacts.artifactsOf
import j3.artifacts.threadsOf
import j3.threads.DocState
import j3.threads.J3Thread
import j3.threads.ThreadStore
import j3.threads.visibleItems
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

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
) {
  private class Kept(val updatedAt: Long, val folder: String, val at: Long, val facts: ArtifactFacts)

  private val kept = java.util.concurrent.ConcurrentHashMap<String, Kept>()

  /** The folder each thread worked in when its rows were made: a row opens a file only while its thread is still there. */
  private val folders = java.util.concurrent.ConcurrentHashMap<String, String>()

  fun folderOf(threadId: String): String? = folders[threadId]

  /** The rows at [place], the newest thread first. */
  fun rows(place: ArtifactPlace): List<ArtifactRow> {
    val threads = threadsOf(place, store.list().filter { !deleting(it.id) }, { it.id }, { it.projectPath }).take(ARTIFACT_THREADS_MAX)
    val now = clock()
    kept.keys.retainAll(threads.mapTo(HashSet()) { it.id })
    return artifactsOf(threads.map { thread ->
      folders[thread.id] = thread.workDir
      val known = kept[thread.id]?.takeIf { it.updatedAt == thread.updatedAt && it.folder == thread.workDir && now - it.at in 0 until KEPT_MS }
      known?.facts ?: factsOf(thread, now).also { kept[thread.id] = Kept(thread.updatedAt, thread.workDir, now, it) }
    })
  }

  private fun factsOf(thread: J3Thread, now: Long): ArtifactFacts {
    val items = visibleItems(store.peekTranscript(thread.id))
    val folder = Path.of(thread.workDir)
    // The notes of the thread: read here, bounded, never through a link; only counted.
    val notes = runCatching { store.notesFile(thread.id) }.getOrNull()?.takeIf { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(it.parent) }
    val scripts = if (j3.threads.Scratch.isScratch(thread.projectPath)) emptyList() else runCatching {
      fun has(at: String?) = at != null && Files.isRegularFile(Path.of(at, j3.actions.ProjectActions.FILE_NAME))
      j3.actions.ProjectActions.load(j3.ui.chat.commandsFolder(thread.projectPath, thread.worktreePath, has(thread.worktreePath), has(thread.projectPath))).scripts
    }.getOrDefault(emptyList())
    return artifactFacts(
      thread.id, thread.title, items, scripts,
      notes = notes?.let { j3.threads.readNotes(it) }?.let { j3.threads.notesSummary(it) }, notesTurn = notes?.let { j3.threads.notesChangedIn(items, it.toString()) },
      removed = { path -> runCatching { j3.threads.lookAt(folder, path).state == DocState.REMOVED }.getOrDefault(false) }, nowMs = now,
    )
  }

  /** The key of the message that began the turn of [row], in its thread's conversation as it is now; null for a row with no turn and a thread that is gone. */
  fun turnKey(row: ArtifactRow): String? {
    if (store.get(row.threadId) == null) return null
    return j3.artifacts.turnKey(visibleItems(store.peekTranscript(row.threadId)), row.turn)
  }
}
