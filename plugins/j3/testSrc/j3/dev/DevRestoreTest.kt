package j3.dev

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class DevRestoreTest {
  @Test
  fun `the first earlier value of a key is kept, and a value that was not set is told apart from one that was`() {
    val one = withPrior(emptyList(), "changes.grouped", null)
    assertEquals(one, withPrior(one, "changes.grouped", "true"))
    val two = withPrior(one, "threads.unread", "false")
    assertEquals(listOf(Prior("changes.grouped", null), Prior("threads.unread", "false")), priorsOf(two))
  }

  @Test
  fun `a line that is no record is left out, and a value may hold an equals sign`() {
    assertEquals(listOf(Prior("a", "x=y")), priorsOf(listOf("junk", "=set:z", "b=other", "a=set:x=y")))
  }
}
