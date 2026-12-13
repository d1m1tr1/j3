package j3.ui.right

import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/** A file inside a thread's folder: where it really is, and its path from the folder's top with `/` between the names. */
data class FolderFile(val file: Path, val relative: String)

/**
 * [path] as a file inside [folder]; null when it is not inside it. [path] comes from an agent or from git, absolute
 * or relative to the folder. Links are followed first: a path that leaves the folder through a link is refused, and
 * so is a link that leads nowhere. A file that does not exist is accepted when its place is inside the folder.
 * Reads the disk: not for the UI thread.
 */
fun insideFolder(folder: Path, path: String): FolderFile? = (lookInside(folder, path) as? Inside.Found)?.file

/** What a look for a path in a folder gave: the file, that the path is not inside the folder, or that the disk did not say. */
sealed interface Inside {
  data class Found(val file: FolderFile) : Inside
  /** The path leaves the folder, names nothing, or is a link that leads nowhere. */
  data object Outside : Inside
  /** The folder or a step of the path could not be asked: nothing is known of the path. */
  data object Failed : Inside
}

/**
 * [insideFolder] with a failure told from an absence: a path that the disk did not answer for is [Inside.Failed],
 * never [Inside.Outside]. Reads the disk: not for the UI thread.
 */
fun lookInside(folder: Path, path: String): Inside {
  if (path.isEmpty()) return Inside.Outside
  try {
    val root = folder.toRealPath()
    val asked = folder.fileSystem.getPath(path)
    val written = (if (asked.isAbsolute) asked else root.resolve(asked)).normalize()
    // The longest start of the path that exists is resolved with its links; the rest is plain names under it.
    var existing: Path? = written
    while (existing != null && !Files.exists(existing, LinkOption.NOFOLLOW_LINKS)) existing = existing.parent
    if (existing == null) return Inside.Outside
    val real = existing.toRealPath()
    val file = if (existing == written) real else real.resolve(existing.relativize(written)).normalize()
    if (file == root || !file.startsWith(root)) return Inside.Outside
    return Inside.Found(FolderFile(file, root.relativize(file).joinToString("/")))
  }
  catch (_: java.nio.file.NoSuchFileException) {
    // A link that leads nowhere, or a step that went away in this moment: the path names no file.
    return Inside.Outside
  }
  catch (_: IOException) {
    return Inside.Failed
  }
  catch (_: SecurityException) {
    return Inside.Failed
  }
  catch (_: java.nio.file.InvalidPathException) {
    return Inside.Outside
  }
}

/**
 * What lies at git's [path] in [folder], as the new side of a diff; null when [path] is not a path below the folder.
 * A link is the text of the place it names, as git has it: the file it leads to is not opened. A file is opened
 * from the folder down with no link followed ([j3.changes.readInside]): a folder on the way that is a link, also one
 * that becomes a link while the file is read, gives [FileText.Missing]. Reads the disk: not for the UI thread.
 */
fun changedText(folder: Path, path: String, maxBytes: Long = MAX_SHOWN_BYTES): FileText? {
  if (j3.changes.namesOf(path) == null) return null
  j3.changes.linkPlace(folder, path)?.let { return FileText.Text(it) }
  return textInside(folder, path, maxBytes)
}

/**
 * The plain file at git's [path] in [folder] as text, opened from the folder down with no link followed and within
 * a time limit ([j3.changes.readInside]). No more than [maxBytes] and one byte are read, whatever the file's size.
 * A file larger than that is told by its size, and a binary file by its first bytes, before the rest is read.
 */
private fun textInside(folder: Path, path: String, maxBytes: Long): FileText = try {
  j3.changes.readInside(folder, path) { channel ->
    if (channel.size() > maxBytes) FileText.TooLarge
    else {
      val start = j3.changes.firstBytes(channel, BINARY_SNIFF_BYTES)
      if (start.any { it == 0.toByte() }) FileText.Binary
      else {
        // The file can grow after its size was asked: the read has its own limit.
        val bytes = start + j3.changes.firstBytes(channel, (maxBytes + 1 - start.size).toInt().coerceAtLeast(0))
        if (bytes.size > maxBytes) FileText.TooLarge else FileText.Text(bytes.decodeToString())
      }
    }
  }
}
catch (_: IOException) {
  FileText.Missing
}

/** What reading a file as text gave. */
sealed interface FileText {
  data class Text(val text: String) : FileText
  data object Binary : FileText
  data object TooLarge : FileText

  /** Not there, not a plain file, or not readable. */
  data object Missing : FileText
}

/** Files up to this size are shown as text in the right panel. */
const val MAX_SHOWN_BYTES = 1_000_000L

/**
 * Why the Files window opens no tab for the file at [path] of [folder]: the file is binary, or too large to show as
 * text. Null for a file that it opens. Null also for a picture and a PDF: their tab reads the file itself, and the
 * file is not read as text here. The name that counts is the name of the file that the path leads to, links
 * followed: the tab opens that file. A path that is not inside the folder gives null, and is refused where the tab
 * opens. Reads the disk: not for the UI thread.
 */
