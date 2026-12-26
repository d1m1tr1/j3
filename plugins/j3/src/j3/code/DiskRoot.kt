package j3.code

import j3.repos.skippedByName
import java.io.IOException
import java.net.URI
import java.nio.channels.Channels
import java.nio.file.DirectoryStream
import java.nio.file.FileSystem
import java.nio.file.FileSystems
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.BasicFileAttributes

/**
 * One root's index together with what a refresh needs to remember beside it: when each file last parsed clean
 * ([seenClean], for ruling 9), what the last listing left out and why ([skipped]), and how many files the last
 * refresh [parsed].
 */
class IndexState(val index: RepoIndex, val seenClean: Map<String, Long>, val skipped: Map<String, Skip>, val parsed: Int)

/** What a walk found: [files] in the order of their paths, and whether that is all there is ([complete]) or the walk stopped at its limit. */
class DiskListing(val files: List<Listed>, val complete: Boolean)

/**
 * The files of [root] by a walk of the folder: no link is followed (a link is listed as one and its target is never
 * looked at; a root that is itself a link is not entered), and no folder of dependencies or build output is entered,
 * nor a folder below the root that has a `.git` in it.
 * The walk stops after [limit] files or [limit] folders and then says it is not complete. A listing through git
 * (tracked and untracked files with their blob ids) gives the same shape with more in it.
 */
fun listDisk(given: Path, limit: Int = 200_000): DiskListing {
  // A link spelled `link/.` is the link all the same.
  val root = ownPath(given)
  val out = ArrayList<Listed>()
  if (j3.disk.isLink(root) || !j3.disk.isRealFolder(root)) return DiskListing(out, true)
  var complete = true
  var folders = 0
  try {
    Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
      override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
        if (dir != root && skippedByName(dir.fileName.toString())) return FileVisitResult.SKIP_SUBTREE
        // A junction of Windows leads elsewhere, as a link does; the JDK calls it a folder that is something else too, as it does a folder of a cloud disk.
        if (dir != root && attrs.isOther && j3.disk.isLink(dir)) return FileVisitResult.SKIP_SUBTREE
        // A folder with a `.git` of its own is another repository (a submodule, a nested one): it is listed when it is a root itself.
        if (dir != root && Files.exists(dir.resolve(".git"), LinkOption.NOFOLLOW_LINKS)) return FileVisitResult.SKIP_SUBTREE
        if (++folders > limit) {
          complete = false
          return FileVisitResult.TERMINATE
        }
        return FileVisitResult.CONTINUE
      }

      override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
        if (!attrs.isSymbolicLink && !attrs.isRegularFile) return FileVisitResult.CONTINUE
        if (out.size >= limit) {
          complete = false
          return FileVisitResult.TERMINATE
        }
        out += Listed(relativeOf(root, file), attrs.size(), attrs.lastModifiedTime().toMillis(), attrs.isSymbolicLink, null)
        return FileVisitResult.CONTINUE
      }

      // What could not be looked at may still be there: the listing is then not the whole truth.
      override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
        complete = false
        return FileVisitResult.CONTINUE
      }
    })
  }
  catch (_: IOException) {
    complete = false
  }
  out.sortBy { it.relative }
  return DiskListing(out, complete)
}

private fun isOwn(system: FileSystem): Boolean = system.provider().javaClass.name.startsWith("sun.nio.fs.")

private const val WRAPPERS_MAX = 8

/** The file system [system] stands around, as the platform's wrappers say it: the one [path] is sent to (`getDelegate(String)`) where it says that, else the one for all (`getDelegate()`). */
private fun delegateOf(system: FileSystem, path: String?): FileSystem? = try {
  val type = system.javaClass
  val sent = if (path == null) null else try {
    type.getMethod("getDelegate", String::class.java)
  }
  catch (_: NoSuchMethodException) {
    null
  }
  (if (sent != null) sent.invoke(system, path) else type.getMethod("getDelegate").invoke(system)) as? FileSystem
}
catch (_: ReflectiveOperationException) {
  null
}
catch (_: RuntimeException) {
  null
}

/**
 * The JDK's own file system behind [given], or [given] itself when it is that one; null when none is found. An
 * app may install a file system of its own as the default, put around the JDK's: the folders that one opens are
 * plain streams, which cannot open their children step by step, and its paths are not taken by a stream of the
 * JDK's. Such a file system is asked for the one it stands around, one after the other, and with a [path] for the
 * one that path is sent to: a path sent to another file system altogether has none of the JDK's behind it. Only
 * the default file system, when it does not say, is taken to stand around the JDK's own; an archive or a file
 * system in memory never is.
 */
