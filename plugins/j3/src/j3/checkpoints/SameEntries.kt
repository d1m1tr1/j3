package j3.checkpoints

import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.text.Normalizer
import java.util.Locale

/** Whether no entry can have [name] here. On Windows `a:b` is a place on another disk, and not a name of the folder. */
private fun unheld(name: String): Boolean = j3.agents.ON_WINDOWS && j3.disk.windowsNameProblem(name) != null

/** What the file system says the entry [name] of [folder] is, a link not followed; null when nothing is there or the system cannot tell. */
private fun fileKey(folder: Path, name: String): Any? = try {
  if (unheld(name)) null else j3.disk.attributesOf(folder.resolve(name), LinkOption.NOFOLLOW_LINKS).fileKey()
}
catch (_: IOException) {
  null
}
catch (_: java.nio.file.InvalidPathException) {
  null
}

/** [name] with the case of its letters turned round; null when it has no letter with a case. */
private fun otherCase(name: String): String? = sequenceOf(name.uppercase(Locale.ROOT), name.lowercase(Locale.ROOT)).firstOrNull { it != name && it.length == name.length }

/** The names [folder] lists, as the disk hands them over; null when it cannot be listed. */
private fun listedIn(folder: Path): Set<String>? = try {
  Files.newDirectoryStream(folder).use { all -> all.mapTo(LinkedHashSet()) { it.fileName.toString() } }
}
catch (_: IOException) {
  null
}
catch (_: java.nio.file.DirectoryIteratorException) {
  null
}

/**
 * Whether [folder] takes `A` and `a` for one name. Nothing is made: an entry that is there is asked for in other
 * letters, and the disk says whether that is the same entry. The entry is `.git` when the folder has one, else one
 * of the first entries with a letter. Null when the folder cannot say: it has no such entry, cannot be listed, or
 * the look fails. [keyAt] is a seam for tests: the file key at a path, null when nothing is there.
 */
internal fun foldsCase(folder: Path, keyAt: (Path) -> Any? = ::keyAt): Boolean? = foldsCase(folder, listedIn(folder) ?: return null, keyAt)

/** The file key of the entry at [path], a link not followed; null when nothing is there. Fails when the system cannot tell. */
private fun keyAt(path: Path): Any? = try {
  j3.disk.attributesOf(path, LinkOption.NOFOLLOW_LINKS).fileKey() ?: throw IOException("the system gives no key for $path")
}
catch (_: java.nio.file.NoSuchFileException) {
  null
}

/** [foldsCase] for a folder that lists [names]. */
private fun foldsCase(folder: Path, names: Set<String>, keyAt: (Path) -> Any? = ::keyAt): Boolean? {
  fun asked(name: String): Boolean? {
    val other = otherCase(name) ?: return null
    // Listed under both: two entries, also when they are two names for the same bytes.
    if (other in names) return false
    val key = try { keyAt(folder.resolve(name)) } catch (_: IOException) { null } ?: return null
    // A look that fails says nothing about the disk.
    val there = try { keyAt(folder.resolve(other)) } catch (_: IOException) { return null }
    return there == key
  }
  return (sequenceOf(".git").filter { it in names } + names.asSequence().take(PROBE_ENTRIES)).firstNotNullOfOrNull { asked(it) }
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
 * that is not there is compared as text: in one normal form, and without the case of its letters when its folder
 * folds case.
 *
 * Each folder is asked for itself whether it folds case ([foldsCase]): a folder can lie on another disk than the
 * folder above it. A folder that is not there yet is made in the folder above it and folds case as that one does.
 * So does a link or a file at the path of a folder: it is not the folder that a restore makes there. No link is
 * followed, and no name in such a folder is looked up on the disk.
 * A folder that cannot say counts as one that folds case: two names that may be one entry are then both left.
 * [folds] is a seam for tests: the answer of each folder.
 *
 * A path is compared step by step, so `Dir/x` and `dir/x` are one entry where `Dir` and `dir` are.
 *
 * Two paths of one snapshot that are one entry cannot both be put back. A path of one snapshot and a path of
 * another that are one entry can: the file was given the other name, and a restore removes the one and writes the other.
 */
internal class SameEntries(private val root: Path, private val folds: (Path) -> Boolean? = { null }) {
  /**
   * A folder: the names it [listed] when it was first asked about, whether it [folds] case, and the key of each name
   * asked for. [real]: every step of its path is a folder, not a link and not a file.
   */
  private class Folder(val listed: Set<String>?, val folds: Boolean, val real: Boolean) {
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
    val above = if (cut < 0) "" else path.substring(0, cut)
    val key = (if (cut < 0) "" else "${key(above)}/") + nameKey(folder(above), at(above), path.substring(cut + 1))
    known[path] = key
    return key
  }

  /** Where [folder] is; null when this system has no such path: then nothing is there. */
  private fun at(folder: String): Path? = if (folder.isEmpty()) root else if (folder.split('/').any(::unheld)) null else try { root.resolve(folder) } catch (_: java.nio.file.InvalidPathException) { null }

  /** The folder at the path [folder], the root for the empty path. Two paths that are one entry are one folder. */
  private fun folder(folder: String): Folder = folders.getOrPut(if (folder.isEmpty()) "" else key(folder)) {
    val at = at(folder)
    val above = if (folder.isEmpty()) null else folder(folder.substringBeforeLast('/', ""))
    val real = above == null || at != null && above.real && j3.disk.isRealFolder(at)
    val listed = if (at != null && real) listedIn(at) else null
    val folds = when {
      at != null && listed != null -> folds(at) ?: foldsCase(at, listed) ?: true
      // No folder is there: when one is made, it is made in the folder above.
      above != null && !real -> above.folds
      else -> at?.let(folds) ?: true
    }
    Folder(listed?.mapTo(HashSet()) { spelled(it, folds) }, folds, real)
  }

  /** The keys of the entries that [path] lies in, the outermost first. */
  fun keysAbove(path: String): Sequence<String> = above(key(path))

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

  private fun nameKey(folder: Folder, at: Path?, name: String): String = folder.keys.getOrPut(name) {
    val spelled = spelled(name, folder.folds)
    val listed = folder.listed
    if (listed != null && spelled in listed) return@getOrPut "=$spelled"
    val file = if (at != null && folder.real) fileKey(at, name) else null
    if (at == null || file == null) return@getOrPut "~" + if (folder.folds) folded(name) else spelled
    // It is there, and the folder does not list it under this name: it is one of the listed entries.
    val alike = (folder.byText ?: listed.orEmpty().groupBy { folded(it) }.also { folder.byText = it })[folded(name)].orEmpty()
    // The disk may fold a letter that this text does not: then the listed entries are asked, once for the folder.
    val entry = alike.filter { fileKey(at, it) == file }.singleOrNull()
                ?: (folder.byFile ?: listed.orEmpty().mapNotNull { other -> fileKey(at, other)?.let { it to other } }.groupBy({ it.first }, { it.second }).also { folder.byFile = it })[file]?.minOrNull()
    // Not told which entry: the names that lead to this file count as one.
    if (entry == null) "#$file" else "=$entry"
  }

  private fun spelled(name: String, folds: Boolean): String = if (ONE_SPELLING || folds) Normalizer.normalize(name, Normalizer.Form.NFC) else name

  /** [name] without the case of its letters and in one normal form. */
  private fun folded(name: String): String = Normalizer.normalize(Normalizer.normalize(name, Normalizer.Form.NFC).uppercase(Locale.ROOT).lowercase(Locale.ROOT), Normalizer.Form.NFC)
}
