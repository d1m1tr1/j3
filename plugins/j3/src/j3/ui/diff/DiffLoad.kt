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
  /**
   * The repository of the file, and the path of the file in it. [base] is a commit of that repository. For a file
   * of the thread's own repository they are [workDir] and the path of [change]; a file of another repository of
   * the place is read in that repository, and [change] names it by its path in [workDir] all the same.
   */
  val root: String = workDir, val rel: String = change.path,
)

/** The two sides of a diff as read, or why there is none to show. */
/** [afterFrom] is what the disk knew the file by when [after] was read; null when it is not known. */
internal class LoadedDiff(val key: DiffKey, val before: String, val after: String, val problem: String?, val afterFrom: Any? = null, val pictures: PicturePair? = null)

/** A changed picture as its two sides: [before] is null for a picture the thread added, [after] for one it removed. */
internal class PicturePair(val before: ByteArray?, val after: ByteArray?, val beforeThere: Boolean = before != null, val afterThere: Boolean = after != null) {
  /** Each side drawn, off the UI thread ([drawn]); null for a side that is not there or is no picture. */
  var beforeShown: Pair<java.awt.image.BufferedImage, j3.ui.chat.Picture>? = null
  var afterShown: Pair<java.awt.image.BufferedImage, j3.ui.chat.Picture>? = null

  /** Draws both sides. Off the UI thread. */
  fun drawn(): PicturePair = apply {
    beforeShown = before?.let { j3.ui.files.pictureImage(it) }
    afterShown = after?.let { j3.ui.files.pictureImage(it) }
  }
}

/**
 * Reads both sides of the diff of [key]. [beforeText] is the file as it was when it is [beforeKnown] already. Both
 * sides are read as text and are never written. A file that cannot be shown as text gives a sentence that says why.
 * Runs git and reads the disk: off the UI thread.
 */
internal fun loadDiff(key: DiffKey, beforeKnown: Boolean, beforeText: String?): LoadedDiff {
  val change = key.change
  val name = change.path.substringAfterLast('/')
  fun problem(text: String) = LoadedDiff(key, "", "", text)
  // A file of another repository: the repository is a folder below the folder of the thread, reached through no
  // link. One that was replaced by a link since it was found is not read, on either side.
  if (key.root != key.workDir) {
    val below = key.root.removePrefix(key.workDir.trimEnd('/') + "/")
    val inside = below != key.root && below.isNotEmpty() && j3.changes.namesOf(below) != null && j3.repos.reachedWithoutLink(key.workDir, below)
    if (!inside) return problem("${change.path} is not inside the thread's folder, so it is not shown.")
  }
  // A picture is shown as two pictures, Before and After (M.3).
  if (j3.ui.files.isPictureName(name)) {
    val max = j3.ui.chat.PICTURE_MAX_BYTES
    val before = if (change.kind == ChangeKind.ADDED) null else ChangesReader().beforeBytes(key.root, key.base, key.rel, max)
    val after = if (change.kind == ChangeKind.DELETED) null else j3.ui.chat.readLocalPicture(Path.of(key.workDir), change.path, max)
    val pair = PicturePair(before, after, beforeThere = change.kind != ChangeKind.ADDED, afterThere = change.kind != ChangeKind.DELETED)
    // Drawn by the caller, off the UI thread: see [PicturePair.drawn].
    return LoadedDiff(key, "", "", null, pictures = pair)
  }
  if (change.binary) return problem("$name is a binary file, so it cannot be shown as a text diff.")
  val before = when {
    change.kind == ChangeKind.ADDED -> ""
    beforeKnown -> beforeText
    else -> ChangesReader().before(key.root, key.base, key.rel)
  } ?: return problem("$name is too large to show as a text diff, or was binary before.")
  if (change.kind == ChangeKind.DELETED) return LoadedDiff(key, before, "", null)
  // The path is git's: a link is shown as the place it names, and a file only when it is inside the thread's folder.
  // Read from the folder of the thread down, with no link followed: also the folder of the repository is no link then.
  // What the disk knows the file by, before and after the reading: a file that was changed for another in between gives no record.
  val from = j3.ui.files.fileIdentity(change.path, key.workDir)
  val now = changedText(Path.of(key.workDir), change.path) ?: return problem("${change.path} is not inside the thread's folder, so it is not shown.")
  return when (now) {
    is FileText.Text -> LoadedDiff(key, before, now.text, null, from?.takeIf { it == j3.ui.files.fileIdentity(change.path, key.workDir) })
    FileText.TooLarge -> problem("$name is too large to show as a text diff.")
    FileText.Binary -> problem("$name is a binary file, so it cannot be shown as a text diff.")
    FileText.Missing -> problem("$name can no longer be found.")
  }
}

/** What the kept text of the file as it was belongs to: one file of one repository, measured from one commit. */
internal fun beforePlace(key: DiffKey): List<String> = listOf(key.threadId, key.base, key.root, key.rel)