internal fun ownFileSystem(given: FileSystem = FileSystems.getDefault(), path: String? = null): FileSystem? {
  var system = given
  for (step in 0..WRAPPERS_MAX) {
    if (isOwn(system)) return system
    system = delegateOf(system, path) ?: break
  }
  if (given !== FileSystems.getDefault() || delegateOf(given, path) != null) return null
  return try {
    val provider = Class.forName("sun.nio.fs.DefaultFileSystemProvider").getMethod("instance").invoke(null) as? java.nio.file.spi.FileSystemProvider
    provider?.getFileSystem(URI.create("file:///"))?.takeIf { isOwn(it) }
  }
  catch (_: ReflectiveOperationException) {
    null
  }
  catch (_: RuntimeException) {
    null
  }
}

/** What the system knows the folder at [path] by, read without following a link; null where it gives no key or the folder cannot be looked at. */
private fun keyOf(path: Path): Any? = try {
  j3.disk.attributesOf(path, LinkOption.NOFOLLOW_LINKS).fileKey()
}
catch (_: IOException) {
  null
}
catch (_: RuntimeException) {
  null
}

/**
 * [given], whole and without `.` and `..`, as a path of the JDK's own file system when [given] is of that one or of
 * one put around it; as it is for any other file system (an archive, one in memory) and for a path that is sent to
 * another one. The path is made from its text, and a text can name another folder than the path did (a name the
 * text cannot say): it is taken only when the system knows both by the same key. A folder that cannot be looked
 * at is left as it was given, and then nothing of it is read.
 */
internal fun ownPath(given: Path): Path {
  val whole = given.toAbsolutePath().normalize()
  val system = whole.fileSystem
  if (isOwn(system)) return whole
  val text = whole.toString()
  val own = ownFileSystem(system, text) ?: return whole
  val made = try {
    own.getPath(text)
  }
  catch (_: java.nio.file.InvalidPathException) {
    return whole
  }
  // The JDK has no key on Windows, and j3's own is asked by the text, which is what is in doubt here.
  if (j3.agents.ON_WINDOWS) return if (runCatching { whole.toRealPath().toString() == made.toRealPath().toString() }.getOrDefault(false)) made else whole
  val key = keyOf(whole)
  return if (key != null && key == keyOf(made)) made else whole
}

private fun relativeOf(root: Path, file: Path): String = root.relativize(file).joinToString("/") { it.toString() }

/**
 * The path of [relative] under [root] when nothing on the way is a link and it is a regular file ([file]) or a
 * folder; else null. Every step is checked, the root itself too, so a linked folder is not walked through either.
 */
private fun inside(root: Path, relative: String, file: Boolean): Path? {
  if (!safeRelative(relative) || j3.disk.isLink(root)) return null
  var at = root
  if (relative.isNotEmpty()) {
    for (part in relative.split('/')) {
      at = at.resolve(part)
      if (j3.disk.isLink(at)) return null
    }
  }
  val ok = if (file) Files.isRegularFile(at, LinkOption.NOFOLLOW_LINKS) else j3.disk.isRealFolder(at)
  return if (ok) at else null
}

/**
 * Reads inside [root] only: never a link, never through a linked folder, never a path that steps out, nothing over
 * the size cap. [listed] are the root's files as its listing gave them; [find] answers from them without a walk.
 * [stepwise] false makes it behave as on a system that cannot open folders step by step: it reads nothing.
 */
