package j3.permissions.rules

import j3.code.jsonObjectOnce
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions

/*
 * j3's own allow rules, by project path, kept outside every repository:
 *
 *   {
 *     "version": 1,
 *     "projects": {
 *       "/Users/me/code/app": ["gradlew test*", "ls*"]
 *     }
 *   }
 *
 * The file holds project paths and patterns, nothing of a command beyond its rule's own words.
 */

const val ALLOW_FILE_BROKEN: String = "allow-rules.json cannot be read. j3 leaves it as it is and honours no allow rule until it is repaired or removed."
const val ALLOW_FILE_NOT_WRITTEN: String = "allow-rules.json could not be written. The rule was not kept."

private const val ALLOW_FILE_CHARS_MAX = 1_000_000
private const val ALLOW_PER_PROJECT_MAX = 500

/** The projects of an allow file with their patterns as written; empty for no file; null when the text is not such a file. */
private fun projectsOf(json: String?): LinkedHashMap<String, List<String>>? {
  val out = LinkedHashMap<String, List<String>>()
  if (json == null || json.isBlank()) return out
  if (json.length > ALLOW_FILE_CHARS_MAX) return null
  val root = jsonObjectOnce(json) ?: return null
  if (!root.containsKey("projects")) return if (root.isEmpty() || root.keys == setOf("version")) out else null
  val projects = root["projects"] as? Map<*, *> ?: return null
  for ((key, value) in projects) {
    val path = key as? String ?: return null
    val list = value as? List<*> ?: return null
    val patterns = ArrayList<String>(list.size)
    for (item in list) patterns += item as? String ?: return null
    out[path] = patterns
  }
  return out
}

private fun quoted(text: String): String {
  val out = StringBuilder(text.length + 2).append('"')
  for (c in text) {
    when {
      c == '"' -> out.append("\\\"")
      c == '\\' -> out.append("\\\\")
      c == '\n' -> out.append("\\n")
      c == '\r' -> out.append("\\r")
      c == '\t' -> out.append("\\t")
      c < ' ' || c == '\u007f' || c == ' ' || c == ' ' -> out.append("\\u").append(c.code.toString(16).padStart(4, '0'))
      else -> out.append(c)
    }
  }
  return out.append('"').toString()
}

private fun written(projects: Map<String, List<String>>): String {
  val out = StringBuilder("{\n  \"version\": 1,\n  \"projects\": {")
  var first = true
  for ((path, patterns) in projects) {
    out.append(if (first) "\n" else ",\n").append("    ").append(quoted(path)).append(": [").append(patterns.joinToString(", ") { quoted(it) }).append(']')
    first = false
  }
  out.append(if (first) "}\n}\n" else "\n  }\n}\n")
  return out.toString()
}

/** What is wrong with an allow file's text: null when it can be read (or there is none). */
fun allowProblem(json: String?): String? = if (projectsOf(json) == null) ALLOW_FILE_BROKEN else null

/** The allow rules kept for [project] in an allow file's text: only patterns of the shape j3 writes ([isAllowPattern]). A text that cannot be read gives none. */
fun allowOf(json: String?, project: String): List<String> = projectsOf(json)?.get(project)?.filter { isAllowPattern(it) }?.distinct() ?: emptyList()

/**
 * An allow file's text with [pattern] kept for [project]; other projects' entries stay as they are. Added twice it is
 * there once. A text that cannot be read is given back as it is, never replaced; so is any text when the pattern is
 * not of the shape j3 writes, or the project has as many rules as j3 keeps.
 */
fun withAllow(json: String?, project: String, pattern: String): String {
  val projects = projectsOf(json) ?: return json ?: ""
  val had = projects[project] ?: emptyList()
  if (!isAllowPattern(pattern) || project.isEmpty() || pattern in had || had.size >= ALLOW_PER_PROJECT_MAX) return json ?: written(projects)
  projects[project] = had + pattern
  return written(projects)
}

/** An allow file's text without [pattern] for [project]; a project left with no rule is dropped. A text that cannot be read is given back as it is. */
fun withoutAllow(json: String?, project: String, pattern: String): String {
  val projects = projectsOf(json) ?: return json ?: ""
  val had = projects[project] ?: return json ?: written(projects)
  if (pattern !in had) return json ?: written(projects)
  val left = had.filter { it != pattern }
  if (left.isEmpty()) projects.remove(project) else projects[project] = left
  return written(projects)
}

