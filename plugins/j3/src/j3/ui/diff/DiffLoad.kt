package j3.ui.diff

import j3.changes.ChangeKind
import j3.changes.ChangesReader
import j3.changes.FileChange
import j3.ui.right.FileText
import j3.ui.right.changedText
import java.nio.file.Path

/** Which diff a tab wants on screen. [reads] goes up when the folder was read again: the file may differ although its counts do not. */
internal data class DiffKey(
  val threadId: String, val workDir: String, val base: String, val change: FileChange, val reads: Long,
  /** The scope the file is compared in. */
  val scope: j3.ui.right.ChangeScope = j3.ui.right.ChangeScope.SINCE_START,
)

/** The two sides of a diff as read, or why there is none to show. */
internal class LoadedDiff(val key: DiffKey, val before: String, val after: String, val problem: String?)

/**
 * Reads both sides of the diff of [key]. [beforeText] is the file as it was when it is [beforeKnown] already. Both
 * sides are read as text and are never written. A file that cannot be shown as text gives a sentence that says why.
 * Runs git and reads the disk: off the UI thread.
 */
internal fun loadDiff(key: DiffKey, beforeKnown: Boolean, beforeText: String?): LoadedDiff {
  val change = key.change
  val name = change.path.substringAfterLast('/')
  fun problem(text: String) = LoadedDiff(key, "", "", text)
  if (change.binary) return problem("$name is a binary file, so it cannot be shown as a text diff.")
  val before = when {
    change.kind == ChangeKind.ADDED -> ""
    beforeKnown -> beforeText
    else -> ChangesReader().before(key.workDir, key.base, change.path)
  } ?: return problem("$name is too large to show as a text diff, or was binary before.")
  if (change.kind == ChangeKind.DELETED) return LoadedDiff(key, before, "", null)
  // The path is git's: a link is shown as the place it names, and a file only when it is inside the thread's folder.
  val now = changedText(Path.of(key.workDir), change.path) ?: return problem("${change.path} is not inside the thread's folder, so it is not shown.")
  return when (now) {
    is FileText.Text -> LoadedDiff(key, before, now.text, null)
    FileText.TooLarge -> problem("$name is too large to show as a text diff.")
    FileText.Binary -> problem("$name is a binary file, so it cannot be shown as a text diff.")
    FileText.Missing -> problem("$name can no longer be found.")
  }
}