fun notShownReason(folder: Path, path: String, maxBytes: Long = MAX_SHOWN_BYTES): String? {
  val inside = insideFolder(folder, path) ?: return null
  if (opensInOwnTab(inside.file.fileName?.toString().orEmpty())) return null
  return when (readText(folder, inside, maxBytes)) {
    FileText.TooLarge -> previewMessage(PreviewKind.TOO_LARGE)
    FileText.Binary -> previewMessage(PreviewKind.BINARY)
    else -> null
  }
}

/**
 * [file] of [folder] as text, when it is a plain file of [maxBytes] at most with no NUL in its first bytes. [file]
 * is what [insideFolder] gave for [folder]: no part of its path was a link then. The file is opened from the folder
 * down with no link followed, and within a time limit ([j3.changes.readInside]). A file or a folder on the way that
 * was replaced by a link in the meantime gives [FileText.Missing], and what the link leads to is not opened. So does
 * a file that cannot be read in time. Reads the disk: not for the UI thread.
 */
fun readText(folder: Path, file: FolderFile, maxBytes: Long = MAX_SHOWN_BYTES): FileText {
  val root = try { folder.toRealPath() } catch (_: IOException) { return FileText.Missing }
  // The file is named from the folder down: a path that does not lie in it names no file here.
  if (!file.file.startsWith(root) || root.relativize(file.file).joinToString("/") != file.relative) return FileText.Missing
  return textInside(root, file.relative, maxBytes)
}

private const val BINARY_SNIFF_BYTES = 8_000

/** What the disk says of paths: those that are [gone], and the [links] among them with where each leads, empty when that could not be read. */
data class PathLook(val gone: Set<String>, val links: Map<String, String>)

/**
 * What the disk says of [paths] of [folder]: the ones that are not there, and the links with where each leads as it is
 * written. A path is looked at only as a name below the folder: one that is absolute or steps up is left out, and no
 * link is followed. A path behind a folder that is a link leads elsewhere: it is neither gone nor a link. Nor is a
 * path that the disk refuses to speak of. A name with U+FFFD in it was no UTF-8 for git, so a look by that name says
 * nothing. A path that is a folder now while other paths lie in it is gone as a file. Reads the disk: not for the UI thread.
 */
fun lookAtPaths(folder: Path, paths: List<String>): PathLook {
  val gone = HashSet<String>()
  val links = LinkedHashMap<String, String>()
  val folders = ArrayList<String>()
  // Each folder on the way is asked once, whatever the number of files in it.
  val ways = HashMap<String, Way>()
  fun way(path: String): Way {
    if (path.isEmpty()) return Way.FOLDER
    ways[path]?.let { return it }
    val found = when (val above = way(path.substringBeforeLast('/', ""))) {
      Way.FOLDER, Way.UNKNOWN -> when (val at = lookAt(folder, path)) {
        Way.FILE -> Way.GONE
        Way.GONE -> if (above == Way.UNKNOWN) Way.UNKNOWN else Way.GONE
        else -> at
      }
      else -> above
    }
    ways[path] = found
    return found
  }
  for (path in paths) {
    if (path.isEmpty() || path.startsWith("/") || path.split('/').any { it == ".." }) continue
    val name = path.trimEnd('/')
    val above = way(name.substringBeforeLast('/', ""))
    if (above == Way.LINK) continue
    val unsure = '\uFFFD' in name
    if (above == Way.GONE) {
      if (!unsure) gone += path
      continue
    }
    when (lookAt(folder, name)) {
      Way.GONE -> if (!unsure && above == Way.FOLDER) gone += path
      Way.LINK -> links[path] = try { Files.readSymbolicLink(folder.resolve(name)).toString() } catch (_: IOException) { "" } catch (_: UnsupportedOperationException) { "" }
      Way.FOLDER -> folders += path
      Way.FILE, Way.UNKNOWN -> {}
    }
  }
  // A submodule is a folder with no path in it here.
  for (path in folders) if (!path.endsWith("/") && path in ways) gone += path
  return PathLook(gone, links)
}

private enum class Way { FOLDER, FILE, LINK, GONE, UNKNOWN }

