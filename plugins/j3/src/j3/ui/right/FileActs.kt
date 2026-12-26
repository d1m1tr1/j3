package j3.ui.right

import j3.checkpoints.FolderOps
import j3.checkpoints.NativeFolders
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.SeekableByteChannel
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystem
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFileAttributes

/**
 * A row as it lies on the disk now: the real folder it is in ([parent], held by its file key [parentKey]) below the
 * real top [root] of its folder, and its own [name], which is not followed.
 */
data class OnDisk(val root: Path, val parent: Path, val name: String, val kind: RowKind, val parentKey: Any?) {
  val file: Path get() = parent.resolve(name)

  /** The path from the folder's top, with `/` between the names. */
  val relative: String get() = names(root, file).joinToString("/")
}

/** A folder that something goes into, as it lies on the disk now: its real path below the real top [root], and its file key. */
data class Into(val root: Path, val folder: Path, val key: Any?) {
  /** The path from the folder's top; empty for the top. */
  val relative: String get() = names(root, folder).joinToString("/")
}

/** What a look at a row gave. */
sealed interface Look {
  data class Found(val at: OnDisk) : Look

  /** Nothing is done, and [reason] is the line under the tree. */
  data class Refused(val reason: String) : Look
}

/** What a look at the folder that something goes into gave. */
sealed interface IntoLook {
  data class Found(val into: Into) : IntoLook

  /** Nothing is done, and [reason] is the line under the tree. */
  data class Refused(val reason: String) : IntoLook
}

private val NOFOLLOW = LinkOption.NOFOLLOW_LINKS

/** The names of [path] below [root]; none for [root] itself. */
private fun names(root: Path, path: Path): List<String> = if (path == root) emptyList() else root.relativize(path).map { it.toString() }

/** What lies at [path] itself, no link followed: with the mode where the system has one. */
private fun attributes(path: Path): BasicFileAttributes = try {
  Files.readAttributes(path, PosixFileAttributes::class.java, NOFOLLOW)
}
catch (_: UnsupportedOperationException) {
  j3.disk.attributesOf(path, NOFOLLOW)
}

private fun kindOf(seen: BasicFileAttributes): RowKind = when {
  seen.isSymbolicLink -> RowKind.LINK
  seen.isDirectory -> RowKind.FOLDER
  else -> RowKind.FILE
}

/** Whether two file keys name one file. Keys of two file systems of the app are told by their words. */
private fun sameKey(a: Any?, b: Any?): Boolean = a != null && b != null && a.toString() == b.toString()

/** The folder that [names] lead to below [top], each one looked at with no link followed; null when one is not a folder now. */
private fun walkFolders(top: Path, names: List<String>): Path? {
  var at = top
  for (name in names) {
    at = at.resolve(name)
    if (!attributes(at).isDirectory) return null
    betweenSteps?.invoke(name)
  }
  return at
}

const val UNSAFE_SYSTEM = "On this system j3 cannot act on files without a risk to them. Nothing was done."

/**
 * Whether [names] lead from [top] to the folder that [key] names, each folder opened from the one above it with no
 * link followed ([j3.checkpoints.FolderOps.isFolder]). A look by path follows a folder that became a link a moment
 * ago; this one does not. Fails with [IOException] on a system that cannot hold a folder open: there j3 does not act.
 */
private fun stillInside(top: Path, names: List<String>, key: Any?): Boolean {
  val held = NativeFolders.open(top, j3.disk.attributesOf(top).fileKey()) ?: throw IOException(UNSAFE_SYSTEM)
  return held.use { it.isFolder(names, key) }
}

/** A seam for tests: runs after each folder on the way was looked at, with its name. */
@Volatile
internal var betweenSteps: ((String) -> Unit)? = null

private fun notOneName(names: List<String>) = names.any { it.isEmpty() || it == "." || it == ".." }

/**
 * Looks at [target] again, right before an act: the folders on the way are found inside its folder with no link
 * followed, the last name is taken as it is, and it must be the kind the menu saw. A link in the last place is the
 * thing acted on, never what it leads to. `.git` and the top row are refused. Reads the disk: not for the UI thread.
 */
internal fun lookAgain(target: FileTarget): Look = placeAgain(Path.of(target.root.folder), target.path, target.kind)