class DiskReader(
  given: Path, private val listed: List<String>, private val limits: IndexLimits = IndexLimits(), private val stepwise: Boolean = true,
  /** What the root was when it was attached; null for the root as it is when this reader is made. Another folder at its path is then not read, nor the same one reached through a link put above it. */
  private val expected: RootIdentity? = null,
  /** For a test: runs when the root was opened, before anything of it is read. */
  private val afterOpen: (() -> Unit)? = null,
) : RootReader {
  /**
   * However it was spelled (`link/.` is the link all the same), and of the JDK's own file system ([ownPath]): only
   * its folders open their children step by step, and every name handed to one is made by that same file system.
   */
  private val root: Path = ownPath(given)

  private fun name(part: String): Path = root.fileSystem.getPath(part)

  /** The root's real path as it was when this reader was made; null when the root is a link or is not there. */
  private val realRoot: Path? = try {
    if (expected != null) root.fileSystem.getPath(expected.real) else if (j3.disk.isLink(root)) null else root.toRealPath()
  }
  catch (_: java.nio.file.InvalidPathException) {
    null
  }
  catch (_: IOException) {
    null
  }

  /** What the system knows the root folder by, read without following a link; null where it gives no such key. */
  private val rootKey: Any? = try {
    if (expected != null) expected.key else if (realRoot == null) null else j3.disk.attributesOf(root, LinkOption.NOFOLLOW_LINKS).fileKey()
  }
  catch (_: IOException) {
    null
  }

  /** [read], in steps of 64 KiB: [goOn] is asked before each, and false gives the read up with null. */
  fun read(relative: String, goOn: () -> Boolean): String? = readSteps(relative, goOn)

  override fun read(relative: String): String? = readSteps(relative, null)

  private fun readSteps(relative: String, goOn: (() -> Boolean)?): String? {
    if (relative.isEmpty()) return null
    val file = inside(root, relative, file = true) ?: return null
    return try {
      val cap = minOf(limits.maxFileBytes + 1, Int.MAX_VALUE - 16L).toInt()
      // Never more than the cap, however the file grows meanwhile; the last step is opened as itself, not as a link.
      val bytes = stepped(relative.substringBeforeLast('/', "")) { folder ->
        val name = name(relative.substringAfterLast('/'))
        // Without folders opened step by step a folder on the way could be swapped for a link between the check and the read: nothing is read then.
        if (folder == null) null
        else if (!folder.getFileAttributeView(name, BasicFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS).readAttributes().isRegularFile) null
        else Channels.newInputStream(folder.newByteChannel(name, setOf(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS))).use { stream ->
          if (goOn == null) stream.readNBytes(cap)
          else {
            val out = java.io.ByteArrayOutputStream(minOf(cap, READ_STEP))
            var given = false
            while (out.size() < cap) {
              if (!goOn()) {
                given = true
                break
              }
              val piece = stream.readNBytes(minOf(READ_STEP, cap - out.size()))
              if (piece.isEmpty()) break
              out.write(piece)
            }
            if (given) null else out.toByteArray()
          }
        }
      } ?: return null
      if (bytes.size > limits.maxFileBytes || !stillInside(file, relative)) null else String(bytes, Charsets.UTF_8)
    }
    catch (_: IOException) {
      null
    }
    catch (_: UnsupportedOperationException) {
      null
    }
  }

  /**
   * Runs [use] on [folder] opened step by step from the root, no step through a link: each folder is opened relative
   * to the one before it, so a folder swapped for a link between a check and the read is not walked through. Where
   * the system cannot open folders this way, [use] gets null and nothing is read or listed: a check before and one
   * after cannot hold a folder that is swapped in between, so such a system has no index.
   */
  private fun <T> stepped(folder: String, use: (SecureDirectoryStream<Path>?) -> T): T {
    var opened: DirectoryStream<Path> = j3.disk.openFolder(root)
    try {
      var at = if (stepwise) opened as? SecureDirectoryStream<Path> else null
      // The folder that was opened must be the root as it was first seen: a root swapped for a link meanwhile is another folder, and nothing of it is read.
      if (at != null && rootKey != null && at.getFileAttributeView(BasicFileAttributeView::class.java).readAttributes().fileKey() != rootKey) throw IOException("the root is no longer the folder it was")
      afterOpen?.invoke()
      if (at != null && folder.isNotEmpty()) {
        for (part in folder.split('/')) {
          val next = at!!.newDirectoryStream(name(part), LinkOption.NOFOLLOW_LINKS)
          val before = opened
          opened = next
          at = next
          before.close()
        }
      }
      return use(at)
    }
    finally {
      opened.close()
    }
  }

  /**
   * Whether [file] is still the plain path it was checked to be: a folder on the way that was swapped for a link
   * between the check and the read shows as another real path, and what was read is thrown away. The root is held
   * to the real path it had at the start, so a root swapped for a link is seen too.
   */
  private fun stillInside(file: Path, relative: String): Boolean = try {
    val real = realRoot
    // The folder at the root's path is still the folder that was opened: another one put there meanwhile, of the same shape, is not what was read.
    real != null && !j3.disk.isLink(root) && (rootKey == null || keyOf(root) == rootKey) && file.toRealPath() == (if (relative.isEmpty()) real else real.resolve(relative))
  }
  catch (_: IOException) {
    false
  }

  override fun list(folder: String): List<String> {
    val dir = inside(root, folder, file = false) ?: return emptyList()
    return try {
      val names = stepped(folder) { opened ->
        val found = ArrayList<String>()
        if (opened != null) {
          for (entry in opened) {
            if (found.size >= LIST_MAX) break
            found += entry.fileName.toString()
          }
        }
        found
      }
      if (stillInside(dir, folder)) names.sorted() else emptyList()
    }
    catch (_: IOException) {
      emptyList()
    }
    catch (_: UnsupportedOperationException) {
      emptyList()
    }
  }

  override fun find(fileName: String): List<String> = listed.filter { it.substringAfterLast('/') == fileName }

  private companion object {
    const val LIST_MAX = 5_000
    const val READ_STEP = 65_536
  }
}

