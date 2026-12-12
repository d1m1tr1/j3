package j3.dev

import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.TimeUnit

/** The bytes read at a time when a file is searched for a marker. */
internal const val HISTORY_CHUNK = 1 shl 20

/** A place where an agent documents that it keeps its sessions. */
internal sealed interface HistoryPlace {
  /** A folder: every file under it, at any depth, with its size and time. */
  data class Tree(val path: Path) : HistoryPlace

  /** A file that other sessions of the user write too: how often it names each marker. */
  data class Shared(val path: Path) : HistoryPlace

  /** A folder that other sessions fill too: how many of its entries, at any depth, are named after each marker. */
  data class Named(val path: Path) : HistoryPlace

  /** A command of the agent that lists what it keeps, run in [cwd]: its output, and how often it names each marker. */
  data class Command(val name: String, val argv: List<String>, val cwd: Path) : HistoryPlace
}

/** A file, or the output of a command, as a look saw it. */
internal data class Seen(val size: Long, val modified: Long)

/**
 * What one look at the places found. [files]: each file of a tree, each shared file and each command, by its path or
 * name. [counts]: how often each shared file and command named each marker, by `<path or name> <marker>`. [unread]:
 * each path or command that could not be read.
 */
internal data class HistoryLook(val files: Map<String, Seen>, val counts: Map<String, Int>, val unread: List<String>, val shared: Set<String>)

/** What a session left in the places. [clean] only when nothing was left and everything could be read. */
internal data class HistoryVerdict(val left: List<String>, val unread: List<String>) {
  val clean: Boolean get() = left.isEmpty() && unread.isEmpty()
}

/**
 * Looks at [places]: each file under a tree with its size and time, and how often each shared file and command names
 * each of [markers]. A place that is not there has no file. A folder, a file or a command that cannot be read is in
 * [HistoryLook.unread]: it is never taken as empty. It reads the disk and runs commands: not for the UI thread.
 */
internal fun lookAt(places: List<HistoryPlace>, markers: List<String>): HistoryLook {
  val files = LinkedHashMap<String, Seen>()
  val counts = LinkedHashMap<String, Int>()
  val unread = ArrayList<String>()
  val shared = LinkedHashSet<String>()
  for (place in places) {
    when (place) {
      is HistoryPlace.Tree -> tree(place.path, files, unread)
      is HistoryPlace.Shared -> {
        val path = place.path
        shared += path.toString()
        try {
          if (!there(path)) continue
          val attributes = Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
          files[path.toString()] = Seen(attributes.size(), attributes.lastModifiedTime().toMillis())
          for (marker in markers) counts["$path $marker"] = countIn(path, marker.toByteArray())
        }
        catch (_: Exception) {
          unread += path.toString()
        }
      }
      is HistoryPlace.Named -> {
        if (markers.isEmpty()) continue
        val present = try {
          there(place.path)
        }
        catch (_: IOException) {
          unread += place.path.toString()
          continue
        }
        if (!present) continue
        val names = ArrayList<String>()
        val folder = HashMap<String, Seen>()
        val failed = ArrayList<String>()
        tree(place.path, folder, failed, names)
        if (failed.isNotEmpty()) unread += failed
        else for (marker in markers) counts["${place.path} $marker"] = names.count { it.contains(marker) }
      }
      is HistoryPlace.Command -> {
        shared += place.name
        val output = listing(place)
        if (output == null) {
          unread += place.name
          continue
        }
        val bytes = output.toByteArray()
        files[place.name] = Seen(bytes.size.toLong(), output.hashCode().toLong())
        for (marker in markers) counts["${place.name} $marker"] = count(bytes, bytes.size, marker.toByteArray(), 0)
      }
    }
  }
  return HistoryLook(files, counts, unread, shared)
}

/** Each file under [root], at any depth, into [files]; each folder or file that cannot be read into [unread]. A link is not followed. */
private fun tree(root: Path, files: MutableMap<String, Seen>, unread: MutableList<String>, names: MutableList<String>? = null) {
  try {
    if (!there(root)) return
    Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
      override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
        if (dir != root) names?.add(dir.fileName.toString())
        return FileVisitResult.CONTINUE
      }

      override fun visitFile(file: Path, attributes: BasicFileAttributes): FileVisitResult {
        names?.add(file.fileName.toString())
        files[file.toString()] = Seen(attributes.size(), attributes.lastModifiedTime().toMillis())
        return FileVisitResult.CONTINUE
      }

      override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
        unread += file.toString()
        return FileVisitResult.CONTINUE
      }

      override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
        if (exc != null) unread += dir.toString()
        return FileVisitResult.CONTINUE
      }
    })
  }
  catch (_: Exception) {
    unread += root.toString()
  }
}