private fun placeAgain(folder: Path, path: String, kind: RowKind): Look {
  if (path.isEmpty() || kind == RowKind.TOP) return Look.Refused(WHY_TOP_STAYS)
  if (touchesGit(path)) return Look.Refused(WHY_GIT)
  val names = path.split('/')
  if (notOneName(names)) return Look.Refused("$path is not inside the folder.")
  val top = try { folder.toRealPath() } catch (_: IOException) { return Look.Refused("The folder is gone.") }
  return try {
    val parent = walkFolders(top, names.dropLast(1)) ?: return Look.Refused("$path is not inside the folder.")
    val parentKey = attributes(parent).fileKey()
    if (!stillInside(top, names.dropLast(1), parentKey)) return Look.Refused("$path is not inside the folder.")
    val now = kindOf(attributes(parent.resolve(names.last())))
    when {
      now == kind -> Look.Found(OnDisk(top, parent, names.last(), kind, parentKey))
      now == RowKind.LINK -> Look.Refused("$path: It is a link now.")
      else -> Look.Refused("$path: It is another kind of file now.")
    }
  }
  catch (_: NoSuchFileException) {
    Look.Refused("$path: It is gone.")
  }
  catch (e: IOException) {
    Look.Refused(if (e.message == UNSAFE_SYSTEM) UNSAFE_SYSTEM else "j3 could not look at $path.")
  }
}

/**
 * Looks at the folder [base] of [folder] (empty for the top) that something goes into: each folder on the way and
 * the folder itself are found with no link followed. `.git` is refused. Reads the disk: not for the UI thread.
 */
internal fun intoAgain(folder: Path, base: String): IntoLook {
  val names = if (base.isEmpty()) emptyList() else base.split('/')
  if (touchesGit(base)) return IntoLook.Refused(WHY_GIT)
  if (notOneName(names)) return IntoLook.Refused("$base is not inside the folder.")
  val shown = base.ifEmpty { folder.fileName?.toString() ?: base }
  return try {
    val top = folder.toRealPath()
    val at = walkFolders(top, names) ?: return IntoLook.Refused("$shown is not a folder inside the folder now.")
    val key = attributes(at).fileKey()
    if (!stillInside(top, names, key)) return IntoLook.Refused("$shown is not a folder inside the folder now.")
    IntoLook.Found(Into(top, at, key))
  }
  catch (_: NoSuchFileException) {
    IntoLook.Refused("$shown is gone.")
  }
  catch (e: IOException) {
    IntoLook.Refused(if (e.message == UNSAFE_SYSTEM) UNSAFE_SYSTEM else "j3 could not look at $shown.")
  }
}

/** The longest name that the disks j3 knows can hold, in bytes of UTF-8. */
const val NAME_BYTES = 255

/** [name] with the number [n] before its last ending (call 16): `plan 2.md`, `a.tar 2.gz`, `.gitignore 2`. A folder has it at the end: `docs 2`. */
fun numbered(name: String, folder: Boolean, n: Int): String {
  val dot = if (folder) -1 else name.lastIndexOf('.')
  return if (dot <= 0) "$name $n" else "${name.substring(0, dot)} $n${name.substring(dot)}"
}

/**
 * The names to try for [name]: the name itself, then the numbers after the one it has (`plan 2.md` goes on with
 * `plan 3.md`). A name longer than [NAME_BYTES] is not tried, and the names end there.
 */
fun namesToTry(name: String, folder: Boolean): Sequence<String> = sequence {
  yield(name)
  val dot = if (folder) -1 else name.lastIndexOf('.')
  val stem = if (dot <= 0) name else name.substring(0, dot)
  val ending = if (dot <= 0) "" else name.substring(dot)
  val own = Regex("^(.+) (\\d{1,6})$").matchEntire(stem)?.takeIf { it.groupValues[2].toInt() >= 2 }
  val base = own?.groupValues?.get(1) ?: stem
  val start = own?.groupValues?.get(2)?.toInt()?.plus(1) ?: 2
  for (n in start until start + 10_000) {
    val next = "$base $n$ending"
    if (next.toByteArray(Charsets.UTF_8).size > NAME_BYTES) return@sequence
    yield(next)
  }
}

/**
 * How an act ended. [done] and [left] are paths from the folder's top, or for a copy the copied name and the paths
 * below it. [reason] says what went wrong; null when all was done. [made] is the new path from the top of the folder
 * it went into; null when nothing was made.
 */
