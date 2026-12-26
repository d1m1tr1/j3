package j3.ui.panel

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** How the end of the agent's own program is known (#30), whatever happens to its tab. */
class OwnProcessTest {
  private val said = java.util.Collections.synchronizedList(ArrayList<Int?>())
  private val first = CompletableFuture<Unit>()
  private fun own() = OwnProcess { exit -> said += exit; first.complete(Unit) }
  private fun shell(words: String): Process = ProcessBuilder("/bin/sh", "-c", words).start()
  private fun awaitEnd() = first.get(5, TimeUnit.SECONDS)

  @Test
  fun `the end of the program is said once, with its exit code`() {
    val own = own()
    own.start { shell("exit 3") }
    awaitEnd()
    own.closed()
    assertEquals(listOf<Int?>(3), said)
  }

  @Test
  fun `a tab that is closed before the start has no program, and none starts later`() {
    val own = own()
    own.closed()
    own.closed()
    assertEquals(listOf<Int?>(null), said)
    var made = false
    assertThrows(IOException::class.java) { own.start { made = true; shell("exit 3") } }
    assertFalse(made)
    assertEquals(listOf<Int?>(null), said)
  }

  @Test
  fun `a tab that is closed while the program starts or runs - the end is said only when the process is gone`() {
    val own = own()
    val process = own.start {
      own.closed()
      assertEquals(emptyList<Int?>(), said)
      shell("exec /bin/sleep 60")
    }
    try {
      own.closed()
      // Long after the tab: nothing is said while it runs.
      Thread.sleep(200)
      assertTrue(process.isAlive)
      assertEquals(emptyList<Int?>(), said)
    }
    finally {
      process.destroyForcibly()
    }
    awaitEnd()
    assertEquals(1, said.size)
    assertFalse(process.isAlive)
  }

  @Test
  fun `a start that fails is an end without an exit code`() {
    val own = own()
    assertThrows(IOException::class.java) { own.start { throw IOException("not there") } }
    own.closed()
    assertEquals(listOf<Int?>(null), said)
  }

  @Test
  fun `a Stop while the folder is looked at launches nothing`() {
    var stopped = false
    val own = OwnProcess({ stopped }) { exit -> said += exit; first.complete(Unit) }
    var made = false
    assertThrows(IOException::class.java) { own.start(look = { stopped = true }) { made = true; shell("exit 3") } }
    assertFalse(made)
    assertEquals(listOf<Int?>(null), said)
  }

  @Test
  fun `the window whose program runs is shown, and one with an ended tab only when none runs`() {
    val open = listOf("a", "b", "c")
    assertEquals("b", windowToShow(open, runs = { it == "b" }, hasTab = { it == "a" || it == "b" }))
    assertEquals("a", windowToShow(open, runs = { false }, hasTab = { it == "a" || it == "b" }))
    assertEquals(null, windowToShow(open, runs = { false }, hasTab = { false }))
  }
}