/**
 * Whether [path] is there. False only when it is known not to be there; it throws when that cannot be known (a folder
 * above it that cannot be searched, for one). A link is not followed.
 */
private fun there(path: Path): Boolean = when {
  Files.exists(path, LinkOption.NOFOLLOW_LINKS) -> true
  Files.notExists(path, LinkOption.NOFOLLOW_LINKS) -> false
  else -> throw IOException("It cannot be known whether $path is there.")
}

/** The output of [command]; null when it did not end in 60 s or ended with an error. */
private fun listing(command: HistoryPlace.Command): String? = try {
  val process = ProcessBuilder(command.argv).directory(command.cwd.toFile()).redirectErrorStream(true).redirectInput(ProcessBuilder.Redirect.from(java.io.File("/dev/null"))).start()
  val output = java.util.concurrent.CompletableFuture.supplyAsync { process.inputStream.readBytes().decodeToString() }
  if (!process.waitFor(60, TimeUnit.SECONDS)) {
    process.destroyForcibly()
    null
  }
  else if (process.exitValue() != 0) null
  else output.get(10, TimeUnit.SECONDS)
}
catch (_: Exception) {
  null
}

/**
 * What the session left, from a look [before] and one [after] it: each file of a tree that came, changed or went, and
 * each marker that a shared file or a command names more often than before. A shared file that only changed is not
 * counted: other sessions of the user write it too. Every path that either look could not read is in [HistoryVerdict.unread].
 */
internal fun historyLeft(before: HistoryLook, after: HistoryLook): HistoryVerdict {
  val left = ArrayList<String>()
  for (path in (before.files.keys + after.files.keys).toSortedSet()) {
    val was = before.files[path]
    val now = after.files[path]
    val shared = path in before.shared || path in after.shared
    // A shared file that only changed is not counted: other sessions of the user write it too. A command's output is the agent's own list.
    val whole = !shared || isCommand(path, after)
    when {
      was == null && now != null && whole -> left += "added $path"
      was != null && now == null && whole -> left += "removed $path"
      was != null && now != null && was != now && whole -> left += "changed $path"
    }
  }
  for ((key, count) in after.counts) {
    val earlier = before.counts[key] ?: 0
    if (count > earlier) left += "${key.substringBeforeLast(' ')} names ${key.substringAfterLast(' ')} $count times, before $earlier"
  }
  return HistoryVerdict(left, (before.unread + after.unread).distinct())
}

/** Whether [name] is a command of [look]: its whole output is the agent's own list, so any change of it is history. */
private fun isCommand(name: String, look: HistoryLook): Boolean = name in look.shared && !name.startsWith("/")

/** How often [marker] stands in [file], read in chunks of [HISTORY_CHUNK] bytes. A link is not followed. */
internal fun countIn(file: Path, marker: ByteArray): Int {
  if (marker.isEmpty()) return 0
  val buffer = ByteArray(HISTORY_CHUNK + marker.size - 1)
  var total = 0
  Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS).use { input ->
    // The last bytes of a chunk are kept in front of the next one: a marker across the edge is found once.
    var kept = 0
    while (true) {
      val read = input.readNBytes(buffer, kept, buffer.size - kept)
      if (read <= 0) break
      val length = kept + read
      total += count(buffer, length, marker, 0)
      kept = minOf(marker.size - 1, length)
      System.arraycopy(buffer, length - kept, buffer, 0, kept)
    }
  }
  return total
}

/** How often [marker] stands in the first [length] bytes of [bytes], from [from]. */
private fun count(bytes: ByteArray, length: Int, marker: ByteArray, from: Int): Int {
  if (marker.isEmpty()) return 0
  var total = 0
  var at = from
  while (at + marker.size <= length) {
    var same = true
    for (k in marker.indices) if (bytes[at + k] != marker[k]) { same = false; break }
    if (same) { total++; at += marker.size } else at++
  }
  return total
}
