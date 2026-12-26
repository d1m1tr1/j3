package j3.disk

import j3.agents.ON_WINDOWS
import java.io.IOException
import java.nio.channels.SeekableByteChannel
import java.nio.file.DirectoryStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime

// What j3 asks a disk so that it can tell one file from another and work in a folder it holds open. On macOS and Linux
// each is the call of the JDK that it names. On Windows the JDK has none of them, and j3 asks the system itself.

/**
 * Lists the folder [path] and holds it open. The stream is a [java.nio.file.SecureDirectoryStream] on Windows, and on
 * macOS and Linux when [path] is of the JDK's own file system ([j3.checkpoints.jdkFileSystem]).
 */
internal fun openFolder(path: Path): DirectoryStream<Path> = if (ON_WINDOWS) WindowsFolder.open(CoreDisk.get(), path) else Files.newDirectoryStream(path)

/**
 * What lies at [path], with a [BasicFileAttributes.fileKey] on every system. All of it is of one file, seen in one look.
 * A junction of Windows counts as a link.
 */
internal fun attributesOf(path: Path, vararg options: LinkOption): BasicFileAttributes =
  if (ON_WINDOWS) factsOf(path, options) else Files.readAttributes(path, BasicFileAttributes::class.java, *options)

/** What tells the file or folder at [path] from every other one; null when the disk does not say. */
internal fun fileKeyOf(path: Path, vararg options: LinkOption): Any? = attributesOf(path, *options).fileKey()

/** What tells the open file [channel] from every other one; null for a channel that cannot say, which is each one of the JDK. */
internal fun fileKeyOf(channel: SeekableByteChannel): Any? = (channel as? WindowsChannel)?.attributes()?.fileKey()

/**
 * Whether [path] itself is a link, or a junction of Windows. An entry that Windows does not let j3 look at counts as
 * one: a caller that follows no link goes no further then.
 */
internal fun isLink(path: Path): Boolean =
  if (!ON_WINDOWS) Files.isSymbolicLink(path)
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
  if (!ON_WINDOWS) Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)
  else try {
    factsOf(path, arrayOf(LinkOption.NOFOLLOW_LINKS)).isDirectory
  }
  catch (_: IOException) {
    false
  }

/** How many names the file at [path] has; null when the disk does not say. */
internal fun linksOf(path: Path, vararg options: LinkOption): Int? =
  if (ON_WINDOWS) factsOf(path, options).links else Files.getAttribute(path, "unix:nlink", *options) as? Int

/** When the file at [path] last changed in any way, its name and its rights with it; null when the disk does not say. No program sets this time. */
internal fun changedAt(path: Path, vararg options: LinkOption): FileTime? =
  if (ON_WINDOWS) windowsTime(factsOf(path, options).changed) else Files.getAttribute(path, "unix:ctime", *options) as? FileTime

private fun factsOf(path: Path, options: Array<out LinkOption>): WindowsFacts = factsOf(CoreDisk.get(), path, follow = LinkOption.NOFOLLOW_LINKS !in options)

/** The facts of [path] on [disk]. */
@Throws(IOException::class)
internal fun factsOf(disk: WindowsDisk, path: Path, follow: Boolean): WindowsFacts {
  val opened = openPath(disk, path, 0, Wanted.ANYTHING, follow)
  disk.close(opened.handle)
  return opened.facts
}
