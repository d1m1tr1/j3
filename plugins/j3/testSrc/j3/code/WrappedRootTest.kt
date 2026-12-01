package j3.code

import j3.code.ui.boardLook
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.URI
import java.nio.channels.SeekableByteChannel
import java.nio.file.AccessMode
import java.nio.file.CopyOption
import java.nio.file.DirectoryStream
import java.nio.file.FileStore
import java.nio.file.FileSystem
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.OpenOption
import java.nio.file.Path
import java.nio.file.PathMatcher
import java.nio.file.SecureDirectoryStream
import java.nio.file.WatchService
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileAttribute
import java.nio.file.attribute.FileAttributeView
import java.nio.file.attribute.UserPrincipalLookupService
import java.nio.file.spi.FileSystemProvider

/**
 * A file system put around the JDK's own, as an app may install one as its default: its paths are its own, and a
 * folder it opens is a plain stream, not one that opens its children step by step.
 */
class WrappingFileSystem(private val inner: FileSystem, private val routed: Map<String, FileSystem> = emptyMap()) : FileSystem() {
  private val provider = WrappingProvider(this)

  /** How such a file system is asked for the one it stands around. */
  fun getDelegate(): FileSystem = inner

  /** And for the one a path is sent to: some paths go to another file system altogether. */
  fun getDelegate(path: String): FileSystem = routed.entries.firstOrNull { path == it.key || path.startsWith(it.key + "/") }?.value ?: inner

  fun wrap(path: Path): Path = WrappedPath(path, this)
  override fun provider(): FileSystemProvider = provider
  override fun close() = Unit
  override fun isOpen(): Boolean = true
  override fun isReadOnly(): Boolean = false
  override fun getSeparator(): String = inner.separator
  override fun getRootDirectories(): Iterable<Path> = inner.rootDirectories.map { wrap(it) }
  override fun getFileStores(): Iterable<FileStore> = inner.fileStores
  override fun supportedFileAttributeViews(): Set<String> = inner.supportedFileAttributeViews()
  override fun getPath(first: String, vararg more: String): Path = wrap(inner.getPath(first, *more))
  override fun getPathMatcher(syntaxAndPattern: String): PathMatcher = inner.getPathMatcher(syntaxAndPattern)
  override fun getUserPrincipalLookupService(): UserPrincipalLookupService = inner.userPrincipalLookupService
  override fun newWatchService(): WatchService = inner.newWatchService()
}

class WrappedPath(val inner: Path, private val system: WrappingFileSystem, private val said: String? = null) : Path by inner {
  override fun getFileSystem(): FileSystem = system
  override fun toAbsolutePath(): Path = if (said != null) this else system.wrap(inner.toAbsolutePath())
  override fun normalize(): Path = if (said != null) this else system.wrap(inner.normalize())
  override fun getFileName(): Path? = inner.fileName?.let { system.wrap(it) }
  override fun getParent(): Path? = inner.parent?.let { system.wrap(it) }
  override fun resolve(other: String): Path = system.wrap(inner.resolve(other))
  override fun resolve(other: Path): Path = system.wrap(inner.resolve(unwrapped(other)))
  override fun relativize(other: Path): Path = system.wrap(inner.relativize(unwrapped(other)))
  override fun toRealPath(vararg options: LinkOption): Path = system.wrap(inner.toRealPath(*options))
  override fun equals(other: Any?): Boolean = other is WrappedPath && other.inner == inner
  override fun hashCode(): Int = inner.hashCode()
  override fun toString(): String = said ?: inner.toString()
}

private fun unwrapped(path: Path): Path = (path as? WrappedPath)?.inner ?: path

private class WrappingProvider(private val system: WrappingFileSystem) : FileSystemProvider() {
  private fun own(path: Path): FileSystemProvider = unwrapped(path).fileSystem.provider()
  override fun getScheme(): String = "wrapped"
  override fun newFileSystem(uri: URI, env: MutableMap<String, *>): FileSystem = system
  override fun getFileSystem(uri: URI): FileSystem = system
  override fun getPath(uri: URI): Path = throw UnsupportedOperationException()
  override fun newByteChannel(path: Path, options: MutableSet<out OpenOption>, vararg attrs: FileAttribute<*>): SeekableByteChannel = own(path).newByteChannel(unwrapped(path), options, *attrs)

