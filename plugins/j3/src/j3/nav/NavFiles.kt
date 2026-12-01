package j3.nav

import j3.checkpoints.jdkFileSystem
import j3.code.IndexLimits
import j3.code.RootFiles
import j3.code.RootListing
import j3.code.RootReader
import j3.code.listDisk
import java.io.IOException
import java.nio.channels.Channels
import java.nio.file.DirectoryStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributeView

/**
 * The files of a root as the disk has them, through the file system of the JDK itself. The running app puts a file
 * system of its own in front of that one, and a folder opened through it cannot be read step by step: the reader of
 * the code index, which reads nothing where it cannot do that, would read no file at all in the app.
 */
internal object JdkRootFiles : RootFiles {
  override fun list(root: String): RootListing = listDisk(jdkFileSystem().getPath(root)).let { RootListing(it.files, it.complete) }

  override fun reader(root: String, listed: List<String>, limits: IndexLimits): RootReader = JdkReader(jdkFileSystem().getPath(root), listed, limits)

  override fun reader(root: String, listed: List<String>, limits: IndexLimits, identity: j3.code.RootIdentity): RootReader =
    JdkReader(jdkFileSystem().getPath(root), listed, limits, expected = identity)
}

/**
 * Reads inside [given] only, a root of the code index: every folder on the way to a file is opened as itself from
 * the folder before it, no link followed, so that nothing is read through a link, through a linked folder, or by a
 * path that steps out; nothing over the size cap is read. Where the system cannot open folders so, nothing is read.
 * Every name is a name of the root's own file system. [listed] are the root's files as its listing gave them.
 */
internal class JdkReader(
  given: Path, private val listed: List<String>, private val limits: IndexLimits = IndexLimits(),
  /** For a test: runs when the root was opened, before anything of it is read. */
  private val afterOpen: (() -> Unit)? = null,
  /** What the root was when it was attached; null for whatever folder is at its path. Another folder there is then not read, nor the same one reached through a link put above it. */
  private val expected: j3.code.RootIdentity? = null,
) : RootReader {
  private val root: Path = given.toAbsolutePath().normalize()

  private fun safe(relative: String): Boolean =
    relative.isNotEmpty() && relative.length <= 4_096 && '\u0000' !in relative && relative.split('/').none { it.isEmpty() || it == "." || it == ".." }

  /** [use] with the folder [folder] of the root held open, reached step by step; null when it is not reached so. */
  private fun <T> held(folder: String, use: (SecureDirectoryStream<Path>) -> T?): T? {
    if (Files.isSymbolicLink(root)) return null
    var open: DirectoryStream<Path> = Files.newDirectoryStream(root)
    try {
      var at = open as? SecureDirectoryStream<Path> ?: return null
      // The folder that was opened is the folder its name leads to, no link followed: a link put in the root's place
      // in the moment before the opening is not read through. Asked again after the reading, below.
      val key = at.getFileAttributeView(BasicFileAttributeView::class.java).readAttributes().fileKey() ?: return null
      if (!isRoot(key)) return null
      afterOpen?.invoke()
      rootKey.set(key)
      if (folder.isNotEmpty()) for (part in folder.split('/')) {
        val next = at.newDirectoryStream(root.fileSystem.getPath(part), LinkOption.NOFOLLOW_LINKS)
        open.close()
        open = next
        at = next as? SecureDirectoryStream<Path> ?: return null
      }
      return use(at)
    }
    finally {
      try { open.close() } catch (_: IOException) {}
    }
  }

  private val rootKey = ThreadLocal<Any?>()

  private fun isRoot(key: Any?): Boolean = try {
    Files.readAttributes(root, java.nio.file.attribute.BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS).let { it.isDirectory && it.fileKey() == key } &&
    (expected == null || (key == expected.key && root.toRealPath().toString() == expected.real))
  }
  catch (_: IOException) { false }

  /** [read] is given only when the root is still the folder that was opened for it. */
  private fun <T> stillRoot(read: T?): T? = if (read != null && isRoot(rootKey.get())) read else null

  override fun read(relative: String): String? = try {
    if (!safe(relative)) null
    else stillRoot(held(relative.substringBeforeLast('/', "")) { folder ->
      val name = root.fileSystem.getPath(relative.substringAfterLast('/'))
      val attributes = folder.getFileAttributeView(name, BasicFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS).readAttributes()
      if (!attributes.isRegularFile || attributes.size() > limits.maxFileBytes) null
      else {
        // Never more than the cap, however the file grows meanwhile; the file is opened as itself, not as a link.
        val cap = minOf(limits.maxFileBytes + 1, Int.MAX_VALUE - 16L).toInt()
        val bytes = Channels.newInputStream(folder.newByteChannel(name, setOf(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS))).use { it.readNBytes(cap) }
        if (bytes.size > limits.maxFileBytes) null else String(bytes, Charsets.UTF_8)
      }
    })
  }
  catch (_: IOException) { null }
  catch (_: RuntimeException) { null }

  override fun list(folder: String): List<String> = try {
    if (folder.isNotEmpty() && !safe(folder)) emptyList()
    else stillRoot(held(folder) { open -> open.asSequence().map { it.fileName.toString() }.take(LIST_MAX).toList().sorted() }).orEmpty()
  }
  catch (_: IOException) { emptyList() }
  catch (_: RuntimeException) { emptyList() }

  override fun find(fileName: String): List<String> = listed.filter { it.substringAfterLast('/') == fileName }

  private companion object {
    const val LIST_MAX = 10_000
  }
}
