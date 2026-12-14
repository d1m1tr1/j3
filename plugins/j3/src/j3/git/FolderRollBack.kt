package j3.git

import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/** What a roll back of a folder would do: the files that differ from the last commit, each read; or why not. */
internal sealed interface FolderRollBackRead {
  /** [files] go back; [newStay] are staged as new, which no commit has: they stay, and the question names them. */
  data class Ready(val files: List<RollBackFacts>, val newStay: List<String>, val folder: String = "") : FolderRollBackRead
  data class Refused(val reason: String) : FolderRollBackRead
}

/** How a roll back of a folder ended: [done] files went back, [left] changed after the question and stayed, [stopped] said why the rest did not go. */
internal data class FolderRollBackEnd(val done: Int, val left: List<String>, val stopped: String?)

/**
 * The tracked files below [folder] (from the top of the repository whose real top is [repository]) whose index or
 * disk differs from the last commit (`diff --name-only HEAD`, by [showGit]), each read by [readRollBack]. A file that
 * cannot be read stops it all. A folder there, such as a submodule, is another repository's and is not entered. More
 * than [max] files are not rolled back here. Runs git: not for the UI thread.
 */
internal fun readFolderRollBack(repository: String, folder: String, max: Int = 100): FolderRollBackRead {
  val name = lineOf(folder.trimEnd('/').substringAfterLast('/'), 120)
  val couldNot = FolderRollBackRead.Refused("j3 could not read $name in Git: nothing was done.")
  if (folder.isEmpty() || j3.ui.right.touchesGit(folder)) return couldNot
  val given = Path.of(repository).toAbsolutePath().normalize()
  val top = try { given.toRealPath() } catch (_: IOException) { return couldNot }
  if (top != given) return couldNot
  placed(top, folder.trimEnd('/')) ?: return FolderRollBackRead.Refused("$name is behind a link now, so j3 does not roll it back.")
  val dir = top.toString()
  val env = mapOf("GIT_LITERAL_PATHSPECS" to "1") + (top.parent?.let { mapOf("GIT_CEILING_DIRECTORIES" to it.toString()) } ?: emptyMap())
  val paths = try {
    oneGitAtATime(dir) {
      // What differs on the disk, and what differs in the index alone: a change that is staged while the disk is as
      // the last commit has it is a change all the same.
      val disk = showGit(dir, "diff", "--no-ext-diff", "--no-textconv", "--name-only", "--no-renames", "-z", "HEAD", "--", folder.trimEnd('/'), extraEnvironment = env)
      val index = showGit(dir, "diff", "--cached", "--no-ext-diff", "--no-textconv", "--name-only", "--no-renames", "-z", "HEAD", "--", folder.trimEnd('/'), extraEnvironment = env)
      if (disk.ok && !disk.cut && index.ok && !index.cut) (disk.fields() + index.fields()).distinct().sorted() else null
    }
  }
  catch (_: GitUnavailable) {
    null
  } ?: return couldNot
  // A repository below (a submodule, or a plain one inside the folder): git stops at it, and so does j3.
  val files = paths.filter { it.startsWith(folder.trimEnd('/') + "/") && !inRepositoryBelow(top, folder, it) }
  if (files.isEmpty()) return FolderRollBackRead.Refused("Nothing in $name differs from the last commit.")
  if (files.size > max) return FolderRollBackRead.Refused("$name holds more than ${"%,d".format(java.util.Locale.ENGLISH, max)} changed files. Roll them back in a terminal.")
  val ready = ArrayList<RollBackFacts>()
  val newStay = ArrayList<String>()
  for (path in files) {
    val facts = readRollBack(dir, path) ?: return FolderRollBackRead.Refused("j3 could not read ${lineOf(path, 200)} in Git: nothing was done.")
    when {
      // Staged as new: no commit has it, and a roll back would delete it. It stays (ruling 4).
      !facts.inCommit -> newStay += path
      facts.differs -> ready += facts
    }
  }
  if (ready.isEmpty()) return FolderRollBackRead.Refused(
    "Nothing in $name differs from the last commit." + if (newStay.isEmpty()) "" else " Its new files stay as they are: ${newStay.joinToString(", ") { lineOf(it.substringAfterLast('/'), 120) }}.",
  )
  return FolderRollBackRead.Ready(ready, newStay, folder.trimEnd('/'))
}

/**
 * Rolls back each file of [files] as [rollBack] does, with its copy to [kept]. A file that changed after the
 * question is left; any other refusal stops the rest and is said. Runs git: not for the UI thread.
 */
internal fun rollBackFolder(files: List<RollBackFacts>, folder: String? = null, kept: (RollBackCopy) -> Unit): FolderRollBackEnd {
  var done = 0
  val left = ArrayList<String>()
  for (facts in files) {
    // A repository made below the folder while the question was open: git would act through the outer one. Left.
    if (folder != null && inRepositoryBelow(Path.of(facts.repository), folder, facts.path)) {
      left += facts.path
      continue
    }
    val refusal = rollBack(facts, kept)
    when {
      refusal == null -> done++
      " changed while " in refusal -> left += facts.path
      else -> return FolderRollBackEnd(done, left, refusal)
    }
  }
  return FolderRollBackEnd(done, left, null)
}

/** Undo of a folder's roll back: each copy, in reverse order, as [undoRollBack] does. Gives the paths it could not put back. */
internal fun undoFolderRollBack(copies: List<RollBackCopy>): List<String> = copies.asReversed().mapNotNull { copy -> copy.path.takeIf { undoRollBack(copy) != null } }

/** The path of the row at [path] (from the folder's top) inside its repository at [repo]: `""` for the repository's own top. */
internal fun insideRepository(path: String, repo: String): String = when {
  repo.isEmpty() -> path
  path == repo -> ""
  else -> path.removePrefix("$repo/")
}

/** Whether a folder between [folder] and [path] (both from [top]), or [path] itself, is a repository of its own: git stops there, and so does j3. */
private fun inRepositoryBelow(top: Path, folder: String, path: String): Boolean {
  val names = path.split('/')
  var at = top.resolve(folder.trimEnd('/'))
  for (name in names.drop(folder.trimEnd('/').split('/').size)) {
    at = at.resolve(name)
    if (Files.exists(at.resolve(".git"), LinkOption.NOFOLLOW_LINKS)) return true
  }
  return false
}
