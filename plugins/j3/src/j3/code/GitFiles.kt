package j3.code

import j3.git.GitUnavailable
import j3.git.gitFields
import j3.git.showGit
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

/**
 * How git is asked, read-only. The real one is [J3Git], which goes through the runner of `j3.git` for commands that
 * only show something: no program a repository or the user's configuration names is run, and git itself can start
 * no process. A test may put another in its place.
 */
interface GitRead {
  /** The first [limit] NUL-separated fields the command prints in [dir]; null when git is not there, failed or took too long. */
  fun fields(dir: String, limit: Int, args: List<String>): List<String>?

  /** What a command with a short answer prints in [dir], trimmed; null as for [fields]. */
  fun answer(dir: String, args: List<String>): String?
}

/** git as j3 runs it for what it only shows ([gitFields], [showGit]). */
object J3Git : GitRead {
  override fun fields(dir: String, limit: Int, args: List<String>): List<String>? = try {
    gitFields(dir, limit, *args.toTypedArray())
  }
  catch (_: GitUnavailable) {
    null
  }

  override fun answer(dir: String, args: List<String>): String? = try {
    showGit(dir, *args.toTypedArray(), maxOutputBytes = ANSWER_MAX).takeIf { it.ok }?.output
  }
  catch (_: GitUnavailable) {
    null
  }

  private const val ANSWER_MAX = 64 * 1024
}

/**
 * One entry of git's index as `ls-files -s -v -z` prints it: the [path] from the top of the checkout, its [mode]
 * (`100644`, `100755`, `120000` a link, `160000` another repository), the id of its content ([blob]), its [stage]
 * (not 0 while a merge is unsettled) and git's [tag] for it (`H` for an entry like any other).
 */
data class GitEntry(val path: String, val mode: String, val blob: String, val stage: Int, val tag: Char)

/** The entries of [fields], each `[tag ]mode blob stage<TAB>path`; a field that is not of that shape is passed over. */
fun gitEntries(fields: List<String>): List<GitEntry> {
  val out = ArrayList<GitEntry>(fields.size)
  for (field in fields) {
    val tab = field.indexOf('\t')
    if (tab <= 0 || tab == field.length - 1) continue
    val words = field.substring(0, tab).split(' ')
    val from = when (words.size) {
      3 -> 0
      4 -> 1
      else -> continue
    }
    if (from == 1 && words[0].length != 1) continue
    val stage = words[from + 2].toIntOrNull() ?: continue
    val blob = words[from + 1]
    if (blob.length < 40 || !blob.all { it in '0'..'9' || it in 'a'..'f' } || words[from].length != 6) continue
    out += GitEntry(field.substring(tab + 1), words[from], blob, stage, if (from == 1) words[0][0] else 'H')
  }
  return out
}

/** What `ls-files -t -m -o --exclude-standard -z` says: the tracked paths that are [changed] on disk, and what is [untracked] and not ignored (a folder that is a repository of its own ends in `/`). */
class GitChanges(val changed: Set<String>, val untracked: Set<String>)

/** The paths of [fields], each `tag path`: `?` marks an untracked one, any other tag a tracked one that differs from the index. */
fun gitChanges(fields: List<String>): GitChanges {
  val changed = HashSet<String>()
  val untracked = HashSet<String>()
  for (field in fields) {
    if (field.length < 3 || field[1] != ' ') continue
    val path = field.substring(2)
    if (field[0] == '?') untracked += path else changed += path
  }
  return GitChanges(changed, untracked)
}

/** What the disk says of one listed path, read without following a link: null when there is no file, link or readable folder chain there. */
class DiskStat(val size: Long, val modified: Long, val link: Boolean)

/**
 * The listing of a root from what git said of it. A tracked file that is like the index says (stage 0, tag `H`, a
 * plain file's mode, not [GitChanges.changed]) carries its blob id; every other one is listed without and is among
 * the dirty paths, as is what is untracked. A link is listed as one. Another repository inside (a submodule, a
 * folder with a repository of its own) is not listed and nothing in it is; neither is a path of a vendored folder,
 * a path that could step out of the root or has a control character in it, or one [stat] finds no file at. In the
 * order of the paths. A listing that is not [complete] says nothing of what is unchanged: it carries no blob id and
 * no dirty paths, so nothing of it is shared.
 */
fun gitListing(entries: List<GitEntry>, changes: GitChanges, complete: Boolean, stat: (String) -> DiskStat?): RootListing {
  val files = LinkedHashMap<String, Listed>()
  val dirty = HashSet<String>()
  fun add(path: String, blob: String?) {
    if (!safeRelative(path) || path.isEmpty() || path.any { it < ' ' } || vendoredPath(path)) return
    val found = stat(path) ?: return
    files[path] = Listed(path, found.size, found.modified, found.link, if (found.link) null else blob)
    if (blob == null || found.link) dirty += path
  }
  val unsettled = HashSet<String>()
  for (entry in entries) if (entry.stage != 0 || entry.tag != 'H') unsettled += entry.path
  for (entry in entries) {
    if (entry.mode == GITLINK || entry.path in files) continue
    val asIndexed = entry.path !in unsettled && entry.path !in changes.changed && (entry.mode == "100644" || entry.mode == "100755")
    add(entry.path, if (asIndexed) entry.blob else null)
  }
  for (path in changes.untracked) if (!path.endsWith("/") && path !in files) add(path, null)
  dirty += changes.changed
  val listed = files.values.sortedBy { it.relative }
  // Cut short, git's word on what is changed may be among what was not read.
  if (!complete) return RootListing(listed.map { if (it.blob == null) it else it.copy(blob = null) }, false, null)
  return RootListing(listed, true, dirty)
}

