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
  fun asked(name: String): Boolean? {
    val other = otherCase(name) ?: return null
    val key = fileKey(folder.resolve(name)) ?: return null
    return fileKey(folder.resolve(other)) == key
  }
  asked(".git")?.let { return it }
  val names = try {
    Files.newDirectoryStream(folder).use { all -> all.asSequence().take(PROBE_ENTRIES).map { it.fileName.toString() }.toList() }
  }
  catch (_: IOException) {
    return false
  }
  return names.firstNotNullOfOrNull { asked(it) } ?: false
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
 */
internal class SameEntries(private val root: Path, private val folds: Boolean = foldsCase(root)) {
  /** A folder: the names it [listed] when it was first asked about, and the key of each name asked for. */
  private class Folder(val listed: Set<String>?) {
    val keys = HashMap<String, String>()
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

  /** The paths among [paths] that are one entry with another of them, each such entry's paths together. */
  fun groups(paths: Collection<String>): List<List<String>> = paths.distinct().groupBy { key(it) }.values.filter { it.size > 1 }

  private fun nameKey(folder: Folder, at: Path, name: String): String = folder.keys.getOrPut(name) {
    val spelled = spelled(name)
    val listed = folder.listed
    if (listed != null && spelled in listed) return@getOrPut "=$spelled"
    val file = fileKey(at.resolve(name)) ?: return@getOrPut "~" + if (folds) folded(name) else spelled
    // It is there, and the folder does not list it under this name: it is one of the listed entries.
    val text = folded(name)
    val entry = listed?.filter { folded(it) == text && fileKey(at.resolve(it)) == file }?.singleOrNull() ?: listed?.filter { fileKey(at.resolve(it)) == file }?.minOrNull()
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
