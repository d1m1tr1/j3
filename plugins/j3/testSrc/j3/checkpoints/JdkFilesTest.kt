package j3.checkpoints

import com.intellij.platform.core.nio.fs.MultiRoutingFileSystemProvider
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream

class JdkFilesTest {
  @Test
  fun `the file system of the app gives no folder that can be held open, the one behind it does`(@TempDir folder: Path) {
    val ofTheApp = MultiRoutingFileSystemProvider(FileSystems.getDefault().provider()).theOnlyFileSystem
    assertFalse(Files.newDirectoryStream(ofTheApp.getPath(folder.toString())).use { it is SecureDirectoryStream<*> })
    val plain = jdkFileSystem(ofTheApp)
    assertTrue(Files.newDirectoryStream(plain.getPath(folder.toString())).use { it is SecureDirectoryStream<*> })
    // A name made there is one the opened folder takes.
    Files.newDirectoryStream(plain.getPath(folder.toString())).use { (it as SecureDirectoryStream<Path>).newByteChannel(plain.getPath("made"), setOf(java.nio.file.StandardOpenOption.CREATE_NEW, java.nio.file.StandardOpenOption.WRITE)).close() }
    assertTrue(Files.exists(folder.resolve("made")))
  }

  @Test
  fun `without the app's file system the default one is used`() {
    assertSame(FileSystems.getDefault(), jdkFileSystem())
  }
}
