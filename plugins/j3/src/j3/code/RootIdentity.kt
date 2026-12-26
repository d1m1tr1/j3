package j3.code

import j3.form
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

/**
 * What a root was when it was attached: its real path then ([real]), and what the system knows the folder by
 * ([key], its device and number). A folder at the same path that is another folder, or the same folder reached
 * through an ancestor that was replaced by a link, is not this root any more.
 */
data class RootIdentity(val real: String, val key: Any)

/** What the folder [given] is now, looked at without following a link at its own name; null for a link, for what is no folder, and where the system gives no key. Asks the disk. */
fun rootIdentity(given: Path): RootIdentity? = try {
  val root = ownPath(given)
  val attributes = Files.readAttributes(root, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
  val key = attributes.fileKey()
  if (!attributes.isDirectory || attributes.isSymbolicLink || key == null) null else RootIdentity(root.toRealPath().form(), key)
}
catch (_: IOException) {
  null
}
catch (_: RuntimeException) {
  null
}

/** Whether [given] is still the folder that [was] says. Asks the disk. */
fun sameRoot(given: Path, was: RootIdentity?): Boolean = was != null && rootIdentity(given) == was

/** What the status line says of a root that is no longer the folder that was attached: `shop moved; reattach the project`. */
fun rootMovedLine(root: String): String = "${root.trimEnd('/').substringAfterLast('/').ifEmpty { root }} moved; reattach the project"

/**
 * [inner] for roots that must stay the folders they were when they were attached ([identity], null for a root
 * nobody recorded): a root that is another folder now is neither listed nor read, and [moved] is told. The reader
 * compares the folder it has opened, not only its path, with what was recorded.
 */
class KeptRootFiles(
  private val identity: (String) -> RootIdentity?, private val inner: RootFiles, private val moved: (String) -> Unit = {},
  /** Told of a root that was found to be the folder that was attached: one that was put back is read again. */
  private val found: (String) -> Unit = {},
) : RootFiles {
  /** Whether [root] is the folder that was attached; when it is not, [moved] is told (not of a root nobody recorded). */
  private fun same(root: String, was: RootIdentity?): Boolean {
    if (was == null) return false
    val same = sameRoot(Path.of(root), was)
    if (same) found(root) else moved(root)
    return same
  }

  // What was not looked at is not said to be gone: the listing of another folder is no listing, and not a complete one.
  override fun list(root: String): RootListing {
    val was = identity(root)
    val none = RootListing(emptyList(), complete = false)
    if (!same(root, was)) return none
    val listing = inner.list(root)
    return if (same(root, was)) listing else none
  }

  /** The root is held to what was recorded of it here, whatever the caller says it was. */
  override fun reader(root: String, listed: List<String>, limits: IndexLimits, identity: RootIdentity): RootReader = reader(root, listed, limits)

  override fun reader(root: String, listed: List<String>, limits: IndexLimits): RootReader {
    val was = identity(root) ?: return NoReader
    val reader = inner.reader(root, listed, limits, was)
    return object : RootReader {
      override fun read(relative: String): String? = if (same(root, was)) reader.read(relative) else null
      override fun list(folder: String): List<String> = if (same(root, was)) reader.list(folder) else emptyList()
      override fun find(fileName: String): List<String> = reader.find(fileName)
    }
  }
}
