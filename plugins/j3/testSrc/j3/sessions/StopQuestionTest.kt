package j3.sessions

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The words of the question before a Stop that also stops subagents (spec of part 39, section 5). */
class StopQuestionTest {
  @Test
  fun `one subagent is named by its task, several are counted, and none is no question`() {
    assertNull(stopQuestion(emptyList()))
    assertEquals("This also stops 1 subagent: Check the parser.", stopQuestion(listOf("Check the parser")))
    assertEquals("This also stops 3 subagents.", stopQuestion(listOf("a", "b", "c")))
  }

  @Test
  fun `a task is one short line, and one with no words is not named`() {
    assertEquals("This also stops 1 subagent: Check the parser.", stopQuestion(listOf("Check the parser.")))
    assertEquals("This also stops 1 subagent.", stopQuestion(listOf("  ")))
    val long = stopQuestion(listOf("word ".repeat(200) + "\nand a second line"))!!
    assertTrue(long.length < 120, long)
    assertEquals(1, long.lines().size)
  }
}