data class ActEnd(val done: List<String>, val left: List<String>, val reason: String?, val made: String? = null)

/** A name in a folder that is held by its file key: the folder must still be that folder when the act is done. */
data class Spot(val folder: Path, val key: Any?, val name: String)

/** How a rename ended when it did not fail: done, two disks, or a disk that cannot rename in one step. */
enum class Moved { DONE, OTHER_DISK, NOT_HERE }

/** Moves a name to a name that is free. Fails with [FileAlreadyExistsException] when it is taken, in one step. */
internal fun interface ExclusiveRename {
  fun move(from: Spot, to: Spot): Moved

  companion object {
    /** The system's own call ([NativeFolders.renameExclusive]). A system without it refuses ([UNSAFE_SYSTEM]). */
    val System: ExclusiveRename = ExclusiveRename { from, to ->
      when (NativeFolders.renameExclusive(from.folder, from.key, from.name, to.folder, to.key, to.name)) {
        NativeFolders.Renamed.DONE -> Moved.DONE
        NativeFolders.Renamed.OTHER_DISK -> Moved.OTHER_DISK
        NativeFolders.Renamed.NOT_HERE -> Moved.NOT_HERE
        // A system with no known calls: the JDK cannot rename there without a look first, so j3 does not.
        null -> throw IOException(UNSAFE_SYSTEM)
      }
    }
  }
}

/** Why [name] cannot be the name of a moved or copied file; null when it can. */
private fun nameRefusal(name: String): String? = when {
  name.isEmpty() || name == "." || name == ".." || '/' in name || name.any { it.isISOControl() } -> "$name is not the name of one file."
  j3.disk.isGitName(name) -> WHY_GIT
  j3.agents.ON_WINDOWS && j3.disk.windowsNameProblem(name) != null -> "$name ${j3.disk.windowsNameProblem(name)}."
  name.toByteArray(Charsets.UTF_8).size > NAME_BYTES -> "The name is too long."
  else -> null
}

/** Whether [place] is [folder] or lies below it, by the file keys of [place] and the folders above it: another case of a name or a link changes nothing. */
private fun inside(folder: Path, place: Path): Boolean {
  val key = attributes(folder).fileKey() ?: return place.toRealPath().startsWith(folder.toRealPath())
  var at: Path? = place
  while (at != null) {
    val now = try { j3.disk.attributesOf(at).fileKey() } catch (_: IOException) { null }
    if (sameKey(now, key)) return true
    at = at.parent
  }
  return false
}

/**
 * Whether [folder] is a repository or holds one: a `.git` at any depth, a folder or the file of a worktree or a
 * submodule. Links are not entered. Null when that is not known: a folder could not be read, or there are more
 * than [limit] entries. Reads the disk: not for the UI thread.
 */
internal fun holdsRepository(folder: Path, limit: Int = 200_000): Boolean? {
  var count = 0
  var found = false
  var failed = false
  Files.walkFileTree(folder, object : SimpleFileVisitor<Path>() {
    private fun look(path: Path): FileVisitResult {
      if (path != folder && path.fileName.toString().equals(".git", ignoreCase = true)) found = true
      // A bare repository has no .git: its HEAD, objects and refs lie in it.
      if (Files.isRegularFile(path.resolve("HEAD"), NOFOLLOW) && Files.isDirectory(path.resolve("objects"), NOFOLLOW) && Files.isDirectory(path.resolve("refs"), NOFOLLOW)) found = true
      if (++count > limit) failed = true
      return if (found || failed) FileVisitResult.TERMINATE else FileVisitResult.CONTINUE
    }

    override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
      val then = look(dir)
      // A junction of Windows is a link, and is not entered. The JDK calls it a folder that is something else too.
      return if (then == FileVisitResult.CONTINUE && dir != folder && attrs.isOther && j3.disk.isLink(dir)) FileVisitResult.SKIP_SUBTREE else then
    }

    override fun visitFile(file: Path, attrs: BasicFileAttributes) = look(file)
    override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
      failed = true
      return FileVisitResult.TERMINATE
    }
  })
  return if (found) true else if (failed) null else false
}

/**
 * The one engine of the acts of Files that change the disk. Nothing is ever written over: each name is made with a
 * call that refuses a taken one, in a folder that is held open and must be the folder that was looked at. Nothing is
 * erased: a move to another disk is a whole copy, and then the old one goes to [trash]. A link is moved or copied as
 * a link and never entered. Reads and writes the disk: not for the UI thread.
 */