/** How often each rule fired, with one more for [rule]. A request that was asked for no single rule (an empty one) counts for none. */
fun counted(counts: Map<String, Int>, rule: String): Map<String, Int> = if (rule.isEmpty()) counts else counts + (rule to (counts[rule] ?: 0) + 1)

/** What was read of the allow rules of one project: the patterns, and what is wrong with the file when it could not be read. */
data class AllowRead(val patterns: List<String>, val problem: String?)

/**
 * The allow rules in one [file], which the caller names (j3's home is not looked for here). The file is read whole
 * each time, never through a link, and written with mode `0600` by replacing it in one step, so a reader sees the
 * old text or the new one. A file that cannot be read is never overwritten.
 */
class AllowRulesStore(private val file: Path) {
  /** One lock for every store of the same file in this process: a change is read, made and written as one step. */
  private val lock: Any = LOCKS.computeIfAbsent(file.toAbsolutePath().normalize()) { Any() }

  private class Text(val json: String?, val problem: String?)

  private fun text(): Text {
    try {
      if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) return Text(null, null)
      if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return Text(null, ALLOW_FILE_BROKEN)
      // Opened without following a link, and read through that one opening: a link put there meanwhile is refused, not read.
      Files.newByteChannel(file, setOf(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)).use { channel ->
        val size = channel.size()
        if (size > ALLOW_FILE_CHARS_MAX * 4L) return Text(null, ALLOW_FILE_BROKEN)
        val bytes = ByteBuffer.allocate(size.toInt())
        while (bytes.hasRemaining() && channel.read(bytes) >= 0) Unit
        val json = String(bytes.array(), 0, bytes.position(), StandardCharsets.UTF_8)
        return Text(json, allowProblem(json))
      }
    }
    catch (_: IOException) {
      return Text(null, ALLOW_FILE_BROKEN)
    }
    catch (_: SecurityException) {
      return Text(null, ALLOW_FILE_BROKEN)
    }
  }

  /** The rules kept for [project], and the file's problem when it has one (then no rule is honoured). */
  fun read(project: String): AllowRead = synchronized(lock) {
    val now = text()
    if (now.problem != null) AllowRead(emptyList(), now.problem) else AllowRead(allowOf(now.json, project), null)
  }

  /** Keeps [pattern] for [project]. Null when it is kept (or was already); else what went wrong, and the file is as it was. */
  fun add(project: String, pattern: String): String? = change { withAllow(it, project, pattern) }

  /** Drops [pattern] for [project]. Null when it is gone; else what went wrong, and the file is as it was. */
  fun remove(project: String, pattern: String): String? = change { withoutAllow(it, project, pattern) }

  private fun change(how: (String?) -> String): String? = synchronized(lock) {
    val now = text()
    if (now.problem != null) return@synchronized now.problem
    val next = how(now.json)
    if (next == (now.json ?: "")) return@synchronized null
    if (write(next)) null else ALLOW_FILE_NOT_WRITTEN
  }

  private fun write(text: String): Boolean {
    var temp: Path? = null
    try {
      val dir = file.toAbsolutePath().parent ?: return false
      Files.createDirectories(dir)
      temp = try {
        Files.createTempFile(dir, ".allow-rules", ".tmp", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
      }
      catch (_: UnsupportedOperationException) {
        Files.createTempFile(dir, ".allow-rules", ".tmp")
      }
      Files.write(temp, text.toByteArray(StandardCharsets.UTF_8))
      try {
        Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
      }
      catch (_: AtomicMoveNotSupportedException) {
        Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING)
      }
      temp = null
      return true
    }
    catch (_: IOException) {
      return false
    }
    catch (_: SecurityException) {
      return false
    }
    finally {
      temp?.let { runCatching { Files.deleteIfExists(it) } }
    }
  }

  private companion object {
    val LOCKS = java.util.concurrent.ConcurrentHashMap<Path, Any>()
  }
}

/** How often each rule fired in each project since j3 started: in memory only. It holds rules (patterns), never a command. */
class RuleCounters {
  private val byProject = HashMap<String, Map<String, Int>>()

  /** One more for [rule] of [project]. */
  fun fired(project: String, rule: String) {
    synchronized(byProject) { byProject[project] = counted(byProject[project] ?: emptyMap(), rule) }
  }

  /** The counts of [project]: a rule that never fired is not there. */
  fun counts(project: String): Map<String, Int> = synchronized(byProject) { byProject[project] ?: emptyMap() }

  /** Forgets the counts of [project]. */
  fun clear(project: String) {
    synchronized(byProject) { byProject.remove(project) }
  }
}
