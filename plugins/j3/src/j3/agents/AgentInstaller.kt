package j3.agents

import j3.J3Paths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.future.asDeferred
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermission
import java.security.MessageDigest
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.zip.ZipInputStream
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.inputStream

/** An agent adapter that j3 downloads on first use. [command] is relative to the unpacked archive. */
data class AgentPackage(
  val id: String, val name: String, val version: String, val archiveUrl: String, val sha256: String, val command: String,
  /** The size of the archive in millions of bytes, for the words of the download. */
  val megabytes: Int = 0,
)

/**
 * An adapter that j3 installs once for the whole app. The install runs on a thread of its own, one at a time. A start
 * that waits for it can stop waiting at any moment: the install goes on, and the next start gets what it made.
 */
internal class SharedInstall(private val installed: () -> Path?, private val install: () -> Path) {
  /** The install that runs or ran last. Guarded by this. */
  private var running: CompletableFuture<Path>? = null

  /** The program of the adapter: the one on the disk, or the one the install makes. [downloading] is called before the wait. */
  suspend fun command(downloading: () -> Unit): Path {
    installed()?.let { return it }
    downloading()
    val pending = synchronized(this) {
      running?.takeIf { !it.isDone } ?: CompletableFuture.supplyAsync(install, Dispatchers.IO.asExecutor()).also { running = it }
    }
    return pending.asDeferred().await()
  }
}

/** Something went wrong installing an agent. The message is written for the user and shown in the thread as it is. */
class AgentInstallException(message: String) : Exception(message)

/**
 * Downloads an agent adapter into `<root>/<id>/<version>/`, after checking the archive against its published checksum.
 * j3 fetches adapters to the user's machine at run time; it never ships them.
 */
class AgentInstaller(
  private val root: Path = J3Paths.agents(),
  private val download: (url: String, target: Path) -> Unit = ::httpDownload,
) {
  /** The executable of an installed package, or null when it is not installed. */
  fun installed(pkg: AgentPackage): Path? = commandPath(pkg).takeIf { Files.isExecutable(it) }

  /** One install at a time in the whole app: two threads that both need the agent must not download it twice or undo each other. */
  fun install(pkg: AgentPackage): Path = synchronized(INSTALL_LOCK) { installLocked(pkg) }

  @OptIn(ExperimentalPathApi::class)
  private fun installLocked(pkg: AgentPackage): Path {
    installed(pkg)?.let { return it }
    val agentDir = root.resolve(pkg.id)
    val existedBefore = agentDir.exists()
    Files.createDirectories(agentDir)
    // Unpack beside the final place and move in one step, so a half-installed agent is never found by installed().
    val staging = Files.createTempDirectory(agentDir, "installing-")
    try {
      val archive = staging.resolve("archive.zip")
      try {
        download(pkg.archiveUrl, archive)
      }
      catch (e: IOException) {
        throw AgentInstallException("Could not download the ${pkg.name}: ${e.message}")
      }
      if (!sha256(archive).equals(pkg.sha256, ignoreCase = true)) {
        throw AgentInstallException("Download of ${pkg.name} ${pkg.version} failed its integrity check. Nothing was installed.")
      }
      val unpacked = staging.resolve("unpacked")
      unzip(archive, unpacked, pkg)
      val command = unpacked.resolve(pkg.command).normalize()
      if (!command.startsWith(unpacked) || !Files.isRegularFile(command)) {
        throw AgentInstallException("The ${pkg.name} archive does not contain ${Path.of(pkg.command).fileName}. Nothing was installed.")
      }
      command.toFile().setExecutable(true)
      val target = versionDir(pkg)
      target.deleteRecursively()
      Files.move(unpacked, target, StandardCopyOption.ATOMIC_MOVE)
      return commandPath(pkg)
    }
    finally {
      staging.deleteRecursively()
      if (!existedBefore && installed(pkg) == null) agentDir.deleteRecursively()
    }
  }

  private companion object {
    val INSTALL_LOCK = Any()
  }

  private fun versionDir(pkg: AgentPackage): Path = root.resolve(pkg.id).resolve(pkg.version)

  private fun commandPath(pkg: AgentPackage): Path = versionDir(pkg).resolve(pkg.command).normalize()

  private fun unzip(archive: Path, target: Path, pkg: AgentPackage) {
    // First pass: refuse the whole archive if any entry, such as "../x", would land outside the install folder.
    ZipInputStream(archive.inputStream()).use { zip ->
      while (true) {
        val entry = zip.nextEntry ?: break
        if (!target.resolve(entry.name).normalize().startsWith(target)) {
          throw AgentInstallException("The ${pkg.name} archive is not safe to unpack. Nothing was installed.")
        }
      }
    }
    // Second pass through the zip file system, which keeps the executable bits that the helper programs need.
    Files.createDirectories(target)
    FileSystems.newFileSystem(archive, mapOf("enablePosixFileAttributes" to "true")).use { zip ->
      val root = zip.getPath("/")
      Files.walk(root).use { entries ->
        for (entry in entries) {
          val relative = root.relativize(entry).toString()
          if (relative.isEmpty()) continue
          val out = target.resolve(relative).normalize()
          if (Files.isDirectory(entry)) {
            Files.createDirectories(out)
            continue
          }
          Files.createDirectories(out.parent)
          Files.copy(entry, out, StandardCopyOption.REPLACE_EXISTING)
          val permissions = runCatching { Files.getPosixFilePermissions(entry) }.getOrNull()
          if (permissions != null && PosixFilePermission.OWNER_EXECUTE in permissions) out.toFile().setExecutable(true)
        }
      }
    }
  }

  private fun sha256(file: Path): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
      val buffer = ByteArray(1 shl 16)
      while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        digest.update(buffer, 0, read)
      }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
  }
}

/** How long the download of an adapter may take. */
internal const val DOWNLOAD_LIMIT_MINUTES = 15L

private fun httpDownload(url: String, target: Path) {
  val client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(Duration.ofSeconds(30)).build()
  val request = HttpRequest.newBuilder(URI.create(url)).GET().build()
  // The request's own timeout only covers the wait for the first byte; this bounds the whole download.
  val pending = client.sendAsync(request, HttpResponse.BodyHandlers.ofFile(target))
  val response = try {
    pending.get(DOWNLOAD_LIMIT_MINUTES, TimeUnit.MINUTES)
  }
  catch (e: TimeoutException) {
    pending.cancel(true)
    throw IOException("it took longer than $DOWNLOAD_LIMIT_MINUTES minutes")
  }
  catch (e: InterruptedException) {
    pending.cancel(true)
    throw IOException("the download was interrupted")
  }
  catch (e: ExecutionException) {
    throw IOException(e.cause?.message ?: "the connection failed")
  }
  if (response.statusCode() != 200) throw IOException("the server answered ${response.statusCode()}")
}
