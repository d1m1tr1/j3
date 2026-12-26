package j3.ui.right

import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/** How many files of a folder are counted for the question at most. */
const val COUNT_LIMIT = 10_000

/**
 * What is known of what goes to the Trash. [files] is null when there are more than [COUNT_LIMIT]. [notInGit] is
 * null when git did not say; it holds at most three names, and [notInGitMore] counts the others. [repository]
 * says whether the row is in one. [known] is false while the facts were not read yet: the question then says what
 * it does not know.
 */
data class TrashFacts(
  val name: String, val kind: RowKind, val files: Int?, val notInGit: List<String>?, val notInGitMore: Int, val repository: Boolean, val busy: Boolean,
  val known: Boolean = true,
  /** Whether a part of the folder could not be read for the count. */
  val countFailed: Boolean = false,
  /** Whether j3 could not tell that the row is on the disk of the home folder: another disk can have no Trash. */
  val otherDisk: Boolean = false,
)

/** What is said before the question when this system has no Trash ([supported] false); null when it has one. */
fun trashRefusal(supported: Boolean): String? = if (supported) null else "This system has no Trash: nothing can be moved there."

/** The words of a question: its title, its text and the word of the button that acts. */
data class Question(val title: String, val body: String, val button: String)

/** The facts of a row that were not read in time. */
fun unknownFacts(name: String, kind: RowKind, busy: Boolean): TrashFacts = TrashFacts(name, kind, null, null, 0, repository = false, busy = busy, known = false)

private fun names(shown: List<String>, more: Int): String = when {
  more > 0 -> shown.joinToString(", ") + " and $more more"
  shown.size <= 1 -> shown.joinToString()
  else -> shown.dropLast(1).joinToString(", ") + " and " + shown.last()
}

/** The question before the Trash (board `Files`, frame 3): what goes, which of it is not in Git, an agent at work, and that it can be put back. */
fun trashQuestion(facts: TrashFacts): Question {
  val folder = facts.kind == RowKind.FOLDER
  val parts = ArrayList<String>()
  when {
    facts.kind == RowKind.LINK -> parts += "The link, not what it leads to."
    !folder -> parts += "The file."
    !facts.known -> parts += listOf("The folder.", "j3 could not count the files in it yet.")
    facts.countFailed -> parts += listOf("The folder.", "j3 could not count all the files in it.")
    facts.files == null -> parts += "The folder and more than ${"%,d".format(java.util.Locale.ROOT, COUNT_LIMIT)} files in it."
    facts.files == 0 -> parts += listOf("The folder.", "There is nothing in it.")
    facts.files == 1 -> parts += "The folder and the 1 file in it."
    else -> parts += "The folder and the ${facts.files} files in it."
  }
  if (!facts.known && facts.kind != RowKind.LINK) parts += if (folder) "j3 could not tell which of them are in Git." else "j3 could not tell whether it is in Git."
  if (facts.known && facts.repository && facts.kind != RowKind.LINK) {
    val notInGit = facts.notInGit
    when {
      notInGit == null -> parts += if (folder) "j3 could not tell which of them are in Git." else "j3 could not tell whether it is in Git."
      notInGit.isEmpty() -> {}
      !folder -> parts += "It is not in Git."
      else -> {
        val count = notInGit.size + facts.notInGitMore
        parts += "$count of them ${if (count == 1) "is" else "are"} not in Git: ${names(notInGit, facts.notInGitMore)}."
      }
    }
  }
  if (facts.otherDisk) parts += "j3 could not tell that it is on the disk of your home folder: if its disk has no Trash, nothing is moved."
  if (facts.busy) parts += "An agent is working in this folder."
  val many = folder && (facts.files == null || facts.files > 0)
  parts += if (many) "You can put them back from the Trash." else "You can put it back from the Trash."
  return Question("Move ${facts.name} to the Trash?", parts.joinToString(" "), "Move to Trash")
}

/**
 * Reads what the question says of the row [at]: the files of a folder, counted with no link entered and up to
 * [COUNT_LIMIT], and which of them git does not know in [repository], the top of the deepest repository that holds
 * the row (null for none). Files that git ignores count as not in Git. [sameDiskAsHome] says whether a path is on the
 * disk of the home folder: the platform's look, which says nothing of a Trash on another disk. Reads the disk and
 * runs git: not for the UI thread.
 */
