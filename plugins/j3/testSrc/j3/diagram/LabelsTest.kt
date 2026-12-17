package j3.diagram

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LabelsTest {
  private val measure = Measure { text, _ -> text.length * 7f }

  @Test
  fun `a label loses its quotes, breaks at br, and has no control characters`() {
    assertEquals("a b", labelText("\"a b\""))
    assertEquals("a b", labelText("  a b  "))
    assertEquals("a\nb", labelText("a<BR/>b"))
    assertEquals("a\nb\nc\nd", labelText("a<br>b<br />c<Br  />d"))
    assertEquals("<b>x</b>", labelText("<b>x</b>"))
    assertEquals("a b", labelText("a\tb"))
    assertEquals("a  b", labelText("a\u0001\u0002b").replace("\u0000", ""))
    assertEquals("<br", labelText("<br"))
    assertEquals("<brx>", labelText("<brx>"))
    assertEquals("\"", labelText("\""))
    assertEquals("", labelText("\"\""))
  }

  @Test
  fun `wrap fills lines up to the width, and many spaces count as one`() {
    val text = (1..40).joinToString(" ") { "abcde" }
    val lines = wrap(text, 13, measure)
    assertTrue(lines.size > 1)
    assertTrue(lines.all { measure.width(it, 13) <= 220f }, lines.toString())
    assertEquals(text, lines.joinToString(" "))
    assertEquals(listOf("a b"), wrap("a   b", 13, measure))
    assertEquals(listOf(""), wrap("", 13, measure))
    assertEquals(listOf("one", "two"), wrap("one\ntwo", 13, measure))
    assertEquals(listOf("one", "", "two"), wrap("one\n\ntwo", 13, measure))
  }

  @Test
  fun `a word wider than the line is cut with an ellipsis and the rest is dropped`() {
    val lines = wrap("x".repeat(100), 13, measure)
    assertEquals(1, lines.size)
    assertTrue(lines[0].endsWith("…"))
    assertTrue(measure.width(lines[0], 13) <= 220f)
    assertEquals(31, lines[0].length)
    assertEquals(listOf("ab", "x".repeat(30) + "…", "cd"), wrap("ab ${"x".repeat(100)} cd", 13, measure))
  }

  @Test
  fun `a cut never splits a character of two UTF-16 units`() {
    val word = "a".repeat(29) + "\uD83D\uDE00" + "x".repeat(100)
    val line = wrap(word, 13, measure).single()
    assertEquals("a".repeat(29) + "…", line)
    val mistake = Mistake(null, "y".repeat(118) + "\uD83D\uDE00" + "z".repeat(10)).text
    assertEquals("y".repeat(118) + "…", mistake)
    assertEquals("ab", takeWhole("ab\uD83D\uDE00", 3))
    assertEquals("ab\uD83D\uDE00", takeWhole("ab\uD83D\uDE00", 4))
  }

  @Test
  fun `a mistake has its line, and is cut at 120 characters`() {
    assertEquals("Line 2: the shape that begins with { has no end.", Mistake(2, "the shape that begins with { has no end.").text)
    assertEquals(OVER_SIZE, Mistake(null, OVER_SIZE).text)
    val long = Mistake(null, "y".repeat(200)).text
    assertEquals(120, long.length)
    assertTrue(long.endsWith("…"))
    assertEquals(120, Mistake(null, "y".repeat(120)).text.length)
    assertTrue(!Mistake(null, "y".repeat(120)).text.endsWith("…"))
  }

  @Test
  fun `a stop that is true throws Stopped`() {
    assertThrows(Stopped::class.java) { Stop { true }.check() }
    Stop { false }.check()
  }

  @Test
  fun `the limits are the spec's`() {
    assertEquals(65_536, TEXT_MAX)
    assertEquals(400, NODES_MAX)
    assertEquals(800, EDGES_MAX)
    assertEquals(16, DEPTH_MAX)
    assertEquals(2_000, LABEL_MAX)
    assertEquals(3, MISTAKES_SHOWN)
  }
}
