package j3.repos

import j3.J3Paths
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

@Serializable
private data class StoredRepo(val root: String, val name: String, val kind: String, val parent: String? = null, val initialised: Boolean = true)

@Serializable
private data class StoredScan(val repos: List<StoredRepo> = emptyList(), val looked: Int = 0, val capped: Boolean = false, val scannedAt: Long? = null)

@Serializable
private data class StoredFile(val version: Int = 1, val projects: Map<String, StoredScan> = emptyMap())

private val FORMAT = Json { ignoreUnknownKeys = true }

/**
 * What the scans found, by project folder, in the file `repos.json` of j3's home. `projects.json` keeps its form:
 * the list of repositories is remembered here. The file is written whole, through a temporary file.
 */
class RepoStore(private val file: Path = J3Paths.home().resolve("repos.json")) {
  // One lock for every store of the process: two stores of one file do not write over each other.
  private val lock = LOCK

  /** What the last scan of [project] found; null when the project was never scanned. */
  fun of(project: String): ScanResult? = synchronized(lock) { read()[project] }

  /** When [project] was last scanned, in milliseconds; null when it never was, and for a scan from before the time was kept. */
  fun scannedAt(project: String): Long? = synchronized(lock) { read(); times[project] }

  /** The times of the scans as the file had them at the last read. */
  private var times: Map<String, Long> = emptyMap()

  /** Every project that was scanned, with what was found. */
  fun all(): Map<String, ScanResult> = synchronized(lock) { read() }

  fun put(project: String, result: ScanResult, scannedAt: Long = System.currentTimeMillis()) = synchronized(lock) {
    val current = read()
    times = times + (project to scannedAt)
    write(current + (project to result))
  }

  fun forget(project: String) = synchronized(lock) {
    val current = read()
    if (project in current) write(current - project)
  }

  private fun read(): Map<String, ScanResult> {
    times = emptyMap()
    if (!Files.exists(file)) return emptyMap()
    return try {
      val stored = FORMAT.decodeFromString(StoredFile.serializer(), Files.readString(file)).projects
      times = stored.mapNotNull { (project, scan) -> scan.scannedAt?.let { project to it } }.toMap()
      stored.mapNotNull { (project, scan) ->
        val repos = scan.repos.map { repo ->
          val kind = RepoKind.entries.firstOrNull { it.name == repo.kind } ?: return@mapNotNull null
          Repo(repo.root, project, repo.name, kind, repo.parent, repo.initialised)
        }
        project to ScanResult(repos, scan.looked, scan.capped)
      }.toMap()
    }
    catch (_: Exception) {
      // Unreadable: treated as empty, and left alone until there is something to write.
      emptyMap()
    }
  }

  private companion object {
    val LOCK = Any()
  }

  private fun write(scans: Map<String, ScanResult>) {
    Files.createDirectories(file.parent)
    val stored = StoredFile(projects = scans.mapValues { (project, scan) ->
      StoredScan(scan.repos.map { StoredRepo(it.root, it.name, it.kind.name, it.parent, it.initialised) }, scan.looked, scan.capped, times[project])
    })
    val temp = file.resolveSibling(file.fileName.toString() + ".tmp")
    Files.writeString(temp, FORMAT.encodeToString(StoredFile.serializer(), stored))
    Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
  }
}

private const val DAY_MS = 24 * 60 * 60 * 1000L

/**
 * Whether a project that was scanned at [scannedAt] is scanned again when j3 starts, at [now]: its last scan is
 * older than a day, or has no time. A repository that was cloned while j3 was closed is found this way.
 */
fun rescanDue(scannedAt: Long?, now: Long): Boolean = scannedAt == null || now - scannedAt > DAY_MS
