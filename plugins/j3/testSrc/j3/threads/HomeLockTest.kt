package j3.threads

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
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
}