  /** A plain stream of this file system's own paths: no [SecureDirectoryStream]. */
  override fun newDirectoryStream(dir: Path, filter: DirectoryStream.Filter<in Path>): DirectoryStream<Path> {
    val opened = own(dir).newDirectoryStream(unwrapped(dir)) { true }
    return object : DirectoryStream<Path> {
      override fun iterator(): MutableIterator<Path> = opened.map { system.wrap(it) }.toMutableList().iterator()
      override fun close() = opened.close()
    }
  }

  override fun createDirectory(dir: Path, vararg attrs: FileAttribute<*>) = own(dir).createDirectory(unwrapped(dir), *attrs)
  override fun delete(path: Path) = own(path).delete(unwrapped(path))
  override fun copy(source: Path, target: Path, vararg options: CopyOption) = own(source).copy(unwrapped(source), unwrapped(target), *options)
  override fun move(source: Path, target: Path, vararg options: CopyOption) = own(source).move(unwrapped(source), unwrapped(target), *options)
  override fun isSameFile(path: Path, path2: Path): Boolean = own(path).isSameFile(unwrapped(path), unwrapped(path2))
  override fun isHidden(path: Path): Boolean = own(path).isHidden(unwrapped(path))
  override fun getFileStore(path: Path): FileStore = own(path).getFileStore(unwrapped(path))
  override fun checkAccess(path: Path, vararg modes: AccessMode) = own(path).checkAccess(unwrapped(path), *modes)
  override fun <V : FileAttributeView> getFileAttributeView(path: Path, type: Class<V>, vararg options: LinkOption): V? = own(path).getFileAttributeView(unwrapped(path), type, *options)
  override fun <A : BasicFileAttributes> readAttributes(path: Path, type: Class<A>, vararg options: LinkOption): A = own(path).readAttributes(unwrapped(path), type, *options)
  override fun readAttributes(path: Path, attributes: String, vararg options: LinkOption): MutableMap<String, Any> = own(path).readAttributes(unwrapped(path), attributes, *options)
  override fun setAttribute(path: Path, attribute: String, value: Any, vararg options: LinkOption) = own(path).setAttribute(unwrapped(path), attribute, value, *options)
  override fun readSymbolicLink(link: Path): Path = system.wrap(own(link).readSymbolicLink(unwrapped(link)))
}

class WrappedRootTest {
  @Test
  fun `a root of a file system put around the JDK's own is still read, through folders opened step by step`(@TempDir temp: Path) {
    Files.createDirectories(temp.resolve("a/b"))
    Files.writeString(temp.resolve("a/b/c.go"), "def C\n")
    Files.writeString(temp.resolve("top.go"), "def Top\n")
    val wrapping = WrappingFileSystem(temp.fileSystem)
    val root = wrapping.wrap(temp)
    // What the app's default file system does to a reader that keeps its paths: no folder it opens can be walked step by step.
    Files.newDirectoryStream(root).use { assertFalse(it is SecureDirectoryStream<*>, "the wrapping file system gives plain streams") }
    assertTrue(Files.isDirectory(root) && Files.isRegularFile(root.resolve("a/b/c.go")), "the wrapper itself works")

    val reader = DiskReader(root, listOf("a/b/c.go", "top.go"))
    assertEquals("def C\n", reader.read("a/b/c.go"))
    assertEquals("def Top\n", reader.read("top.go"))
    assertEquals(listOf("a", "top.go"), reader.list(""))
    assertEquals(listOf("c.go"), reader.list("a/b"))
    assertNull(reader.read("a/b/none.go"))
    assertNull(DiskReader(root, emptyList(), stepwise = false).read("top.go"), "without folders opened step by step nothing is read, as before")
    // The listing and the reader of the service's own files, given the root as the app's file system writes it.
    assertEquals(listOf("a/b/c.go", "top.go"), listDisk(root).files.map { it.relative })
    assertEquals("def C\n", DiskFiles.reader(root.toString(), listOf("a/b/c.go"), IndexLimits()).read("a/b/c.go"))
  }

