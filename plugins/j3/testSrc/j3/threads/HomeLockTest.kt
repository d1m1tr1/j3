package j3.threads

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class HomeLockTest {
  @Test
  fun `a second lock on a home is refused while the first is held, and given after it is closed`(@TempDir home: Path) {
    val first = HomeLock.take(home)
    assertNotNull(first)
    assertTrue(Files.exists(home.resolve("run").resolve("home.lock")))
    assertNull(HomeLock.take(home), "the first lock is still held")
    first!!.close()
    val again = HomeLock.take(home)
    assertNotNull(again, "the lock is free after the first is closed")
    again!!.close()
  }

  @Test
  fun `another home is not held by the first`(@TempDir one: Path, @TempDir two: Path) {
    HomeLock.take(one)!!.use { HomeLock.take(two).also { other -> assertNotNull(other) }!!.close() }
  }

  @Test
  fun `the message names the home`() {
    assertEquals("Another j3 is open on /h. Close it, then start j3 again.", homeInUseMessage(Path.of("/h")))
  }

  @Test
  fun `an owner takes the home once, refuses with one report when it is held, and frees it on close`(@TempDir home: Path) {
    val reports = mutableListOf<Path>()
    val holder = HomeOwner({ home }) { reports.add(it) }
    holder.ensureOwned()
    holder.ensureOwned()
    val other = HomeOwner({ home }) { reports.add(it) }
    assertThrows(HomeInUseException::class.java) { other.ensureOwned() }
    assertThrows(HomeInUseException::class.java) { other.ensureOwned() }
    assertEquals(listOf(home), reports, "the refusal is reported once")
    holder.close()
    other.ensureOwned()
    other.close()
  }

  @Test
  fun `a lock held by another process refuses this one`(@TempDir home: Path) {
    val java = Path.of(System.getProperty("java.home"), "bin", "java").toString()
    val source = home.resolveSibling("Hold${System.nanoTime()}.java")
    Files.writeString(source, """
      import java.nio.channels.FileChannel;
      import java.nio.file.*;
      public class ${source.fileName.toString().removeSuffix(".java")} {
        public static void main(String[] a) throws Exception {
          Path f = Files.createDirectories(Path.of(a[0], "run")).resolve("home.lock");
          FileChannel c = FileChannel.open(f, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
          c.tryLock();
          System.out.println("held");
          System.in.read();
        }
      }
    """.trimIndent())
    val child = ProcessBuilder(java, source.toString(), home.toString()).redirectErrorStream(true).start()
    try {
      assertEquals("held", child.inputStream.bufferedReader().readLine())
      assertNull(HomeLock.take(home), "the child process holds the home")
    }
    finally {
      child.outputStream.close()
      child.waitFor()
      Files.deleteIfExists(source)
    }
    HomeLock.take(home)!!.close()
  }
}