/** What is at [path] below [folder], no link followed. */
private fun lookAt(folder: Path, path: String): Way = try {
  val found = Files.readAttributes(folder.resolve(path), java.nio.file.attribute.BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
  if (found.isSymbolicLink) Way.LINK else if (found.isDirectory) Way.FOLDER else Way.FILE
}
catch (_: java.nio.file.NoSuchFileException) { Way.GONE }
catch (_: IOException) { Way.UNKNOWN }
catch (_: SecurityException) { Way.UNKNOWN }
catch (_: java.nio.file.InvalidPathException) { Way.UNKNOWN }

/** The links among [paths] of [folder], as [lookAtPaths] finds them. Reads the disk: not for the UI thread. */
fun linksAmong(folder: Path, paths: List<String>): Map<String, String> = lookAtPaths(folder, paths).links

/**
 * The empty folders of [folder] that the list does not name: git lists files, never an empty folder. [paths] are the
 * files that were listed and [ignored] what git ignores (a folder ends in `/`); [skip] are folders not to look into,
 * as the repositories that are not read; [repositories] are the tops of the repositories inside that are read, which
 * the list may not name. Each folder of the list is read once, and a folder that it does not name is
 * walked: when it holds folders only, the last ones of each chain are empty folders. A folder that holds anything
 * else, a `.git` too, is not one: git left it out for a reason. No link is followed, also not one on the way to a
 * folder of the list. At most [most] folders are read and [names] names that the list does not have are looked at;
 * what was not looked at is not said. Paths have `/` between the names, in order. Reads the disk: not for the UI thread.
 */
fun emptyFolders(
  folder: Path, paths: List<String>, ignored: List<String>, skip: Set<String> = emptySet(), most: Int = EMPTY_FOLDERS_READ,
  names: Int = EMPTY_FOLDERS_NAMES, repositories: Set<String> = emptySet(),
): List<String> {
  val known = HashSet<String>()
  known += ""
  val listed = HashSet<String>()
  fun above(path: String) {
    var at = path.substringBeforeLast('/', "")
    while (at.isNotEmpty() && known.add(at)) at = at.substringBeforeLast('/', "")
  }
  for (path in paths) {
    listed += path.trimEnd('/')
    above(path.trimEnd('/'))
  }
  for (top in repositories) if (top.isNotEmpty() && top !in skip) {
    known += top
    above(top)
  }
  val left = HashSet<String>(skip)
  for (entry in ignored) {
    above(entry.trimEnd('/'))
    left += entry.trimEnd('/')
  }
  var read = 0
  var looked = 0
  fun attributes(path: String): java.nio.file.attribute.BasicFileAttributes? = try {
    Files.readAttributes(folder.resolve(path), java.nio.file.attribute.BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
  }
  catch (_: IOException) { null }
  catch (_: SecurityException) { null }
  catch (_: java.nio.file.InvalidPathException) { null }
  // A folder of the list is read only when each folder on the way to it is a folder and no link.
  val plain = HashMap<String, Boolean>()
  fun plainFolder(path: String): Boolean {
    if (path.isEmpty()) return true
    plain[path]?.let { return it }
    val found = plainFolder(path.substringBeforeLast('/', "")) && attributes(path)?.let { it.isDirectory && !it.isSymbolicLink } == true
    plain[path] = found
    return found
  }
  /** Runs [each] on the names in the folder [path], until it says false. False when the folder could not be read. */
  fun names(path: String, each: (String) -> Boolean): Boolean {
    if (read >= most) return false
    read++
    return try {
      Files.newDirectoryStream(if (path.isEmpty()) folder else folder.resolve(path)).use { entries ->
        for (entry in entries) if (!each(entry.fileName.toString())) break
      }
      true
    }
    catch (_: IOException) { false }
    catch (_: SecurityException) { false }
    catch (_: java.nio.file.InvalidPathException) { false }
  }
  /** The folders in [path], or null when it holds anything else, cannot be read, or the names to look at ran out. */
  fun foldersIn(path: String): List<String>? {
    val found = ArrayList<String>()
    var only = true
    val whole = names(path) { name ->
      val at = if (path.isEmpty()) name else "$path/$name"
      if (looked >= names) only = false
      else {
        looked++
        val seen = attributes(at)
        if (name == ".git" || seen == null || !seen.isDirectory || seen.isSymbolicLink) only = false else found += at
      }
      only
    }
    return found.takeIf { whole && only }
  }
  /** The empty folders at the ends of [path], or null when something in it is no folder. */
  fun walk(path: String): List<String>? {
    val inside = foldersIn(path) ?: return null
    if (inside.isEmpty()) return listOf(path)
    val found = ArrayList<String>()
    for (each in inside) found += walk(each) ?: return null
    return found
  }
  val found = java.util.TreeSet<String>()
  for (at in known.sorted()) {
    if (read >= most || looked >= names) break
    if (at in left || !plainFolder(at)) continue
    val candidates = ArrayList<String>()
    names(at) { name ->
      val path = if (at.isEmpty()) name else "$at/$name"
      // A name that the list has costs no look: it is a file of the list, or a folder of it.
      if (name != ".git" && path !in known && path !in listed && path !in left) {
        if (looked >= names) return@names false
        looked++
        if (attributes(path)?.let { it.isDirectory && !it.isSymbolicLink } == true) candidates += path
      }
      true
    }
    for (path in candidates) walk(path)?.let { found += it }
  }
  return found.toList()
}

/** How many folders [emptyFolders] reads at most. */
const val EMPTY_FOLDERS_READ = 3_000

/** How many names that the list does not have [emptyFolders] looks at, at most. */
const val EMPTY_FOLDERS_NAMES = 20_000
