package j3.checkpoints

import com.intellij.platform.core.nio.fs.MultiRoutingFileSystemProvider
import java.net.URI
import java.nio.file.FileSystem
import java.nio.file.FileSystems

/**
 * The file system of the JDK itself. The running app puts a file system of its own in front of it, and a folder
 * opened through that one is not a [java.nio.file.SecureDirectoryStream]: a restore needs one. Tests run without it.
 */
internal fun jdkFileSystem(default: FileSystem = FileSystems.getDefault()): FileSystem =
  (default.provider() as? MultiRoutingFileSystemProvider)?.myLocalProvider?.getFileSystem(URI.create("file:///")) ?: default
