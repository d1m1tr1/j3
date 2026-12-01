package j3.code

import java.util.concurrent.ConcurrentHashMap

/** One indexed file. [stale] says some of its declarations are kept from an earlier, clean parse (ruling 9). */
data class FileEntry(val relative: String, val stamp: FileStamp, val symbols: FileSymbols, val stale: Boolean = false)

/**
 * What can still be read of a root beyond its indexed files: configuration files (`go.mod`, `composer.json`,
 * `tsconfig.json`) and the files of a vendored package (ruling 6). An implementation reads only inside its root,
 * never through a link, and nothing over the size cap; paths are relative to the root.
 */
interface RootReader {
  /** The text of the file, or null when there is none to read. */
  fun read(relative: String): String?

  /** The names of what lies directly in [folder] ("" is the root itself). */
  fun list(folder: String): List<String>

  /** The paths of the root's files of this name outside vendored folders, in the order of their paths. */
  fun find(fileName: String): List<String>
}

internal object NoReader : RootReader {
  override fun read(relative: String): String? = null
  override fun list(folder: String): List<String> = emptyList()
  override fun find(fileName: String): List<String> = emptyList()
}

/**
 * One root as a click sees it. Every path is relative to [root], and every [Target] it gives carries [root].
 * [named] gives the names of the file level only (no parameter, local or import), never one of a vendored folder.
 */
interface IndexView {
  val root: String

  fun file(relative: String): FileSymbols?

  fun named(name: String): List<Target>

  /**
   * As [named], whatever the case of the ASCII letters of [name] and of the declared names: for a language that
   * takes no note of it (PHP's classes, functions and methods). A view that cannot tell gives the names as written.
   */
  fun namedAnyCase(name: String): List<Target> = named(name)

  /** Every name [named] answers to, each once: what a search by a part of a name goes through. */
  fun names(): Collection<String> {
    val out = HashSet<String>()
    for (path in paths()) file(path)?.decls?.forEach { if (it.scope == null && it.kind != SymbolKind.IMPORT && it.kind != SymbolKind.PARAMETER) out += it.name }
    return out
  }

  fun paths(): Collection<String>

  /** The indexed files that lie directly in [folder] ("" is the root). */
  fun inFolder(folder: String): Collection<String> {
    val prefix = if (folder.isEmpty()) "" else "$folder/"
    return paths().filter { it.startsWith(prefix) && it.indexOf('/', prefix.length) < 0 }
  }

  /** As [RootReader.read]. */
  fun read(relative: String): String? = null

  /** As [RootReader.list]. */
  fun list(folder: String): List<String> = emptyList()

  /** As [RootReader.find]. */
  fun find(fileName: String): List<String> = emptyList()

  /** The symbols of a file in a vendored folder, parsed when first asked for (ruling 6); null for any other path. */
  fun vendored(relative: String): FileSymbols? = null

  /** For a worktree's view: the root of its main checkout, which its own relative paths in configuration files were written from; else null. */
  val mainCheckout: String? get() = null
}

/** Whether a declaration is a name of the file level that other files can mean. */
private fun visible(decl: Decl): Boolean = decl.scope == null && decl.kind != SymbolKind.IMPORT && decl.kind != SymbolKind.PARAMETER

private val TARGET_ORDER = compareBy<Target>({ it.relative }, { it.decl.start })

private fun folderOf(relative: String): String = relative.substringBeforeLast('/', "")

/** A path a reader may be asked for: relative, with no step upwards. "" is the root itself. */
internal fun safeRelative(path: String): Boolean {
  if (path.startsWith("/") || path.indexOf('\u0000') >= 0 || path.indexOf('\\') >= 0) return false
  if (path.isEmpty()) return true
  return path.split('/').none { it == ".." || it == "." || it.isEmpty() }
}

/**
 * The index of one repository root: an immutable value, so a click reads one consistent state while a refresh builds
 * the next with [applyParsed]. It lives in memory only (ruling 4) and holds names, offsets and declaring lines, never a file's text.
 */