internal class FileActs(
  private val trash: (Path) -> Unit,
  private val rename: ExclusiveRename = ExclusiveRename.System,
  /** Runs after each file of a copy is written, with the file it was copied from: for tests of a file that changes meanwhile. */
  private val afterCopy: (Path) -> Unit = {},
) {
  /**
   * Moves [from] to [name] in [into]. A taken name, also one taken a moment ago, refuses. A repository, or a folder
   * that holds one, is not moved (call 13), and a folder does not go into itself.
   */
  fun move(from: OnDisk, into: Into, name: String, fromKey: Any? = null): ActEnd = move(from, into, name, byCopy = true, fromKey = fromKey)

  /**
   * Renames [from] to [name] in its own folder, as [move] does. A disk that cannot rename it in one step refuses:
   * a rename never copies, and puts nothing in the Trash.
   */
  fun rename(from: OnDisk, name: String, fromKey: Any? = null): ActEnd = move(from, Into(from.root, from.parent, from.parentKey), name, byCopy = false, fromKey = fromKey)

  private fun move(from: OnDisk, into: Into, name: String, byCopy: Boolean, fromKey: Any?): ActEnd {
    val label = from.relative
    fun refused(reason: String) = ActEnd(emptyList(), listOf(label), reason)
    nameRefusal(name)?.let { return refused(it) }
    try {
      if (from.kind == RowKind.FOLDER) {
        when (holdsRepository(from.file)) {
          true -> return refused("$label is a repository, or holds one: j3 does not move it.")
          null -> return refused("j3 could not look at all of $label, so it is not moved.")
          false -> {}
        }
        if (inside(from.file, into.folder)) return refused("$label cannot go into itself.")
      }
    }
    catch (_: IOException) {
      return refused("j3 could not look at $label.")
    }
    // The file the caller saw, by its key: one that took its place during the look above is not moved.
    if (fromKey != null) {
      val now = try { attributes(from.file).fileKey() } catch (_: IOException) { null }
      if (!sameKey(now, fromKey)) return refused("$label is another file now. Nothing was done.")
    }
    val made = (names(into.root, into.folder) + name).joinToString("/")
    val how = try {
      rename.move(Spot(from.parent, from.parentKey, from.name), Spot(into.folder, into.key, name))
    }
    catch (_: FileAlreadyExistsException) {
      return refused("$name is already there. Nothing was done.")
    }
    catch (_: NoSuchFileException) {
      return refused("$label is gone. Nothing was done.")
    }
    catch (e: IOException) {
      return refused("$label could not be moved: ${e.message}. Nothing was done.")
    }
    return when (how) {
      Moved.DONE -> ActEnd(listOf(label), emptyList(), null, made)
      Moved.OTHER_DISK, Moved.NOT_HERE -> if (byCopy) moveByCopy(from, into, name, label) else refused("This disk cannot rename $label in one step. Nothing was done.")
    }
  }

  /** A move that the disk cannot do in one step: a whole copy, a look at the old one, and then the old one to the Trash. */
  private fun moveByCopy(from: OnDisk, into: Into, name: String, label: String): ActEnd {
    // The folder of the old one is held by its key: one that is a link now leads elsewhere, and nothing there is copied or put in the Trash.
    fun inPlace(): Boolean = try { stillInside(from.root, names(from.root, from.parent), from.parentKey) } catch (_: IOException) { false }
    if (!inPlace()) return ActEnd(emptyList(), listOf(label), "$label is not where it was. Nothing was done.")
    val before = try { attributes(from.file) } catch (_: IOException) { return ActEnd(emptyList(), listOf(label), "$label is gone. Nothing was done.") }
    val copied = copyWhole(from.file, from.kind, into, sequenceOf(name), label)
    val made = copied.made ?: return ActEnd(emptyList(), listOf(label), copied.reason)
    if (copied.left.isNotEmpty() || copied.changed.isNotEmpty()) {
      val why = if (copied.left.isNotEmpty()) copied.reason else "Some of it changed while it was copied."
      return ActEnd(emptyList(), listOf(label), "$label was copied to $made only in part, so the old one stays. $why", made)
    }
    val now = try { attributes(from.file) } catch (_: IOException) { null }
    // Every file, folder and link that was copied is looked at again: one that changed after its copy keeps the old one.
    val same = inPlace() && now != null && sameKey(now.fileKey(), before.fileKey()) && kindOf(now) == from.kind &&
               (from.kind != RowKind.FILE || now.size() == before.size() && now.lastModifiedTime() == before.lastModifiedTime()) &&
               copied.stamps.all { (path, stamp) -> stampOf(path) == stamp }
    if (!same) return ActEnd(listOf(made), listOf(label), "$label changed while it was copied to $made, so the old one stays.", made)
    val stays = "$label was copied to $made, but the old one could not be moved to the Trash. Both are there."
    try {
      trash(from.file)
    }
    catch (_: Exception) {
      return ActEnd(listOf(made), listOf(label), stays, made)
    }
    // The Trash can say nothing and do nothing: the old one is looked at with no link followed.
    if (Files.exists(from.file, NOFOLLOW)) return ActEnd(listOf(made), listOf(label), stays, made)
    return ActEnd(listOf(label), emptyList(), null, made)
  }

  /**
   * Copies [from], which must still be of [kind], into [into] under the first free name of [names]. Each file is made
   * new, and each folder too; the mode and the time are kept; a link is made as a link; what cannot be read and what
   * is no file, folder or link (a pipe) is left out and named. A folder does not go into itself.
   */
  fun copy(from: Path, kind: RowKind, into: Into, names: Sequence<String>): ActEnd {
    val label = from.fileName?.toString() ?: from.toString()
    val copied = copyWhole(from, kind, into, names, label)
    if (copied.made == null) return ActEnd(emptyList(), listOf(label), copied.reason)
    // A file that changed while it was copied can be copied half old, half new: it is named with what was not copied whole.
    val left = (copied.left + copied.changed.filter { it !in copied.left }).sorted()
    val reason = copied.reason ?: when (left.size) {
      0 -> null
      1 -> "${left[0]} changed while it was copied."
      else -> "${left.size} files changed while they were copied."
    }
    return ActEnd(listOf(label), left, reason, copied.made)
  }

  private class Copied(val made: String?, val left: List<String>, val changed: List<String>, val reason: String?, val stamps: List<Pair<Path, String>> = emptyList())

  private class Tally {
    val left = ArrayList<String>()
    val changed = ArrayList<String>()

    /** What each copied file, folder and link was, by its path, to be looked at again before the old one goes. */
    val stamps = ArrayList<Pair<Path, String>>()
  }

  /** What lies at [path] now, in words that differ when it changed: a file by its key, size and time, a folder by its key and names, a link by where it leads. */
  private fun stampOf(path: Path): String? = try {
    val seen = attributes(path)
    when {
      seen.isSymbolicLink -> "link ${Files.readSymbolicLink(path)}"
      seen.isDirectory -> "folder ${seen.fileKey()} " + Files.newDirectoryStream(path).use { stream -> stream.map { it.fileName.toString() }.sorted().joinToString("/") }
      else -> "file ${seen.fileKey()} ${seen.size()} ${seen.lastModifiedTime().toMillis()}"
    }
  }
  catch (_: IOException) {
    null
  }

  /** A file of a copy that is left out. */
  private class Skip : IOException()

  private fun copyWhole(from: Path, kind: RowKind, into: Into, names: Sequence<String>, label: String): Copied {
    fun none(reason: String) = Copied(null, listOf(label), emptyList(), reason)
    val seen = try { attributes(from) } catch (_: NoSuchFileException) { return none("$label is gone.") } catch (_: IOException) { return none("j3 could not look at $label.") }
    if (kindOf(seen) != kind) return none("$label is another kind of file now.")
    try {
      if (kind == RowKind.FOLDER && inside(from, into.folder)) return none("A folder cannot go into itself.")
    }
    catch (_: IOException) {
      return none("j3 could not look at $label.")
    }
    val tally = Tally()
    return try {
      openDest(into).use { dest ->
        for (name in names) {
          if (nameRefusal(name) != null) continue
          try {
            place(from, seen, null, dest, name, label, tally)
          }
          catch (_: FileAlreadyExistsException) {
            continue
          }
          val made = (names(into.root, into.folder) + name).joinToString("/")
          val reason = when (tally.left.size) {
            0 -> null
            1 -> "${tally.left[0]} was not copied whole."
            else -> "${tally.left.size} files were not copied whole."
          }
          return@use Copied(made, tally.left.toList(), tally.changed.toList(), reason, tally.stamps.toList())
        }
        none("There is no free name for $label in ${into.relative.ifEmpty { into.folder.fileName?.toString() ?: "the folder" }}.")
      }
    }
    catch (_: Skip) {
      none("$label is not a file, a folder or a link.")
    }
    catch (e: IOException) {
      none("$label could not be copied: ${e.message ?: "the disk refused"}.")
    }
  }

  /**
   * Copies [from], seen as [seen], to [name] in [dest]. [within] is the folder of the source that holds [from], held
   * open: [from] is read from it by its own name, with no link followed, wherever the path of that folder leads by
   * now. Null for the top of the copy. Fails with [FileAlreadyExistsException] only when [name] itself is taken,
   * before anything is made; what goes wrong below it is put in [tally].
   */
  private fun place(from: Path, seen: BasicFileAttributes, within: HeldSource?, dest: Dest, name: String, label: String, tally: Tally) {
    val own = from.fileName.toString()
    var made: Any? = null
    fun now(): BasicFileAttributes? = try { within?.attributes(own) ?: attributes(from) } catch (_: IOException) { null }
    when {
      seen.isSymbolicLink -> {
        val target = if (within != null) from.fileSystem.getPath(within.link(own)) else Files.readSymbolicLink(from)
        // The link is made again from the text of its target: one whose bytes that text does not give back is left out.
        if (from.fileSystem.getPath(target.toString()) != target) throw IOException("$label names a place that cannot be written in this system's encoding")
        dest.link(name, target)
        tally.stamps += from to "link $target"
      }
      seen.isDirectory -> {
        // The folder is held open, and must be the one that was seen: one that became a link is not entered.
        (within?.folder(own, seen.fileKey()) ?: openSource(from, seen.fileKey())).use { folder ->
          val listed = folder.list()
          tally.stamps += from to "folder ${seen.fileKey()} " + listed.joinToString("/")
          dest.folder(name).use { inner ->
            made = inner.key()
            for (child in listed) {
              val below = "$label/$child"
              try {
                place(from.resolve(child), folder.attributes(child), folder, inner, child, below, tally)
              }
              catch (_: IOException) {
                tally.left += below
              }
            }
          }
        }
        dest.keep(name, seen, modeOf(from, seen), made)
        val after = now()
        if (after?.lastModifiedTime() != seen.lastModifiedTime()) tally.changed += label
      }
      seen.isRegularFile -> {
        // The old one is opened first: a file that cannot be read makes nothing.
        (within?.open(own) ?: FileChannel.open(from, StandardOpenOption.READ, NOFOLLOW)).use { input ->
          val output = dest.file(name)
          // What was made, by its key: a file that takes its name later does not get its mode.
          made = try { dest.keyOf(name) } catch (_: IOException) { null }
          // From here the new file is there: what fails names it, also a close that fails, and a move keeps the old one.
          try {
            output.use {
              val buffer = ByteBuffer.allocate(64 * 1024)
              while (input.read(buffer) >= 0) {
                buffer.flip()
                while (buffer.hasRemaining()) output.write(buffer)
                buffer.clear()
              }
            }
          }
          catch (_: IOException) {
            tally.left += label
            return
          }
        }
        tally.stamps += from to "file ${seen.fileKey()} ${seen.size()} ${seen.lastModifiedTime().toMillis()}"
        afterCopy(from)
        dest.keep(name, seen, modeOf(from, seen), made)
        val after = now()
        if (after == null || after.size() != seen.size() || after.lastModifiedTime() != seen.lastModifiedTime() || !sameKey(after.fileKey(), seen.fileKey())) tally.changed += label
      }
      else -> throw Skip()
    }
  }

  /**
   * The whole mode of [from], set-id and sticky bits included, when what lies at its path is still what was [seen];
   * null when the system does not say or it is another file now: then the permissions of [seen] are kept.
   */
  private fun modeOf(from: Path, seen: BasicFileAttributes): Int? = try {
    val read = Files.readAttributes(j3.checkpoints.jdkFileSystem().getPath(from.toString()), "unix:mode,fileKey", NOFOLLOW)
    (read["mode"] as? Int)?.takeIf { sameKey(read["fileKey"], seen.fileKey()) }
  }
  catch (_: Exception) {
    null
  }

  /** A folder of the source of a copy, held open: what is in it is read from it by name, and no link is followed. */
  private class HeldSource(
    private val held: SecureDirectoryStream<Path>, private val ops: FolderOps, private val names: List<String>, private val files: FileSystem, private val owner: Boolean,
  ) : AutoCloseable {
    fun key(): Any? = held.getFileAttributeView(BasicFileAttributeView::class.java).readAttributes().fileKey()

    /** The names in it, once. */
    fun list(): List<String> = held.map { it.fileName.toString() }.sorted()

    /** What lies at [name] in it, no link followed: with the mode where the system has one. */
    fun attributes(name: String): BasicFileAttributes {
      val path = files.getPath(name)
      return held.getFileAttributeView(path, PosixFileAttributeView::class.java, NOFOLLOW)?.readAttributes()
             ?: held.getFileAttributeView(path, BasicFileAttributeView::class.java, NOFOLLOW).readAttributes()
    }

    fun open(name: String): SeekableByteChannel = held.newByteChannel(files.getPath(name), setOf(StandardOpenOption.READ, NOFOLLOW))

    /** The folder [name] in it, held open; it must be the folder that [key] names. */
    fun folder(name: String, key: Any?): HeldSource {
      val inner = held.newDirectoryStream(files.getPath(name), NOFOLLOW)
      val secure = inner as? SecureDirectoryStream<Path> ?: run {
        inner.close()
        throw IOException("$name could not be held open")
      }
      val folder = HeldSource(secure, ops, names + name, files, owner = false)
      val same = try { sameKey(folder.key(), key) } catch (e: Exception) { folder.close(); throw e }
      if (!same) {
        folder.close()
        throw IOException("$name is not the folder it was")
      }
      return folder
    }

    /** Where the link [name] in it leads, read and not followed. */
    fun link(name: String): String = ops.readLink(names, name, key())

    override fun close() {
      try {
        held.close()
      }
      finally {
        if (owner) ops.close()
      }
    }
  }

  /** The folder [folder] of the source of a copy, held open; it must be the folder that [key] names, and no link. */
  private fun openSource(folder: Path, key: Any?): HeldSource {
    // A system that cannot hold a folder open could lead the copy along a link that comes meanwhile: j3 does not copy so.
    val ops = NativeFolders.open(folder, key ?: throw IOException("${folder.fileName} could not be looked at")) ?: throw IOException(UNSAFE_SYSTEM)
    try {
      val files = j3.checkpoints.jdkFileSystem()
      val stream = j3.disk.openFolder(files.getPath(folder.toString()))
      val held = stream as? SecureDirectoryStream<Path>
      if (held == null) {
        stream.close()
        throw IOException(UNSAFE_SYSTEM)
      }
      val same = try { sameKey(held.getFileAttributeView(BasicFileAttributeView::class.java).readAttributes().fileKey(), key) } catch (e: Exception) { held.close(); throw e }
      if (!same) {
        held.close()
        throw IOException("${folder.fileName} is not the folder it was")
      }
      return HeldSource(held, ops, emptyList(), files, owner = true)
    }
    catch (e: Exception) {
      ops.close()
      throw e
    }
  }

  /** Where a copy writes: one folder, held open, in which names are made and never replaced. */
  private interface Dest : AutoCloseable {
    /** A new file at [name]; [FileAlreadyExistsException] when it is taken. */
    fun file(name: String): SeekableByteChannel

    /** A new folder at [name], held open; [FileAlreadyExistsException] when it is taken. */
    fun folder(name: String): Dest

    /** A new link at [name] that names [target]. */
    fun link(name: String, target: Path)

    /** The key of this folder. */
    fun key(): Any?

    /** The key of what lies at [name] in it, no link followed. */
    fun keyOf(name: String): Any?

    /**
     * Gives [name] the time of [seen], and its whole [mode]; with no [mode], the permissions of [seen]. The whole mode
     * goes only to the file that [made] names.
     */
    fun keep(name: String, seen: BasicFileAttributes, mode: Int?, made: Any?)

    override fun close()
  }

  /** The folder of [into], held open; it must be the folder that was looked at. */
  private fun openDest(into: Into): Dest {
    // A system that cannot hold a folder open could be led out of it by a link that comes meanwhile: j3 does not copy there.
    val ops = NativeFolders.open(into.root, j3.disk.attributesOf(into.root).fileKey()) ?: throw IOException(UNSAFE_SYSTEM)
    try {
      val files = j3.checkpoints.jdkFileSystem()
      val stream = j3.disk.openFolder(files.getPath(into.folder.toString()))
      val held = stream as? SecureDirectoryStream<Path>
      if (held == null) {
        stream.close()
        throw IOException(UNSAFE_SYSTEM)
      }
      if (!sameKey(held.getFileAttributeView(BasicFileAttributeView::class.java).readAttributes().fileKey(), into.key)) {
        held.close()
        throw IOException("${into.folder.fileName} is not the folder it was")
      }
      return HeldDest(held, ops, names(into.root, into.folder), files, owner = true)
    }
    catch (e: Exception) {
      ops.close()
      throw e
    }
  }

  /** A folder held open by the system: each name is made in it, and a folder below it is opened from it with no link followed. */
  private class HeldDest(
    private val held: SecureDirectoryStream<Path>, private val ops: FolderOps, private val names: List<String>, private val files: FileSystem, private val owner: Boolean,
  ) : Dest {
    override fun key(): Any? = held.getFileAttributeView(BasicFileAttributeView::class.java).readAttributes().fileKey()

    override fun keyOf(name: String): Any? = held.getFileAttributeView(files.getPath(name), BasicFileAttributeView::class.java, NOFOLLOW).readAttributes().fileKey()

    override fun file(name: String): SeekableByteChannel =
      held.newByteChannel(files.getPath(name), setOf(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, NOFOLLOW))

    override fun folder(name: String): Dest {
      ops.makeFolder(names, name, key())
      val inner = held.newDirectoryStream(files.getPath(name), NOFOLLOW)
      val secure = inner as? SecureDirectoryStream<Path> ?: run {
        inner.close()
        throw IOException("$name could not be held open")
      }
      return HeldDest(secure, ops, names + name, files, owner = false)
    }

    override fun link(name: String, target: Path) = ops.makeLink(names, name, target.toString(), key())

    override fun keep(name: String, seen: BasicFileAttributes, mode: Int?, made: Any?) {
      if (seen.isSymbolicLink) return
      // Only what this copy made: a file that took its name meanwhile keeps its own time and mode.
      val still = made != null && try { sameKey(keyOf(name), made) } catch (_: IOException) { false }
      if (!still) return
      // The bytes are copied; a mode or a time that the disk does not take is not a reason to stop. The one does not
      // wait for the other.
      val posix = try { held.getFileAttributeView(files.getPath(name), PosixFileAttributeView::class.java, NOFOLLOW) } catch (_: Exception) { null }
      try {
        (posix ?: held.getFileAttributeView(files.getPath(name), BasicFileAttributeView::class.java, NOFOLLOW))?.setTimes(seen.lastModifiedTime(), null, null)
      }
      catch (_: IOException) {
      }
      // The whole mode, with the set-id and sticky bits that the permissions leave out.
      val whole = mode != null && try { ops.setMode(names, name, key(), mode, made); true } catch (_: IOException) { false }
      if (!whole && posix != null) try {
        (seen as? PosixFileAttributes)?.let { posix.setPermissions(it.permissions()) }
      }
      catch (_: IOException) {
      }
    }

    override fun close() {
      held.close()
      if (owner) ops.close()
    }
  }
}

/**
 * The system's own Trash, for a [FileActs] of the app, through the platform's `TrashBin`: the Trash of macOS, and on
 * Linux that of the desktop. On Windows it is j3's own call ([j3.disk.recycle]): the platform's erases, with no
 * word, what the disk has no Trash for. It fails when this system has no Trash ([supported]), and when [move] did not take a
 * row that is still there. A Trash that says nothing and does nothing is found by the look that each caller makes
 * afterwards with no link followed.
 */
internal fun systemTrash(
  path: Path,
  /** Whether the system has a Trash: the platform's own look, also for the Trash of a Linux desktop. Windows always has one. */
  supported: () -> Boolean = if (j3.agents.ON_WINDOWS) { -> true } else com.intellij.util.io.TrashBin::isSupported,
  move: (Path) -> Unit = if (j3.agents.ON_WINDOWS) { it -> j3.disk.recycle(it) } else com.intellij.util.io.TrashBin::moveToTrash,
) {
  if (!supported()) throw IOException("This system has no Trash.")
  move(path)
}