private const val GITLINK = "160000"

/**
 * A root's files as git lists them (plan ruling 10): the tracked files with the blob ids of the index, what is
 * untracked and not ignored, and which paths differ from the index, so that a worktree shares with its main checkout
 * the files that are the same blob and unchanged in both. git is asked only where the folder itself is the top of a
 * checkout (`.git` lies in it and git says so), and only with commands that read (`rev-parse`, `ls-files`); a folder
 * that is none, a git that is missing, fails or lists more than [limit] entries leaves the listing to [fallback],
 * the walk of the folder. A submodule and a nested repository are not descended into, nor any folder with a `.git`
 * in it: each is listed when it is a root itself. What the disk says of a file (its size, its time) is asked by its
 * path after the folders on the way were looked at once: a folder swapped for a link in between can give the size
 * of a file outside, never its text, which only the reader reads. Files are read as [fallback] reads them: inside the root only, never through a link.
 */
class GitFiles(private val git: GitRead = J3Git, private val fallback: RootFiles = DiskFiles, private val limit: Int = LIST_MAX) : RootFiles {
  override fun list(root: String): RootListing = listed(root) ?: fallback.list(root)

  /** The listing through git, or null where git is not to be asked or did not answer in full. */
  private fun listed(given: String): RootListing? {
    val root = Path.of(given).toAbsolutePath().normalize()
    try {
      // Only the top of a checkout is asked: git answers for whatever repository surrounds any other folder.
      // A `.git` that is no repository has git look for one further up, outside the root: then git is not asked at all.
      if (Files.isSymbolicLink(root) || !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS) || !repositoryAt(root)) return null
      val dir = root.toString()
      // And only when git agrees that it is the top.
      if (git.answer(dir, listOf("rev-parse", "--show-prefix")) != "") return null
      val tracked = git.fields(dir, limit, listOf("ls-files", "-s", "-v", "-z")) ?: return null
      val other = git.fields(dir, limit, listOf("ls-files", "-t", "-m", "-o", "--exclude-standard", "-z")) ?: return null
      val folders = HashMap<String, Boolean>()
      return gitListing(gitEntries(tracked), gitChanges(other), tracked.size < limit && other.size < limit) { path -> stat(root, path, folders) }
    }
    catch (_: IOException) {
      return null
    }
    catch (_: java.nio.file.InvalidPathException) {
      return null
    }
  }

  /**
   * Whether the `.git` in [folder] has the shape of a repository's: a folder with `HEAD`, `objects` and `refs`, or a
   * file that names a git folder (a worktree, a submodule). Anything else git passes over and looks further up.
   */
  private fun repositoryAt(folder: Path): Boolean {
    val dotGit = folder.resolve(".git")
    val attrs = try {
      Files.readAttributes(dotGit, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
    }
    catch (_: IOException) {
      return false
    }
    if (attrs.isDirectory) {
      return Files.isRegularFile(dotGit.resolve("HEAD"), LinkOption.NOFOLLOW_LINKS) && Files.isDirectory(dotGit.resolve("objects"), LinkOption.NOFOLLOW_LINKS) &&
             Files.isDirectory(dotGit.resolve("refs"), LinkOption.NOFOLLOW_LINKS)
    }
    if (!attrs.isRegularFile || attrs.size() > GITFILE_MAX) return false
    return String(Files.readAllBytes(dotGit), Charsets.UTF_8).startsWith("gitdir: ")
  }

  /**
   * Whether [folder] of [root] is a folder of the root's own: no link on the way to it, and no `.git` in it or in a
   * folder above it below the root (what lies there is another repository's, whatever git makes of it); asked once for each.
   */
  private fun plainFolder(root: Path, folder: String, known: HashMap<String, Boolean>): Boolean {
    if (folder.isEmpty()) return true
    known[folder]?.let { return it }
    val at = root.resolve(folder)
    val plain = plainFolder(root, folder.substringBeforeLast('/', ""), known) && !Files.isSymbolicLink(at) && Files.isDirectory(at, LinkOption.NOFOLLOW_LINKS) &&
                !Files.exists(at.resolve(".git"), LinkOption.NOFOLLOW_LINKS)
    known[folder] = plain
    return plain
  }

  private fun stat(root: Path, path: String, folders: HashMap<String, Boolean>): DiskStat? {
    if (path.length > PATH_MAX || path.count { it == '/' } > DEPTH_MAX || !plainFolder(root, path.substringBeforeLast('/', ""), folders)) return null
    return try {
      val attrs = Files.readAttributes(root.resolve(path), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
      if (!attrs.isSymbolicLink && !attrs.isRegularFile) null else DiskStat(attrs.size(), attrs.lastModifiedTime().toMillis(), attrs.isSymbolicLink)
    }
    catch (_: IOException) {
      null
    }
    catch (_: java.nio.file.InvalidPathException) {
      null
    }
  }

  override fun reader(root: String, listed: List<String>, limits: IndexLimits): RootReader = fallback.reader(root, listed, limits)

  override fun reader(root: String, listed: List<String>, limits: IndexLimits, identity: RootIdentity): RootReader = fallback.reader(root, listed, limits, identity)

  companion object {
    /** How many entries of git's lists are read at most, as the walk of [listDisk]. */
    const val LIST_MAX: Int = 200_000
    private const val GITFILE_MAX = 8_192L
    private const val PATH_MAX = 4_096
    private const val DEPTH_MAX = 200
  }
}