internal fun readTrashFacts(
  at: OnDisk, repository: String?, busy: Boolean, sameDiskAsHome: (Path) -> Boolean = com.intellij.util.io.TrashBin::canMoveToTrash,
): TrashFacts {
  val otherDisk = !sameDiskAsHome(at.file)
  var countFailed = false
  val files: Int? = if (at.kind != RowKind.FOLDER) 1 else {
    var count = 0
    var files = 0
    var over = false
    var failed = false
    try {
      Files.walkFileTree(at.file, object : SimpleFileVisitor<Path>() {
        override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
          if (++files > COUNT_LIMIT) over = true
          return if (over) FileVisitResult.TERMINATE else FileVisitResult.CONTINUE
        }

        override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
          // A junction of Windows is a link: one entry, and not entered.
          if (dir != at.file && attrs.isOther && j3.disk.isLink(dir)) return visitFile(dir, attrs).let { if (it == FileVisitResult.CONTINUE) FileVisitResult.SKIP_SUBTREE else it }
          // Folders count toward the limit too: a tree of empty folders ends the walk as well.
          if (++count > COUNT_LIMIT * 4) over = true
          return if (over) FileVisitResult.TERMINATE else FileVisitResult.CONTINUE
        }

        override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
          failed = true
          return FileVisitResult.CONTINUE
        }
      })
    }
    catch (_: IOException) {
      over = true
    }
    countFailed = failed
    if (over) null else files
  }
  if (repository == null) return TrashFacts(at.name, at.kind, files, emptyList(), 0, repository = false, busy = busy, countFailed = countFailed, otherDisk = otherDisk)
  val notInGit: List<String>? = try {
    val top = Path.of(repository).toRealPath()
    val relative = top.relativize(at.file).joinToString("/")
    if (relative.isEmpty() || relative.startsWith("..")) null
    else {
      val run = j3.git.showGit(top.toString(), "ls-files", "--others", "-z", "--", relative, extraEnvironment = mapOf("GIT_LITERAL_PATHSPECS" to "1"))
      if (!run.ok) null
      else String(run.stdout, Charsets.UTF_8).split('\u0000').filter { it.isNotEmpty() }
        .map { if (at.kind == RowKind.FOLDER) it.removePrefix("$relative/") else it.substringAfterLast('/') }.sorted()
    }
  }
  catch (_: IOException) {
    null
  }
  return TrashFacts(at.name, at.kind, files, notInGit?.take(3), (notInGit?.size ?: 0) - (notInGit?.take(3)?.size ?: 0), repository = true, busy = busy, countFailed = countFailed, otherDisk = otherDisk)
}

/**
 * Moves the row of [target] to [trash] after a yes: it is looked at again, a repository or a folder that holds one
 * is refused (call 13), and afterwards it is looked at with no link followed. Null when it is in the Trash; else
 * the line under the tree. Reads the disk: not for the UI thread.
 */
/**
 * Whether what is there after the answer is what the question said: the count, and what is not in Git. What the
 * question did not know is not compared. False asks again: the user said yes to what was said.
 */
fun sameFacts(shown: TrashFacts, now: TrashFacts): Boolean =
  !shown.known || shown.files == now.files && shown.notInGit == now.notInGit && shown.notInGitMore == now.notInGitMore && shown.countFailed == now.countFailed

internal fun moveToTrash(target: FileTarget, trash: (Path) -> Unit, fromKey: Any? = null): String? {
  val at = when (val look = lookAgain(target)) {
    is Look.Refused -> return look.reason
    is Look.Found -> look.at
  }
  fun keyNow(): Any? = try { j3.disk.attributesOf(at.file, LinkOption.NOFOLLOW_LINKS).fileKey() } catch (_: IOException) { null }
  // The file the question was about, by its key: one that took its place meanwhile is not moved.
  val seen = keyNow()
  if (fromKey != null && seen?.toString() != fromKey.toString()) return "${target.path} is another file now. Nothing was done."
  if (at.kind == RowKind.FOLDER) {
    when (try { holdsRepository(at.file) } catch (_: IOException) { null }) {
      true -> return "${target.path} is a repository, or holds one: j3 does not move it to the Trash."
      null -> return "j3 could not look at all of ${target.path}, so it is not moved to the Trash."
      false -> {}
    }
  }
  val failed = "${target.path} could not be moved to the Trash. Nothing was done."
  // The look for a repository takes a while: the folders on the way are looked at once more, with no link followed, right before the Trash.
  val again = lookAgain(target) as? Look.Found ?: return failed
  if (again.at.parent != at.parent || again.at.parentKey?.toString() != at.parentKey?.toString()) return failed
  // The row itself too: a folder that another took the place of during the look is not the one that was looked at.
  if (seen == null || keyNow()?.toString() != seen.toString()) return "${target.path} is another file now. Nothing was done."
  try {
    trash(at.file)
  }
  catch (_: Exception) {
    // A Trash that failed can have taken the row all the same: j3 cannot tell then.
    return if (Files.exists(at.file, LinkOption.NOFOLLOW_LINKS)) failed
           else "j3 could not tell whether ${target.path} went to the Trash. It is not in its folder any more: look in the Trash."
  }
  return if (Files.exists(at.file, LinkOption.NOFOLLOW_LINKS)) failed else null
}

/**
 * The deepest repository that holds the row at [path], as a path from the folder's top ("" for the top), among
 * [repos], the repositories of the folder; with none of them, the top when [topIsRepository]. Null for none.
 */
fun repositoryFor(path: String, repos: List<String>, topIsRepository: Boolean): String? =
  repos.filter { it.isEmpty() || path == it || path.startsWith("$it/") }.maxByOrNull { it.length } ?: "".takeIf { topIsRepository }