class RepoIndex private constructor(
  override val root: String,
  private val entries: Map<String, FileEntry>,
  val capped: Boolean,
  private val reader: RootReader,
  private val limits: IndexLimits,
  private val parserOf: (String) -> LanguageParser?,
  private val byName: Map<String, List<Target>>,
  private val byFolder: Map<String, List<String>>,
) : IndexView {
  /**
   * [reader] and [parserOf] serve configuration files and vendored packages; without them the index answers from
   * its [entries] alone.
   */
  constructor(
    root: String,
    entries: Map<String, FileEntry>,
    capped: Boolean,
    reader: RootReader = NoReader,
    limits: IndexLimits = IndexLimits(),
    parserOf: (String) -> LanguageParser? = { null },
  ) : this(root, HashMap(entries), capped, reader, limits, parserOf, namesOf(root, entries.values), foldersOf(entries.keys))

  private val vendoredFiles = ConcurrentHashMap<String, Any>()

  override fun file(relative: String): FileSymbols? = entries[relative]?.symbols

  fun entry(relative: String): FileEntry? = entries[relative]

  override fun named(name: String): List<Target> = byName[name] ?: emptyList()

  /** The names by their small letters, made when first asked for: only a language that ignores case asks. */
  private val byLower: Map<String, List<Target>> by lazy {
    val folded = HashMap<String, ArrayList<Target>>()
    for ((name, targets) in byName) folded.getOrPut(asciiLower(name)) { ArrayList() } += targets
    for (targets in folded.values) targets.sortWith(TARGET_ORDER)
    folded
  }

  override fun namedAnyCase(name: String): List<Target> = byLower[asciiLower(name)] ?: emptyList()

  override fun names(): Collection<String> = byName.keys

  override fun paths(): Collection<String> = entries.keys

  override fun inFolder(folder: String): Collection<String> = byFolder[folder] ?: emptyList()

  /** The stamp of every indexed file: what the next [indexPlan] compares the listing with. */
  fun stamps(): Map<String, FileStamp> = entries.mapValues { it.value.stamp }

  /** Read anew each time: the index keeps no text of any file. */
  override fun read(relative: String): String? {
    if (relative.isEmpty() || !safeRelative(relative)) return null
    return reader.read(relative)?.takeIf { it.length <= limits.maxFileBytes }
  }

  override fun list(folder: String): List<String> = if (safeRelative(folder)) reader.list(folder) else emptyList()

  override fun find(fileName: String): List<String> =
    if (fileName.isEmpty() || fileName.indexOf('/') >= 0) emptyList() else reader.find(fileName).filter { safeRelative(it) && !vendoredPath(it) }

  override fun vendored(relative: String): FileSymbols? {
    if (!safeRelative(relative) || !vendoredPath(relative)) return null
    val known = vendoredFiles[relative]
    if (known != null) return known as? FileSymbols
    val parser = parserOf(relative) ?: return null
    val text = reader.read(relative)
    val symbols = if (text == null || text.length > limits.maxFileBytes || longLine(text, limits.maxLine)) null else parser.parse(text, relative)
    if (vendoredFiles.size < VENDORED_MAX) vendoredFiles[relative] = symbols ?: NONE
    return symbols
  }

  internal fun next(parsed: List<FileEntry>, dropped: Collection<String>): RepoIndex {
    val touched = HashSet<String>(dropped)
    for (entry in parsed) touched += entry.relative
    val nextEntries = HashMap(entries)
    val names = HashMap(byName)
    val folders = HashMap(byFolder)

    val affected = HashSet<String>()
    for (path in touched) entries[path]?.symbols?.decls?.forEach { if (visible(it)) affected += it.name }
    for (name in affected) {
      val left = names[name]?.filter { it.relative !in touched }
      if (left.isNullOrEmpty()) names.remove(name) else names[name] = left
    }
    for (path in dropped) nextEntries.remove(path)
    val added = HashMap<String, ArrayList<Target>>()
    for (entry in parsed) {
      nextEntries[entry.relative] = entry
      for (decl in entry.symbols.decls) if (visible(decl)) added.getOrPut(decl.name) { ArrayList() } += Target(root, entry.relative, decl)
    }
    for ((name, targets) in added) names[name] = ((names[name] ?: emptyList()) + targets).sortedWith(TARGET_ORDER)

    val gained = HashMap<String, ArrayList<String>>()
    val changedFolders = HashSet<String>()
    for (path in touched) {
      val was = path in entries
      val isNow = path in nextEntries
      if (was == isNow) continue
      val folder = folderOf(path)
      changedFolders += folder
      if (isNow) gained.getOrPut(folder) { ArrayList() } += path
    }
    for (folder in changedFolders) {
      val here = (folders[folder] ?: emptyList()).filterTo(ArrayList()) { it in nextEntries }
      gained[folder]?.let { here += it }
      here.sort()
      if (here.isEmpty()) folders.remove(folder) else folders[folder] = here
    }
    return RepoIndex(root, nextEntries, capped, reader, limits, parserOf, names, folders)
  }

  internal fun withCapped(value: Boolean): RepoIndex = RepoIndex(root, entries, value, reader, limits, parserOf, byName, byFolder)

  /** The same index reading its root through [next]: a new listing knows other configuration files. */
  internal fun withReader(next: RootReader): RepoIndex = RepoIndex(root, entries, capped, next, limits, parserOf, byName, byFolder)

  private companion object {
    val NONE = Any()
    const val VENDORED_MAX = 2_000

    fun namesOf(root: String, entries: Collection<FileEntry>): Map<String, List<Target>> {
      val names = HashMap<String, ArrayList<Target>>()
      for (entry in entries.sortedBy { it.relative }) {
        for (decl in entry.symbols.decls) if (visible(decl)) names.getOrPut(decl.name) { ArrayList() } += Target(root, entry.relative, decl)
      }
      for (targets in names.values) targets.sortWith(TARGET_ORDER)
      return names
    }

    fun foldersOf(paths: Collection<String>): Map<String, List<String>> {
      val folders = HashMap<String, ArrayList<String>>()
      for (path in paths.sorted()) folders.getOrPut(folderOf(path)) { ArrayList() } += path
      return folders
    }
  }
}

