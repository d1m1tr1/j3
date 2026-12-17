package j3.diagram

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FlowchartLayoutTest {
  private val measure = Measure { text, size -> text.length * if (size == 13) 7f else 6f }

  @Test
  fun sizes() {
    fun size(text: String, shape: Shape = Shape.BOX) = nodeSize(FlowNode("a", shape, text, null), measure).let { it.w to it.h }
    assertEquals(63f to 36f, size("Paste"))
    assertEquals(191f to 58f, size("Has pictures?", Shape.DIAMOND))
    assertEquals(91f to 36f, size("Has text?", Shape.ROUND))
    assertEquals(42f to 42f, size("OK", Shape.CIRCLE))
    assertEquals(54f, size("A\nB", Shape.STADIUM).second)
    assertTrue(size("word ".repeat(60)).first <= 248f)
    assertEquals(26f to 15f, labelSize("yes", measure).let { it.w to it.h })
  }
}
