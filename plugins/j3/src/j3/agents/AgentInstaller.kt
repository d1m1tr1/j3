package j3.agents

import com.intellij.openapi.diagnostic.logger
import j3.J3Paths
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.future.asDeferred
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.FileSystemException
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermission
import java.security.MessageDigest
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.inputStream

/**
 * An agent adapter that j3 downloads on first use. [command] is relative to the unpacked archive, which is a `.zip` or
 * a `.tar.gz` by the end of [archiveUrl].
 */
data class AgentPackage(
  val id: String, val name: String, val version: String, val archiveUrl: String, val sha256: String, val command: String,
  /** The size of the archive in millions of bytes, for the words of the download. */
  val megabytes: Int = 0,
  /** The files at the top of the archive that are not unpacked. The checksum is that of the whole archive. */
  val leftOut: Set<String> = emptySet(),
  /** The one folder at the top of the archive that everything lies in. It is not made; empty: there is none. */
  val top: String = "",
  /** All that is unpacked, by its path under [top]; one that ends with `/` is a folder with all in it. Empty: everything. */
  val only: Set<String> = emptySet(),
  /** The symbolic links of the archive, by their whole names, which are passed over. Any other link refuses the archive. */
  val links: Set<String> = emptySet(),
) {
  /** Where the entry [path] of the archive goes, a path without `.` and `..`; null when it is not unpacked. */
  internal fun placeOf(path: String): String? {
    val own = if (top.isEmpty()) path else if (path.startsWith("$top/")) path.removePrefix("$top/") else return null
    return own.takeIf { it !in leftOut && (only.isEmpty() || only.any { part -> if (part.endsWith("/")) own.startsWith(part) else own == part }) }
  }
}

/** How the install of an adapter stands in this run of j3. */
internal sealed interface InstallState {
  data object Idle : InstallState

  /** [done] bytes of [of] are there; null: not counted. */
  data class Running(val done: Long, val of: Long?) : InstallState
  data object Done : InstallState
  /** [node]: j3's own Node.js did not come, and with it nothing that needs it. */
  data class Failed(val message: String, val node: NodeTrouble? = null) : InstallState
}

/** What an install says while it runs, on its own thread. */
internal interface InstallReport {
  /** What a thread that waits shows. */
  fun say(text: String)
  fun read(done: Long, of: Long?)
}

/**
 * An adapter that j3 installs once for the whole app. The install runs on a thread of its own, one at a time. A start
 * that waits for it can stop waiting at any moment: the install goes on, and the next start gets what it made. Both
 * [installed] and [install] get the environment of the one that asks first.
 */
internal class SharedInstall<T : Any>(private val installed: (Map<String, String>) -> T?, private val install: (Map<String, String>, InstallReport) -> T) {
  private class Run<T>(val future: CompletableFuture<T>) {
    lateinit var thread: Thread
    var words: String? = null
    val hearers = ArrayList<(String) -> Unit>()
  }

  /** The install that runs or ran last. Guarded by this. */
  private var running: Run<T>? = null
  private var stopped = false

  private val _state = MutableStateFlow<InstallState>(InstallState.Idle)
  val state: StateFlow<InstallState> = _state

  /** What is on the disk now; it installs nothing. Not on the UI thread. */
  fun ready(env: Map<String, String> = emptyMap()): T? = installed(env)

  /** The adapter: the one on the disk, or the one the install makes. [say] gets the words of the install while this waits. */
  suspend fun command(env: Map<String, String> = emptyMap(), say: (String) -> Unit): T {
    installed(env)?.let { return it }
    val run = synchronized(this) {
      if (stopped) throw InstallStopped()
      val run = running?.takeIf { !it.future.isDone } ?: begin(env)
      run.words?.let(say)
      run.hearers += say
      run
    }
    try {
      return run.future.asDeferred().await()
    }
    finally {
      synchronized(this) { run.hearers -= say }
    }
  }

