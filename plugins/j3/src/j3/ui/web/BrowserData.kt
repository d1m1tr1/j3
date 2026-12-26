package j3.ui.web

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.project.Project
import j3.checkpoints.jdkFileSystem
import j3.workspace.J3Workspace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.HexFormat

private val browserClearing = BrowserClearing()
private const val MARKER = ".j3-clear-browser-on-restart"

/** Called only after the user has confirmed. Never touch a running browser's profile. */
internal suspend fun clearBrowserData(project: Project): Boolean = withContext(Dispatchers.IO) {
  !project.isDisposed && J3Workspace.isWorkspace(project) && withBrowserProfile { browserClearing.request(it) }
}

/** Called on IO at application initialization and again just before starting the optional engine. */
fun prepareBrowserData(started: () -> Boolean): Boolean = withBrowserProfile { browserClearing.prepare(it, started) }

private fun withBrowserProfile(work: (Path) -> Boolean): Boolean = safely {
  val system = PathManager.getSystemDir()
  val default = system.resolve("jcef_cache")
  val profile = Path.of(System.getProperty("ide.browser.jcef.cache.path", default.toString()))
  val trial = Path.of(System.getProperty("user.home"), ".j3-dev-jcef")
  if (profile != default && !(ApplicationManager.getApplication().isInternal && profile == trial.resolve("jcef") &&
      system == trial.resolve("system") && trial.toRealPath() == trial)) return@safely false
  work(jdkFileSystem().getPath(profile.toString()))
}

/** Whether a link, or a junction of Windows, lies at [path]. */
fun isBrowserLink(path: Path): Boolean = j3.disk.isLink(path)

private inline fun safely(work: () -> Boolean): Boolean = try {
  work()
}
catch (e: Exception) {
  rethrowControlFlowException(e)
  false
}

/**
 * The marker contains file identities, never paths. Hold the parent open through both validation and deletion.
 * A second window can neither clear an active profile nor consume the request made in this process.
 */
internal class BrowserClearing {
  private var queued = false

  @Synchronized
  fun request(profile: Path): Boolean = safely {
    inParent(profile) { parent, marker, names ->
      val identities = names.map { parent.identity(it) ?: "-" }
      val bytes = identities.joinToString("\n").toByteArray()
      if (queued) return@inParent parent.marker(marker) == bytes.decodeToString()
      if (parent.attributes(marker) != null) return@inParent false
      parent.newByteChannel(marker, setOf(CREATE_NEW, WRITE, NOFOLLOW_LINKS)).use { output ->
        val source = ByteBuffer.wrap(bytes)
        while (source.hasRemaining()) check(output.write(source) > 0)
        (output as? FileChannel)?.force(true)
      }
      check(parent.marker(marker) == bytes.decodeToString())
      queued = true
      true
    }
  }

  @Synchronized
  fun prepare(profile: Path, started: () -> Boolean): Boolean = safely {
    inParent(profile) { parent, marker, names ->
      if (names.any { parent.attributes(it)?.isDirectory == false }) return@inParent false
      val stored = parent.marker(marker) ?: return@inParent !queued
      if (queued) return@inParent true
      if (started()) return@inParent false
      val identities = stored.split('\n')
      check(identities.size == names.size && identities.all { it == "-" || it.matches(Regex("[0-9a-f]{64}")) })
      // Validate both before touching either. Missing directories are fine after a partially completed cleanup.
      names.forEachIndexed { i, name -> parent.identity(name)?.let { check(it == identities[i]) } }
      names.forEachIndexed { i, name ->
        if (parent.attributes(name) != null) parent.removeDirectory(name, identities[i], 0)
      }
      check(names.all { parent.attributes(it) == null } && parent.marker(marker) == stored)
      parent.deleteFile(marker)
      true
    }
  }
}

private typealias Held = SecureDirectoryStream<Path>

private fun inParent(profile: Path, work: (Held, Path, List<Path>) -> Boolean): Boolean {
  check(profile.isAbsolute && profile.normalize() == profile && profile.fileName.toString() in setOf("jcef_cache", "jcef"))
  val parent = profile.parent
  check(parent.parent != null && parent.toRealPath() == parent)
  val fs = profile.fileSystem
  fun descend(current: Held, index: Int): Boolean {
    if (index == parent.nameCount) return work(current, fs.getPath(MARKER), listOf(profile.fileName, fs.getPath("jcef_cache_temp")))
    return current.newDirectoryStream(parent.getName(index), NOFOLLOW_LINKS).use { descend(it, index + 1) }
  }
  return j3.disk.openFolder(parent.root).use { opened ->
    descend(opened as? Held ?: return false, 0)
  }
}

private fun Held.attributes(name: Path): BasicFileAttributes? = try {
  getFileAttributeView(name, BasicFileAttributeView::class.java, NOFOLLOW_LINKS).readAttributes()
}
catch (_: NoSuchFileException) {
  null
}

private fun Held.marker(name: Path): String? {
  val attr = attributes(name) ?: return null
  check(attr.isRegularFile && attr.size() in 3..129)
  val data = ByteBuffer.allocate(130)
  newByteChannel(name, setOf(READ, NOFOLLOW_LINKS)).use { input ->
    while (data.hasRemaining() && input.read(data) > 0) { }
  }
  check(data.position().toLong() == attr.size())
  return data.array().decodeToString(0, data.position())
}

private fun BasicFileAttributes.identity(): String {
  check(isDirectory)
  val key = checkNotNull(fileKey()).toString() + "/" + creationTime().toString()
  return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(key.toByteArray()))
}

private fun Held.identity(name: Path): String? = attributes(name)?.identity()

private fun Held.removeDirectory(name: Path, expected: String, depth: Int) {
  check(depth < 128)
  newDirectoryStream(name, NOFOLLOW_LINKS).use { child ->
    check(child.getFileAttributeView(BasicFileAttributeView::class.java).readAttributes().identity() == expected)
    for (item in child) {
      val entry = item.fileName
      val found = child.attributes(entry) ?: continue
      if (found.isDirectory) child.removeDirectory(entry, found.identity(), depth + 1)
      else child.deleteFile(entry) // A link inside the profile is unlinked, never followed.
    }
  }
  check(identity(name) == expected)
  deleteDirectory(name)
}