/**
 * The index of [root] brought up to date from the disk: only files that are new or changed since [previous] are read
 * and parsed, one at a time, so no more than one file's text is held; none is read past the caps. A file that parses
 * broken keeps the names of its last clean parse for a while (ruling 9). Runs on the calling thread, which must not be the UI's.
 */
fun refreshDisk(root: Path, previous: IndexState?, parserOf: (String) -> LanguageParser?, limits: IndexLimits, now: Long): IndexState {
  val listing = listDisk(root)
  return refreshListed(root, listing.files, previous, parserOf, limits, now, listing.complete)
}

private val RUN_OUT = FileStamp(-1, -1, null)

/**
 * As [refreshDisk], from a listing the caller already has (git's, with blob ids). When the listing is not [complete]
 * a file it lacks is not taken for deleted, and the index says it is capped. A file that cannot be read keeps what
 * was known of it and is tried again at the next refresh. Files of a language [parserOf] has no parser for do not count.
 */
fun refreshListed(
  root: Path,
  listed: List<Listed>,
  previous: IndexState?,
  parserOf: (String) -> LanguageParser?,
  limits: IndexLimits,
  now: Long,
  complete: Boolean = true,
): IndexState = refreshWith(root.toString(), DiskReader(root, listed.map { it.relative }, limits), listed, previous, parserOf, limits, now, complete)

/**
 * As [refreshListed], reading through [reader], which answers for the root called [rootName] and reads nothing
 * outside it. [step] is called before each file that is read: it may count them, and may throw to end the refresh
 * (the index is then left as it was).
 */
fun refreshWith(
  rootName: String,
  reader: RootReader,
  listed: List<Listed>,
  previous: IndexState?,
  parserOf: (String) -> LanguageParser?,
  limits: IndexLimits,
  now: Long,
  complete: Boolean = true,
  step: (() -> Unit)? = null,
): IndexState {
  val old = previous?.index
  val seen = HashMap(previous?.seenClean ?: emptyMap())
  // A file whose kept names have run out is looked at again although it did not change.
  val known = (old?.stamps() ?: emptyMap()).mapValues { (path, stamp) ->
    if (old?.entry(path)?.stale == true && now - (seen[path] ?: 0L) > STALE_MILLIS) RUN_OUT else stamp
  }
  val parsable = listed.filter { it.link || langOf(it.relative) == null || parserOf(it.relative) != null }
  val stamps = parsable.associateBy({ it.relative }, { FileStamp(it.size, it.modified, it.blob) })
  val parsed = ArrayList<FileEntry>()
  val listedPaths = if (complete) null else listed.mapTo(HashSet()) { it.relative }
  // In a cut listing the files it lacks stay in the index, and their places are not given away.
  val reserved = if (listedPaths == null) 0 else known.keys.count { it !in listedPaths }
  val plan = indexPlanReading(parsable, known, { path ->
    step?.invoke()
    val text = reader.read(path)
    val parser = parserOf(path)
    val stamp = stamps[path]
    if (text != null && parser != null && stamp != null && !longLine(text, limits.maxLine) && !generatedByHead(text)) {
      // A file that reads empty is taken as half-written (an agent truncates before it writes): its names stay a while (ruling 9).
      val fresh = FileEntry(path, stamp, parser.parse(text, path).let { if (text.isBlank()) it.copy(broken = true) else it })
      if (!fresh.symbols.broken) seen[path] = now
      parsed += mergeBroken(old?.entry(path), fresh, now, seen[path])
    }
    text
  }, limits, reserved)
  // What the plan wanted parsed but could not be read stays as it was; what a cut listing lacks is not dropped.
  val dropped = plan.drop.filter { listedPaths == null || it in listedPaths }
  for (path in dropped) seen.remove(path)
  val capped = plan.capped || !complete
  val base = old ?: RepoIndex(rootName, emptyMap(), capped, reader, limits, parserOf)
  return IndexState(applyParsed(base, parsed, dropped, capped).withReader(reader), seen, plan.skipped, parsed.size)
}
