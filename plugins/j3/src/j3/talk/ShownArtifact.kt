package j3.talk

import j3.git.lineOf
import j3.projects.RemovedProjects
import j3.projects.hiddenByRemoval
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.threads.visibleItems
import java.nio.file.Path
import java.util.UUID

/** Offer an action. Only the user can open the artifact. */
internal fun showArtifact(store: ThreadStore, threadId: String, id: String, title: String) {
  val notice = TranscriptItem.Notice("artifact-${UUID.randomUUID()}", lineOf(title, 180), isError = false, artifactId = id)
  if (!store.appendFlushed(threadId, notice)) throw java.io.IOException("Could not save the artifact action.")
}

internal data class ShownArtifact(val project: String, val folder: String, val relative: String)

/** Check the notice and its file again after a rewind, a move or a project removal. Call off the UI thread. */
internal fun shownArtifact(
  store: ThreadStore, threadId: String, notice: TranscriptItem.Notice,
  removed: () -> Set<String> = { RemovedProjects().list().toSet() },
  resolve: (ThreadStore, String, String) -> Path? = ::resolveShownArtifact,
): ShownArtifact? {
  val id = notice.artifactId ?: return null
  val thread = store.get(threadId) ?: return null
  if (thread.archivedAt != null || hiddenByRemoval(thread.projectPath, removed())) return null
  if (notice !in visibleItems(store.peekTranscriptOrNull(threadId) ?: return null)) return null
  val file = resolve(store, threadId, id) ?: return null
  val root = file.fileSystem.getPath(thread.workDir).normalize()
  if (!file.isAbsolute || file != file.normalize() || file == root || !file.startsWith(root)) return null
  return ShownArtifact(thread.projectPath, thread.workDir, root.relativize(file).joinToString("/"))
}