/**
 * The index after a refresh: [parsed] files replace or join, [dropped] ones leave. The given [index] is not changed.
 * The vendored packages it had parsed are not carried over, so those are read anew.
 */
fun applyParsed(index: RepoIndex, parsed: List<FileEntry>, dropped: Collection<String>, capped: Boolean = index.capped): RepoIndex {
  val next = index.next(parsed, dropped)
  return if (capped == next.capped) next else next.withCapped(capped)
}

/** How long a file that parses broken keeps the names of its last clean parse (ruling 9). */
const val STALE_MILLIS: Long = 60_000

/**
 * What to keep of a file whose [fresh] parse is broken: its own names, and those of the [previous] entry that the
 * fresh parse lost, for [STALE_MILLIS] after the file was last [seenClean]. The kept names carry their old offsets;
 * [relocate] finds them again, or says they are gone, before anything is opened. A clean parse is taken as it is.
 */
fun mergeBroken(previous: FileEntry?, fresh: FileEntry, now: Long, seenClean: Long?): FileEntry {
  if (!fresh.symbols.broken) return fresh.copy(stale = false)
  if (previous == null || seenClean == null || now - seenClean > STALE_MILLIS || now < seenClean) return fresh.copy(stale = false)
  val have = fresh.symbols.decls.mapTo(HashSet()) { Triple(it.name, it.kind, it.owner) }
  val kept = previous.symbols.decls.filter { it.scope == null && Triple(it.name, it.kind, it.owner) !in have }
  if (kept.isEmpty()) return fresh.copy(stale = false)
  return fresh.copy(symbols = fresh.symbols.copy(decls = fresh.symbols.decls + kept), stale = true)
}