  @Test
  fun `the JDK's own file system is found behind one or more put around it, and nothing is made up where there is none`(@TempDir temp: Path) {
    val own = FileSystems.getDefault()
    assertSame(own, ownFileSystem(own))
    assertSame(own, ownFileSystem(WrappingFileSystem(own)))
    assertSame(own, ownFileSystem(WrappingFileSystem(WrappingFileSystem(WrappingFileSystem(own)))))
    assertTrue(own.provider().javaClass.name.startsWith("sun.nio.fs."), "the test runs on the JDK's own file system")
    Files.createDirectories(temp.resolve("y/z"))
    val path = ownPath(WrappingFileSystem(own).getPath("$temp/x/../y/z"))
    assertSame(own, path.fileSystem)
    assertEquals(temp.resolve("y/z").toString(), path.toString())
    val none = ownPath(WrappingFileSystem(own).getPath("$temp/none"))
    assertFalse(none.fileSystem === own, "a folder that is not there is left as it was given: nothing of it is read")
  }

  @Test
  fun `no product's font is named, the crop of a usage's text has a name, and no line promises a search that is not there`() {
    assertEquals(java.awt.Font.MONOSPACED, boardLook().code().family)
    assertEquals(200, USAGE_TEXT_MAX)
    assertEquals("This file is over 1 MB and is not indexed: names here are not followed.", fileNotIndexedLine(Skip.TOO_LARGE))
    assertEquals("This file cannot be read and is not indexed: names here are not followed.", FILE_UNREADABLE_LINE)
    assertEquals("Names in the rest are not followed.", CAP_NOTICE_BODY)
    for (skip in Skip.entries) assertFalse(fileNotIndexedLine(skip).orEmpty().contains("text"), "$skip")
  }

  @Test
  fun `Codex on 8ef48e0 - a root of another file system, or one sent elsewhere, is never taken for a folder of this machine`(@TempDir temp: Path) {
    Files.createDirectories(temp.resolve("project"))
    Files.writeString(temp.resolve("project/a.go"), "the machine's own file\n")
    FileSystems.newFileSystem(temp.resolve("other.zip"), mapOf("create" to "true")).use { zip ->
      val inZip = zip.getPath(temp.resolve("project").toString())
      Files.createDirectories(inZip)
      Files.writeString(inZip.resolve("a.go"), "the archive's file\n")
      assertSame(zip, ownPath(inZip).fileSystem, "an archive's path stays the archive's")
      assertNull(DiskReader(inZip, listOf("a.go")).read("a.go"), "and where folders cannot be opened step by step nothing is read, never the machine's file of that name")
      // A wrapper that sends this folder to the archive: the machine's folder of the same name is not what is meant.
      val routing = WrappingFileSystem(temp.fileSystem, mapOf(temp.resolve("project").toString() to zip))
      val sent = routing.wrap(temp.resolve("project"))
      assertFalse(ownPath(sent).fileSystem === temp.fileSystem && ownPath(sent).toString() == temp.resolve("project").toString())
      assertNull(DiskReader(sent, listOf("a.go")).read("a.go"))
      // What is not sent elsewhere is still read.
      Files.createDirectories(temp.resolve("plain"))
      Files.writeString(temp.resolve("plain/b.go"), "plain\n")
      assertEquals("plain\n", DiskReader(routing.wrap(temp.resolve("plain")), listOf("b.go")).read("b.go"))
    }
    // A wrapper whose path names another folder than its text does (a name the text cannot say): the folder is not guessed.
    Files.createDirectories(temp.resolve("said"))
    Files.writeString(temp.resolve("said/c.go"), "the folder the text names\n")
    Files.createDirectories(temp.resolve("meant"))
    val wrapping = WrappingFileSystem(temp.fileSystem)
    val odd = WrappedPath(temp.resolve("meant"), wrapping, said = temp.resolve("said").toString())
    assertNull(DiskReader(odd, listOf("c.go")).read("c.go"))
  }
}
