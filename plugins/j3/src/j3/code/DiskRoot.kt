package j3.code

import j3.repos.skippedByName
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/**
 * One root's index together with what a refresh needs to remember beside it: when each file last parsed clean
 * ([seenClean], for ruling 9), what the last listing left out and why ([skipped]), and how many files the last
 * refresh [parsed].
 */
class IndexState(val index: RepoIndex, val seenClean: Map<String, Long>, val skipped: Map<String, Skip>, val parsed: Int)

/**
 * The files of [root] by a walk of the folder, in the order of their paths: no link is followed (a link is listed as
 * one and its target is never looked at), and no folder of dependencies or build output is entered. At most [limit]
 * entries. A listing through git (tracked and untracked files with their blob ids) gives the same shape with more in it.
 */
fun listDisk(root: Path, limit: Int = 200_000): List<Listed> {
  val out = ArrayList<Listed>()
  if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) return out
  try {
    Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
      override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult =
        if (dir != root && skippedByName(dir.fileName.toString())) FileVisitResult.SKIP_SUBTREE else FileVisitResult.CONTINUE

      override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
        if (out.size >= limit) return FileVisitResult.TERMINATE
        if (attrs.isSymbolicLink || attrs.isRegularFile) {
          out += Listed(relativeOf(root, file), attrs.size(), attrs.lastModifiedTime().toMillis(), attrs.isSymbolicLink, null)
        }
        return FileVisitResult.CONTINUE
      }

      override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult = FileVisitResult.CONTINUE
    })
  }
  catch (_: IOException) {
    // What was listed before the failure is what there is.
  }
  out.sortBy { it.relative }
  return out
}

private fun relativeOf(root: Path, file: Path): String = root.relativize(file).joinToString("/") { it.toString() }

/**
 * The path of [relative] under [root] when nothing on the way is a link and it is a regular file ([file]) or a
 * folder; else null. Every step is checked, so a linked folder is not walked through either.
 */
private fun inside(root: Path, relative: String, file: Boolean): Path? {
  if (!safeRelative(relative)) return null
  var at = root
  if (relative.isNotEmpty()) {
    for (part in relative.split('/')) {
      at = at.resolve(part)
      if (Files.isSymbolicLink(at)) return null
    }
  }
  val ok = if (file) Files.isRegularFile(at, LinkOption.NOFOLLOW_LINKS) else Files.isDirectory(at, LinkOption.NOFOLLOW_LINKS)
  return if (ok) at else null
}

/**
 * Reads inside [root] only: never a link, never through a linked folder, never a path that steps out, nothing over
 * the size cap. [listed] are the root's files as its listing gave them; [find] answers from them without a walk.
 */
class DiskReader(private val root: Path, private val listed: List<String>, private val limits: IndexLimits = IndexLimits()) : RootReader {
  override fun read(relative: String): String? {
    if (relative.isEmpty()) return null
    val file = inside(root, relative, file = true) ?: return null
    return try {
      if (Files.size(file) > limits.maxFileBytes) null else String(Files.readAllBytes(file), Charsets.UTF_8)
    }
    catch (_: IOException) {
      null
    }
  }

  override fun list(folder: String): List<String> {
    val dir = inside(root, folder, file = false) ?: return emptyList()
    return try {
      Files.newDirectoryStream(dir).use { stream ->
        val names = ArrayList<String>()
        for (entry in stream) {
          if (names.size >= LIST_MAX) break
          names += entry.fileName.toString()
        }
        names.sorted()
      }
    }
    catch (_: IOException) {
      emptyList()
    }
  }

  override fun find(fileName: String): List<String> = listed.filter { it.substringAfterLast('/') == fileName }

  private companion object {
    const val LIST_MAX = 5_000
  }
}

/**
 * The index of [root] brought up to date from the disk: only files that are new or changed since [previous] are read
 * and parsed, each read whole at most once and never past the caps. A file that parses broken keeps the names of its
 * last clean parse for a while (ruling 9). Runs on the calling thread, which must not be the UI's.
 */
fun refreshDisk(root: Path, previous: IndexState?, parserOf: (String) -> LanguageParser?, limits: IndexLimits, now: Long): IndexState =
  refreshListed(root, listDisk(root), previous, parserOf, limits, now)

private val RUN_OUT = FileStamp(-1, -1, null)

/** As [refreshDisk], from a listing the caller already has (git's, with blob ids). */
fun refreshListed(
  root: Path,
  listed: List<Listed>,
  previous: IndexState?,
  parserOf: (String) -> LanguageParser?,
  limits: IndexLimits,
  now: Long,
): IndexState {
  val reader = DiskReader(root, listed.map { it.relative }, limits)
  val old = previous?.index
  val seen = HashMap(previous?.seenClean ?: emptyMap())
  // A file whose kept names have run out is looked at again although it did not change.
  val known = (old?.stamps() ?: emptyMap()).mapValues { (path, stamp) ->
    if (old?.entry(path)?.stale == true && now - (seen[path] ?: 0L) > STALE_MILLIS) RUN_OUT else stamp
  }
  val texts = HashMap<String, String>()
  val plan = indexPlan(listed, known, { path -> (reader.read(path) ?: "").also { texts[path] = it } }, limits)
  val stamps = listed.associateBy({ it.relative }, { FileStamp(it.size, it.modified, it.blob) })
  val parsed = ArrayList<FileEntry>()
  for (path in plan.parse) {
    val parser = parserOf(path) ?: continue
    val text = texts.remove(path) ?: continue
    val stamp = stamps[path] ?: continue
    val fresh = FileEntry(path, stamp, parser.parse(text, path))
    if (!fresh.symbols.broken) seen[path] = now
    parsed += mergeBroken(old?.entry(path), fresh, now, seen[path])
  }
  val parsedPaths = parsed.mapTo(HashSet()) { it.relative }
  val dropped = plan.drop + plan.parse.filter { it !in parsedPaths }
  for (path in dropped) seen.remove(path)
  val base = old ?: RepoIndex(root.toString(), emptyMap(), plan.capped, reader, limits, parserOf)
  return IndexState(applyParsed(base, parsed, dropped, plan.capped).withReader(reader), seen, plan.skipped, parsed.size)
}