  /** Begins an install. Under this. */
  private fun begin(env: Map<String, String>): Run<T> {
    val run = Run<T>(CompletableFuture())
    val report = object : InstallReport {
      override fun say(text: String) = synchronized(this@SharedInstall) {
        run.words = text
        run.hearers.toList().forEach { it(text) }
      }

      override fun read(done: Long, of: Long?) {
        _state.value = InstallState.Running(done, of)
      }
    }
    _state.value = InstallState.Running(0, null)
    // Of its own, so that the end of j3 can interrupt it and nothing else.
    run.thread = Thread({
      try {
        val made = install(env, report)
        _state.value = InstallState.Done
        run.future.complete(made)
      }
      catch (e: Throwable) {
        _state.value = InstallState.Failed(e.message.orEmpty(), (e as? NodeProblem)?.trouble)
        run.future.completeExceptionally(e)
      }
    }, "j3 adapter install").apply { isDaemon = true }
    running = run
    run.thread.start()
    return run
  }

  /** j3 ends: ends the install that runs, waits [waitMs] at most until it took its half away, and begins none any more. */
  fun stop(waitMs: Long) {
    val thread = synchronized(this) {
      stopped = true
      running?.thread
    } ?: return
    thread.interrupt()
    thread.join(waitMs)
  }
}

/** Something went wrong installing an agent. The message is written for the user and shown in the thread as it is. */
open class AgentInstallException(message: String) : Exception(message)

/** What came is not what j3 knows by its checksum. */
internal class BadSum(message: String) : AgentInstallException(message)

/** j3 ends while an adapter is installed. */
internal class InstallStopped : AgentInstallException("The download was stopped, because j3 is closing.")

/**
 * Downloads an agent adapter into `<root>/<id>/<version>/`, after checking the archive against its published checksum.
 * j3 fetches adapters to the user's machine at run time; it never ships them.
 */
