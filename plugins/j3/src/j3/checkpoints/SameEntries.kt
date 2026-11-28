package j3.checkpoints

import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.text.Normalizer
import java.util.Locale

/** What the file system says the entry at [path] is, a link not followed; null when nothing is there or the system cannot tell. */
private fun fileKey(path: Path): Any? = try {
  Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS).fileKey()
}
catch (_: IOException) {
  null
}
catch (_: java.nio.file.InvalidPathException) {
  null
}

/** [name] with the case of its letters turned round; null when it has no letter with a case. */
private fun otherCase(name: String): String? = sequenceOf(name.uppercase(Locale.ROOT), name.lowercase(Locale.ROOT)).firstOrNull { it != name && it.length == name.length }

/**
 * Whether the disk of [folder] takes `A` and `a` for one name. Nothing is made: an entry that is there is asked
 * for in other letters, and the disk says whether that is the same entry. The entry is `.git` when the folder has
 * one, else one of the first entries with a letter. False when the folder has no such entry.
 */
internal fun foldsCase(folder: Path): Boolean {
  val names = try {
    Files.newDirectoryStream(folder).use { all -> all.mapTo(LinkedHashSet()) { it.fileName.toString() } }
  }
  catch (_: IOException) {
    return false
  }
  catch (_: java.nio.file.DirectoryIteratorException) {
    return false
  }
  fun asked(name: String): Boolean? {
    val other = otherCase(name) ?: return null
    // Listed under both: two entries, also when they are two names for the same bytes.
    if (other in names) return false
    val key = fileKey(folder.resolve(name)) ?: return null
    return fileKey(folder.resolve(other)) == key
  }
  return (sequenceOf(".git").filter { it in names } + names.asSequence().take(PROBE_ENTRIES)).firstNotNullOfOrNull { asked(it) } ?: false
}

private const val PROBE_ENTRIES = 64

/** The JDK on macOS hands every name to the system in one normal form: two spellings of one letter are one name there. */
private val ONE_SPELLING = System.getProperty("os.name").startsWith("Mac", ignoreCase = true)

/**
 * Tells which paths of snapshots are one entry on the disk under [root]. A snapshot can hold `A` and `a`, or one
 * letter in two spellings: a repository made on another disk has such names in its index. On a disk that does not
 * tell them apart they are one file, and a change at one name is a change at the other.
 *
 * A name that is there is the file system's to judge. A name that its folder lists is that entry. A name that the
 * folder does not list and that leads to a file all the same is the listed entry it leads to: the one with the
 * same file key. The file key alone is not asked: two listed names for the same bytes are two entries. A name
 * that is not there is compared as text: in one normal form, and without the case of its letters when the disk
 * folds case ([folds]).
 *
 * A path is compared step by step, so `Dir/x` and `dir/x` are one entry where `Dir` and `dir` are.
 *
 * Two paths of one snapshot that are one entry cannot both be put back. A path of one snapshot and a path of
 * another that are one entry can: the file was given the other name, and a restore removes the one and writes the other.
 */
internal class SameEntries(private val root: Path, private val folds: Boolean = foldsCase(root)) {
  /** A folder: the names it [listed] when it was first asked about, and the key of each name asked for. */
  private class Folder(val listed: Set<String>?) {
    val keys = HashMap<String, String>()
    var byText: Map<String, List<String>>? = null
    var byFile: Map<Any, List<String>>? = null
  }

  private val folders = HashMap<String, Folder>()
  private val known = HashMap<String, String>()

  /**
   * What tells the entry at [path] from every other entry. Two paths with the same key are one entry. The key of
   * a folder, with a slash, begins the key of everything in it.
   */
  fun key(path: String): String {
    known[path]?.let { return it }
    val cut = path.lastIndexOf('/')
    val above = if (cut < 0) "" else key(path.substring(0, cut))
    val at = if (cut < 0) root else root.resolve(path.substring(0, cut))
    val key = (if (cut < 0) "" else "$above/") + nameKey(folders.getOrPut(above) { Folder(names(at)) }, at, path.substring(cut + 1))
    known[path] = key
    return key
  }

  /** Whether [path] is the entry with the key [key], or lies in it. */
  fun atOrIn(path: String, key: String): Boolean = key(path).let { it == key || it.startsWith("$key/") }

  /** Whether [path] is an entry with one of [keys], or lies in one. */
  fun within(path: String, keys: Set<String>): Boolean = keys.isNotEmpty() && key(path).let { key -> key in keys || above(key).any { it in keys } }

  /** The keys of the folders that the entry with [key] lies in, the outermost first. */
  private fun above(key: String): Sequence<String> = generateSequence(key.indexOf('/')) { key.indexOf('/', it + 1) }.takeWhile { it >= 0 }.map { key.substring(0, it) }

  /**
   * The entries that the files [paths] of one snapshot cannot all have on this disk, by key, each with its paths:
   * two or more paths that are one entry, and a path that is a file with the paths that lie in it.
   */
  fun conflicts(paths: Collection<String>): Map<String, List<String>> {
    val byKey = LinkedHashMap<String, MutableList<String>>()
    for (path in paths.distinct()) byKey.getOrPut(key(path)) { ArrayList() } += path
    val found = LinkedHashMap<String, MutableList<String>>()
    for ((key, same) in byKey) {
      val entry = above(key).firstOrNull { it in byKey } ?: key.takeIf { same.size > 1 } ?: continue
      found.getOrPut(entry) { ArrayList(if (entry == key) emptyList() else byKey.getValue(entry)) } += same
    }
    return found.mapValues { it.value.distinct() }
  }

  private fun nameKey(folder: Folder, at: Path, name: String): String = folder.keys.getOrPut(name) {
    val spelled = spelled(name)
    val listed = folder.listed
    if (listed != null && spelled in listed) return@getOrPut "=$spelled"
    val file = fileKey(at.resolve(name)) ?: return@getOrPut "~" + if (folds) folded(name) else spelled
    // It is there, and the folder does not list it under this name: it is one of the listed entries.
    val alike = (folder.byText ?: listed.orEmpty().groupBy { folded(it) }.also { folder.byText = it })[folded(name)].orEmpty()
    // The disk may fold a letter that this text does not: then the listed entries are asked, once for the folder.
    val entry = alike.filter { fileKey(at.resolve(it)) == file }.singleOrNull()
                ?: (folder.byFile ?: listed.orEmpty().mapNotNull { other -> fileKey(at.resolve(other))?.let { it to other } }.groupBy({ it.first }, { it.second }).also { folder.byFile = it })[file]?.minOrNull()
    // Not told which entry: the names that lead to this file count as one.
    if (entry == null) "#$file" else "=$entry"
  }

  /** The names the folder [at] lists; null when it cannot be listed. */
  private fun names(at: Path): Set<String>? = try {
    Files.newDirectoryStream(at).use { all -> all.mapTo(HashSet()) { spelled(it.fileName.toString()) } }
  }
  catch (_: IOException) {
    null
  }
  catch (_: java.nio.file.DirectoryIteratorException) {
    null
  }

  private fun spelled(name: String): String = if (ONE_SPELLING || folds) Normalizer.normalize(name, Normalizer.Form.NFC) else name

  /** [name] without the case of its letters and in one normal form. */
  private fun folded(name: String): String = Normalizer.normalize(Normalizer.normalize(name, Normalizer.Form.NFC).uppercase(Locale.ROOT).lowercase(Locale.ROOT), Normalizer.Form.NFC)
}
