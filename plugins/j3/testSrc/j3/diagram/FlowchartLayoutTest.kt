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

  private val sample = "A[Paste] --> B{Has pictures?}\nB -->|yes| C[Attach pictures]\nB -->|no| D(Has text?)\nC --> E[Insert text]\nD -->|yes| E"
  private fun chart(body: String) = (readFlowchart("flowchart TD\n$body") as Read.Ok).value
  private val running = Stop { false }

  @Test
  fun ranksAndCycles() {
    fun ranks(body: String) = rankNodes(chart(body), running)
    val board = ranks(sample)
    assertEquals(listOf(0, 1, 2, 2, 3), board.rank.toList())
    assertTrue(board.turned.none { it })
    val cycle = ranks("A --> B --> C --> A")
    assertEquals(listOf(false, false, true), cycle.turned.toList())
    assertEquals(listOf(0, 1, 2, 1), cycle.rank.toList())
    assertEquals(listOf(0), ranks("A --> A").rank.toList())
    assertEquals(listOf(0, 0), ranks("A; B").rank.toList())
    val skip = ranks("A --> B --> C; A --> C")
    assertEquals(listOf(0, 3, 2), skip.points.last().toList())
    assertEquals(1, skip.rank[3])
    assertEquals(3, skip.seq[3])
    assertEquals(listOf(0, 1, 0), ranks("A --> G\nsubgraph G\nsubgraph H\nB\nend\nC\nend").rank.toList())
  }

  @Test
  fun boundedLayout() {
    val chain = (0..399).joinToString(" --> ") { "A$it" }
    val fan = (1..399).joinToString("\n") { "A0 --> A$it" }
    org.junit.jupiter.api.assertThrows<Stopped> { rankNodes(chart("$chain\n$fan"), running) }
    org.junit.jupiter.api.assertThrows<Stopped> { rankNodes(chart(sample), Stop { true }) }
  }
}