class AgentInstaller(
  private val root: Path = J3Paths.agents(),
  /** Told how many bytes are there so far. */
  private val download: (url: String, target: Path, read: (Long) -> Unit) -> Unit = ::httpDownload,
  private val running: () -> List<String>? = ::runningCommands,
  /** Has the last word on what was unpacked, before it is in its place: it fails, or writes down what it must know later. */
  private val finish: (folder: Path) -> Unit = {},
  /** Whether what lies in the folder of an install is all of it. */
  private val whole: (folder: Path) -> Boolean = { true },
) {
  /**
   * The executable of an installed package, or null when it is not installed. One of the same version that was unpacked
   * from another archive, or does not say from which, is not this one: a home can come from another computer.
   */
  fun installed(pkg: AgentPackage): Path? = commandPath(pkg).takeIf { Files.isExecutable(it) && madeOf(versionDir(pkg)).equals(pkg.sha256, ignoreCase = true) && whole(versionDir(pkg)) }

  /** One install at a time in the whole app: two threads that both need the agent must not download it twice or undo each other. */
  fun install(pkg: AgentPackage, read: (Long) -> Unit = {}): Path = synchronized(INSTALL_LOCK) { installLocked(pkg, read) }

  private fun installLocked(pkg: AgentPackage, read: (Long) -> Unit): Path {
    installed(pkg)?.let { return it }
    refuseInUse(versionDir(pkg), pkg.name, running)
    val agentDir = root.resolve(pkg.id)
    val existedBefore = agentDir.exists()
    Files.createDirectories(agentDir)
    // Unpack beside the final place and move in one step, so a half-installed agent is never found by installed().
    val staging = Files.createTempDirectory(agentDir, STAGING)
    try {
      val archive = staging.resolve("archive")
      try {
        download(pkg.archiveUrl, archive, read)
      }
      catch (e: IOException) {
        throw AgentInstallException("Could not download the ${pkg.name}: ${e.message}")
      }
      if (!sha256(archive).equals(pkg.sha256, ignoreCase = true)) {
        throw BadSum("Download of ${pkg.name} ${pkg.version} failed its integrity check. Nothing was installed.")
      }
      val unpacked = staging.resolve("unpacked")
      try {
        if (pkg.archiveUrl.endsWith(".tar.gz")) untar(archive, unpacked, pkg) else unzip(archive, unpacked, pkg)
      }
      catch (e: IOException) {
        LOG.warn("j3: an adapter was not unpacked (${e.javaClass.simpleName})")
        throw AgentInstallException("Could not unpack the ${pkg.name}. Nothing was installed.")
      }
      val command = unpacked.resolve(pkg.command).normalize()
      if (!command.startsWith(unpacked) || !Files.isRegularFile(command)) {
        throw AgentInstallException("The ${pkg.name} archive does not contain ${Path.of(pkg.command).fileName}. Nothing was installed.")
      }
      command.toFile().setExecutable(true)
      finish(unpacked)
      Files.writeString(unpacked.resolve(MADE_OF), pkg.sha256)
      replaceFolder(unpacked, versionDir(pkg))
      return commandPath(pkg)
    }
    finally {
      cleanUp(staging)
      if (!existedBefore && installed(pkg) == null) cleanUp(agentDir)
    }
  }

  private companion object {
    val LOG = logger<AgentInstaller>()
  }

  private fun unsafe(pkg: AgentPackage) = AgentInstallException("The ${pkg.name} archive is not safe to unpack. Nothing was installed.")

  /** Where the entry [name] of an archive goes in [target]; null when that would be outside of it. */
  private fun inside(target: Path, name: String): Path? =
    try { target.resolve(name).normalize().takeIf { it.startsWith(target) } } catch (_: java.nio.file.InvalidPathException) { null }

  /** Where what the archive has at [at], under [target], is unpacked to; null when it is not unpacked. */
  private fun placed(target: Path, at: Path, pkg: AgentPackage): Path? = pkg.placeOf(target.relativize(at).joinToString("/"))?.let(target::resolve)

  private fun versionDir(pkg: AgentPackage): Path = root.resolve(pkg.id).resolve(pkg.version)

  private fun commandPath(pkg: AgentPackage): Path = versionDir(pkg).resolve(pkg.command).normalize()

  private fun unzip(archive: Path, target: Path, pkg: AgentPackage) {
    // First pass: refuse the whole archive if any entry, such as "../x", would land outside the install folder.
    ZipInputStream(archive.inputStream()).use { zip ->
      while (true) {
        val entry = zip.nextEntry ?: break
        if (inside(target, entry.name) == null) throw unsafe(pkg)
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
          val out = placed(target, inside(target, relative) ?: throw unsafe(pkg), pkg) ?: continue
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

  /**
   * Unpacks the files and folders of a `.tar.gz` ([TarReader]). Any other entry, a link too that is not one of [AgentPackage.links], refuses the whole archive, and
   * so does one that would land outside [target]. What was unpacked until then goes with the folder of the install.
   */
  private fun untar(archive: Path, target: Path, pkg: AgentPackage) {
    Files.createDirectories(target)
    TarReader(GZIPInputStream(archive.inputStream().buffered(), 1 shl 16)).use { tar ->
      while (true) {
        val entry = tar.next() ?: break
        val at = inside(target, entry.name) ?: throw unsafe(pkg)
        when (entry.kind) {
          TarKind.FOLDER -> if (at != target) placed(target, at, pkg)?.let { Files.createDirectories(it) }
          TarKind.OTHER -> if (!entry.link || entry.name !in pkg.links) {
            LOG.warn("j3: an archive has an entry that is no file, folder or known link: ${pkg.name} ${pkg.version}")
            throw unsafe(pkg)
          }
          TarKind.FILE -> {
            if (at == target) throw unsafe(pkg)
            val out = placed(target, at, pkg) ?: continue
            Files.createDirectories(out.parent)
            Files.newOutputStream(out).use(tar::copyTo)
            if (entry.executable) out.toFile().setExecutable(true)
          }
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

/** One install, and one clean-up of half ones, at a time in the whole app. */
internal val INSTALL_LOCK = Any()

/** The file of j3's in the folder of an adapter: the sum of the archive it was unpacked from, or [NpmAdapter.mark]. */
internal const val MADE_OF = ".j3-archive"

/** What the adapter in [folder] was made of; null when it does not say. */
internal fun madeOf(folder: Path): String? = try {
  Files.readString(folder.resolve(MADE_OF)).trim()
}
catch (_: IOException) {
  null
}

/** What the folder of an install that runs begins with. The rest is a number. */
internal const val STAGING = "installing-"

/** How long a move waits on Windows for a file that is held. */
private val HELD_WAIT_MS = if (System.getProperty("os.name").orEmpty().startsWith("Windows")) 20_000L else 0L

/**
 * Moves [from] to [to] in one step. Windows refuses that while a program that just ran, or the antivirus that looks at
 * it, still holds a file in there: there the move is tried again for [waitMs].
 */
internal fun moveWhole(from: Path, to: Path, waitMs: Long = HELD_WAIT_MS, move: (Path, Path) -> Unit = { a, b -> Files.move(a, b, StandardCopyOption.ATOMIC_MOVE) }) {
  val until = System.nanoTime() + waitMs * 1_000_000
  while (true) {
    try {
      return move(from, to)
    }
    catch (e: NoSuchFileException) {
      throw e
    }
    catch (e: FileSystemException) {
      if (System.nanoTime() >= until) throw e
    }
    try {
      Thread.sleep(HELD_LOOK_MS)
    }
    catch (_: InterruptedException) {
      throw InstallStopped()
    }
  }
}

private const val HELD_LOOK_MS = 100L

/** Takes away what an install does not need any more. What is held stays until the next start of j3, and is no reason for the install to fail, nor hides why it did. */
@OptIn(ExperimentalPathApi::class)
internal fun cleanUp(folder: Path) {
  try { folder.deleteRecursively() } catch (e: IOException) { logger<AgentInstaller>().info("j3: a folder of an install was left (${e.javaClass.simpleName})") }
}

/** Puts [made] in the place of [target]. What was there goes out of the way first and is deleted only when the new one is in its place. */
@OptIn(ExperimentalPathApi::class)
internal fun replaceFolder(made: Path, target: Path, move: (Path, Path) -> Unit = { from, to -> moveWhole(from, to) }) {
  val old = if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) goingPlace(target).also { move(target, it) } else null
  try {
    move(made, target)
  }
  catch (e: Exception) {
    old?.let { move(it, target) }
    throw e
  }
  // One that cannot be deleted whole is no version any more, and goes at the next start.
  old?.let { runCatching { it.deleteRecursively() } }
}

/** How long the download of an adapter may take. */
internal const val DOWNLOAD_LIMIT_MINUTES = 15L

/** How many bytes come between two words of a download. */
private const val READ_STEP = 256 * 1024L

private fun httpDownload(url: String, target: Path, read: (Long) -> Unit) {
  val client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(Duration.ofSeconds(30))
    .proxy(withEnvironmentProxy(settingsProxy(), System.getenv())).also { builder ->
      settingsProxyLogin()?.let(builder::authenticator)
      trustedContext()?.let(builder::sslContext)
    }.build()
  val request = HttpRequest.newBuilder(URI.create(url)).GET().build()
  // The request's own timeout only covers the wait for the first byte; this bounds the whole download.
  val pending = client.sendAsync(request) { info ->
    if (info.statusCode() == 200) Counted(HttpResponse.BodySubscribers.ofFile(target), read) else HttpResponse.BodySubscribers.replacing(target)
  }
  val response = try {
    pending.get(DOWNLOAD_LIMIT_MINUTES, TimeUnit.MINUTES)
  }
  catch (_: TimeoutException) {
    pending.cancel(true)
    throw IOException("it took longer than $DOWNLOAD_LIMIT_MINUTES minutes")
  }
  catch (_: InterruptedException) {
    pending.cancel(true)
    throw InstallStopped()
  }
  catch (e: ExecutionException) {
    throw IOException(e.cause?.message ?: "the connection failed")
  }
  finally {
    // Not close(), which waits for what still runs.
    client.shutdownNow()
  }
  if (response.statusCode() != 200) throw IOException("the server answered ${response.statusCode()}")
}

/** Hands the body on to [to], and tells [read] how many bytes came: at each [READ_STEP] and at the end. */
private class Counted(private val to: HttpResponse.BodySubscriber<Path>, private val read: (Long) -> Unit) : HttpResponse.BodySubscriber<Path> {
  private var done = 0L
  private var told = 0L

  override fun getBody() = to.body
  override fun onSubscribe(subscription: java.util.concurrent.Flow.Subscription) = to.onSubscribe(subscription)

  override fun onNext(item: List<java.nio.ByteBuffer>) {
    done += item.sumOf { it.remaining() }
    to.onNext(item)
    if (done - told < READ_STEP) return
    told = done
    read(done)
  }

  override fun onError(problem: Throwable) = to.onError(problem)

  override fun onComplete() {
    if (told != done) read(done)
    to.onComplete()
  }
}
