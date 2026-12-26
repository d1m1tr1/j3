package j3.disk

import j3.agents.ON_WINDOWS
import java.io.IOException
import java.nio.channels.SeekableByteChannel
import java.nio.file.DirectoryStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import kotlin.io.path.deleteRecursively

// What j3 asks a disk so that it can tell one file from another and work in a folder it holds open. On macOS and Linux
// each is the call of the JDK that it names. On Windows the JDK has none of them, and j3 asks the system itself.

/**
 * Whether [path] is asked of Windows itself: it finds a file by the text of its path. A path of an archive, or one that
 * is sent to another system, can have the text of a file of this machine: the JDK is asked for that one, as on macOS.
 */
private fun onWindows(path: Path): Boolean = ON_WINDOWS && j3.code.ownFileSystem(path.fileSystem, path.toString()) != null

/**
 * Lists the folder [path] and holds it open. The stream is a [java.nio.file.SecureDirectoryStream] on Windows, and on
 * macOS and Linux when [path] is of the JDK's own file system ([j3.checkpoints.jdkFileSystem]).
 */
internal fun openFolder(path: Path): DirectoryStream<Path> = if (onWindows(path)) WindowsFolder.open(CoreDisk.get(), path) else Files.newDirectoryStream(path)

/**
 * What lies at [path], with a [BasicFileAttributes.fileKey] on every system. All of it is of one file, seen in one look.
 * A junction of Windows counts as a link.
 */
internal fun attributesOf(path: Path, vararg options: LinkOption): BasicFileAttributes =
  if (onWindows(path)) factsOf(path, options) else Files.readAttributes(path, BasicFileAttributes::class.java, *options)

/** What tells the file or folder at [path] from every other one; null when the disk does not say. */
internal fun fileKeyOf(path: Path, vararg options: LinkOption): Any? = attributesOf(path, *options).fileKey()

/** What tells the open file [channel] from every other one; null for a channel that cannot say, which is each one of the JDK. */
internal fun fileKeyOf(channel: SeekableByteChannel): Any? = (channel as? WindowsChannel)?.attributes()?.fileKey()

/**
 * Whether [path] itself is a link, or a junction of Windows. An entry that Windows does not let j3 look at counts as
 * one: a caller that follows no link goes no further then.
 */
internal fun isLink(path: Path): Boolean =
  if (!onWindows(path)) Files.isSymbolicLink(path)
  else try {
    factsOf(path, arrayOf(LinkOption.NOFOLLOW_LINKS)).isLink
  }
  catch (_: java.nio.file.NoSuchFileException) {
    false
  }
  catch (_: IOException) {
    true
  }

/** Whether a folder lies at [path] itself: not a link to one, and not a junction of Windows. False when it cannot be looked at. */
internal fun isRealFolder(path: Path): Boolean =
  if (!onWindows(path)) Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)
  else try {
    factsOf(path, arrayOf(LinkOption.NOFOLLOW_LINKS)).isDirectory
  }
  catch (_: IOException) {
    false
  }

/**
 * Deletes [folder] and what is in it; no failure when nothing is there. A link is deleted as the link it is, and so is
 * a junction of Windows, which the JDK takes for a folder and would enter. What can be deleted is, also when something
 * cannot: then an [IOException] has the failures.
 */
@OptIn(kotlin.io.path.ExperimentalPathApi::class)
internal fun deleteWhole(folder: Path) {
  if (!onWindows(folder)) return folder.deleteRecursively()
  val whole = folder.toAbsolutePath()
  val parent = whole.parent ?: throw java.nio.file.FileSystemException("$folder", null, "a disk is not deleted")
  val held: SecureDirectoryStream<Path> = try { WindowsFolder.open(CoreDisk.get(), parent) } catch (_: java.nio.file.NoSuchFileException) { return }
  held.use { deleteIn(it, whole.fileName) }
}

/** Deletes the entry [name] of the open folder [parent], as [deleteWhole] does. Each folder is held open while it is emptied: what takes its place meanwhile is not entered. */
internal fun deleteIn(parent: SecureDirectoryStream<Path>, name: Path) {
  val failures = ArrayList<IOException>()
  fun delete(from: SecureDirectoryStream<Path>, name: Path) {
    try {
      val facts = from.getFileAttributeView(name, BasicFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS).readAttributes()
      if (!facts.isDirectory) return from.deleteFile(name)
      from.newDirectoryStream(name, LinkOption.NOFOLLOW_LINKS).use { inside -> for (each in inside.toList()) delete(inside, each.fileName) }
      from.deleteDirectory(name)
    }
    catch (_: java.nio.file.NoSuchFileException) {
      // Gone already.
    }
    catch (e: java.nio.file.DirectoryIteratorException) {
      failures += e.cause!!
    }
    catch (e: IOException) {
      failures += e
    }
  }
  delete(parent, name)
  if (failures.isNotEmpty()) throw java.nio.file.FileSystemException("$name", null, "not all of it was deleted").also { failures.forEach(it::addSuppressed) }
}

/**
 * The place that the link at [path] names. Null for a junction that is no way to another folder but the top of a disk
 * without a letter.
 */
internal fun placeOfLink(path: Path): Path? {
  if (!onWindows(path)) return Files.readSymbolicLink(path)
  val disk = CoreDisk.get()
  val opened = openPath(disk, path, 0, Wanted.ANYTHING, follow = false)
  val text = try { disk.linkText(opened.handle) } finally { disk.close(opened.handle) }
  return if (text.startsWith("Volume{")) null else Path.of(text)
}

/** How many names the file at [path] has; null when the disk does not say. */
internal fun linksOf(path: Path, vararg options: LinkOption): Int? =
  if (onWindows(path)) factsOf(path, options).links else if (ON_WINDOWS) null else Files.getAttribute(path, "unix:nlink", *options) as? Int

/** When the file at [path] last changed in any way, its name and its rights with it; null when the disk does not say. No program sets this time. */
internal fun changedAt(path: Path, vararg options: LinkOption): FileTime? =
  if (onWindows(path)) windowsTime(factsOf(path, options).changed) else if (ON_WINDOWS) null else Files.getAttribute(path, "unix:ctime", *options) as? FileTime

private fun factsOf(path: Path, options: Array<out LinkOption>): WindowsFacts = factsOf(CoreDisk.get(), path, follow = LinkOption.NOFOLLOW_LINKS !in options)

/** The facts of [path] on [disk]. */
@Throws(IOException::class)
internal fun factsOf(disk: WindowsDisk, path: Path, follow: Boolean): WindowsFacts {
  val opened = openPath(disk, path, 0, Wanted.ANYTHING, follow)
  disk.close(opened.handle)
  return opened.facts
}
