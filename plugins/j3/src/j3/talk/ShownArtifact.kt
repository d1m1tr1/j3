package j3.talk

import j3.checkpoints.jdkFileSystem
import j3.git.lineOf
import j3.projects.RemovedProjects
import j3.projects.hiddenByRemoval
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.threads.visibleItems
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.UUID

/** Offer an action. Only the user can open the artifact. */
internal fun showArtifact(store: ThreadStore, threadId: String, id: String, title: String) {
  val notice = TranscriptItem.Notice("artifact-${UUID.randomUUID()}", lineOf(title, 180), isError = false, artifactId = id)
  if (!store.appendFlushed(threadId, notice)) throw java.io.IOException("Could not save the artifact action.")
}

/** Offer a file pinned to its exact [stamp] and [relative] path in chat. Only the user can open it. */
internal fun showFileNotice(store: ThreadStore, threadId: String, id: String, title: String, relative: String, stamp: String, kind: String) {
  val notice = TranscriptItem.Notice(
    "file-${UUID.randomUUID()}", lineOf(title, 180), isError = false,
    artifactId = id, shownPath = relative, shownStamp = stamp, shownKind = kind,
  )
  if (!store.appendFlushed(threadId, notice)) throw java.io.IOException("Could not save the file offer.")
}

internal data class ShownArtifact(val project: String, val folder: String, val relative: String)

internal sealed interface ShownFileState {
  data class Ok(val artifact: ShownArtifact) : ShownFileState
  data object Missing : ShownFileState
  data object Changed : ShownFileState
  data object Unavailable : ShownFileState
}

/** Check a file notice again at open time (existence, symlink, replacement, directory swap, rewind, archive). */
internal fun shownFileState(
  store: ThreadStore, threadId: String, notice: TranscriptItem.Notice,
  removed: () -> Set<String> = { RemovedProjects().list().toSet() },
  resolve: (ThreadStore, String, String) -> Path? = ::resolveShownArtifact,
): ShownFileState {
  val id = notice.artifactId ?: return ShownFileState.Unavailable
  val thread = store.get(threadId) ?: return ShownFileState.Unavailable
  if (thread.archivedAt != null || hiddenByRemoval(thread.projectPath, removed())) return ShownFileState.Unavailable
  if (notice !in visibleItems(store.peekTranscriptOrNull(threadId) ?: return ShownFileState.Unavailable)) return ShownFileState.Unavailable
  val shownPath = notice.shownPath
  val shownStamp = notice.shownStamp
  if (shownPath != null && shownStamp != null) {
    val root = try { jdkFileSystem().getPath(thread.workDir).normalize() } catch (_: InvalidPathException) { return ShownFileState.Unavailable }
    if (!root.isAbsolute) return ShownFileState.Unavailable
    val file = try { root.resolve(shownPath) } catch (_: InvalidPathException) { return ShownFileState.Unavailable }
    if (file != file.normalize() || file == root || !file.startsWith(root)) return ShownFileState.Unavailable
    val stamp = artifactStamp(root, file)
    if (stamp == null) {
      val exists = try { Files.exists(file, NOFOLLOW_LINKS) } catch (_: Exception) { false }
      return if (!exists) ShownFileState.Missing else ShownFileState.Changed
    }
    if (stamp.revision != shownStamp) return ShownFileState.Changed
    return ShownFileState.Ok(ShownArtifact(thread.projectPath, thread.workDir, root.relativize(file).joinToString("/")))
  }
  val file = resolve(store, threadId, id) ?: return ShownFileState.Unavailable
  val root = file.fileSystem.getPath(thread.workDir).normalize()
  if (!file.isAbsolute || file != file.normalize() || file == root || !file.startsWith(root)) return ShownFileState.Unavailable
  return ShownFileState.Ok(ShownArtifact(thread.projectPath, thread.workDir, root.relativize(file).joinToString("/")))
}

/** Check the notice and its file again after a rewind, a move or a project removal. Call off the UI thread. */
internal fun shownArtifact(
  store: ThreadStore, threadId: String, notice: TranscriptItem.Notice,
  removed: () -> Set<String> = { RemovedProjects().list().toSet() },
  resolve: (ThreadStore, String, String) -> Path? = ::resolveShownArtifact,
): ShownArtifact? = (shownFileState(store, threadId, notice, removed, resolve) as? ShownFileState.Ok)?.artifact
