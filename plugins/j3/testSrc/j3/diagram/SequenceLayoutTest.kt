package j3.diagram

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SequenceLayoutTest {
  private val measure = Measure { text, size -> text.length * if (size == 13) 7f else 6f }
  private fun diagram(body: String) = (readSequence("sequenceDiagram\n$body") as Read.Ok).value

  private val sample = diagram("""
    participant You
    participant j3
    participant Agent
    You->>j3: Send a message
    j3->>+Agent: Prompt
    Agent-->>j3: May I run the tests?
    Note over You,j3: Approval card
    You->>j3: Approve once
    j3->>Agent: Allowed
    deactivate Agent
    Agent-->>You: Answer
  """.trimIndent())

  @Test
  fun `the sample has three equal boxes and equally spaced life lines`() {
    val columns = columns(sample, measure)
    assertEquals(listOf(50f, 210f, 370f), columns.x.toList())
    assertEquals(listOf(100f, 100f, 100f), columns.boxW.toList())
    assertEquals(30f, columns.boxH)
  }

  @Test
  fun `names wrap at the body size and an actor has room for the figure`() {
    val name = "a".repeat(30)
    val columns = columns(diagram("participant A as $name; actor B; participant C as $name word"), measure)
    assertEquals(listOf(238f, 116f, 238f), columns.boxW.toList())
    assertEquals(listOf(119f, 356f, 593f), columns.x.toList())
    assertEquals(listOf(name, "word"), columns.names.last())
    assertEquals(48f, columns.boxH)
    assertEquals(emptyList<Float>(), columns(diagram(""), measure).x.toList())
  }

  private val long = "x".repeat(60)
  private fun positions(body: String) = columns(diagram("participant A; participant B; participant C; $body"), measure).x.toList()

  @Test
  fun `arrows grow the intervening gaps equally in either direction`() {
    assertEquals(listOf(50f, 444f, 604f), positions("A->>B: $long"))
    assertEquals(listOf(50f, 247f, 444f), positions("C->>A: $long"))
    assertEquals(listOf(50f, 458f, 618f), positions("A->>A: $long; C->>C: $long"))
    assertEquals(listOf(50f, 444f, 604f), positions("A->>B: $long; A->>C: $long"))
  }

  @Test
  fun `the widest line includes the message number only on the first line`() {
    assertEquals(listOf(50f, 462f, 622f), positions("autonumber; A->>B: $long<br>hi"))
    assertEquals(listOf(50f, 444f, 604f), positions("autonumber; A->>B: hi<br>$long"))
  }

  @Test
  fun `one or both sides of a note can move neighbours`() {
    assertEquals(listOf(50f, 450f, 610f), positions("Note right of A: $long"))
    assertEquals(listOf(50f, 450f, 610f), positions("Note left of B: $long"))
    assertEquals(listOf(50f, 250f, 450f), positions("Note over B: $long"))
    assertEquals(listOf(50f, 230f, 410f), positions("Note over C,A: $long"))
    assertEquals(listOf(50f, 210f, 370f), positions("Note left of A: $long; Note right of C: $long"))
  }

  private fun rowList(sequence: Sequence) = rows(sequence, columns(sequence, measure), measure)

  @Test
  fun `sample rows follow the board including the note and the explicit deactivation`() {
    val rows = rowList(sample)
    assertEquals(listOf(60f, 90f, 120f, 130f, 192f, 222f, 222f, 252f), rows.map { it.line })
    assertEquals(160f, rows[3].line + rows[3].height - 12)
    assertEquals(40f to 220f, rows[3].left to rows[3].right)
    assertEquals(266f, rows.last().top + rows.last().height + 10)
    val titled = rowList(sample.copy(title = "Start", numbered = true))
    assertEquals(rows.map { it.line + 28 }, titled.map { it.line })
    assertEquals(listOf("1. Send a message"), titled.first().lines)
    assertEquals(listOf("6. Answer"), titled.last().lines)
  }

  @Test
  fun `two lines, a loop, notes and the steps of a frame have room`() {
    val sequence = diagram(
      "activate A; A->>B: one<br>two; A->>A: self; Note left of A: x; Note right of B: y; Note over A: z; alt a; else b; end",
    )
    val rows = rowList(sequence)
    assertEquals(listOf(0f, 47f, 37f, 42f, 42f, 42f, 22f, 22f, 8f), rows.map { it.height })
    assertEquals(rows[0].top, rows[0].line)
    assertEquals(rows[2].top + 10, rows[2].line)
    assertEquals(40f, rows[3].right)
    assertEquals(220f, rows[4].left)
    assertEquals(20f to 80f, rows[5].left to rows[5].right)
    for (row in rows.takeLast(3)) assertEquals(row.top + 4, row.line)
  }

  private fun activationLayout(input: Sequence): Activations {
    val columns = columns(input, measure)
    return bars(input, columns, rows(input, columns, measure))
  }

  @Test
  fun `the sample includes the first and last arrows of an activation`() {
    val active = activationLayout(sample)
    assertEquals(listOf(Bar(2, 0, 90f, 222f)), active.bars)
    assertEquals(365f, active.toX[1])
    assertEquals(365f, active.fromX[2])
    assertEquals(370f, active.fromX[7])
  }

  @Test
  fun `nested bars close from the inside and an open bar reaches the end`() {
    val nested = activationLayout(diagram("A->>+B: start; A->>+B: more; B-->>-A: back; B-->>-A: done"))
    assertEquals(listOf(Bar(1, 0, 60f, 150f), Bar(1, 1, 90f, 120f)), nested.bars)
    assertEquals(209f, nested.toX[1])
    assertEquals(209f, nested.fromX[2])
    assertEquals(Bar(1, 0, 60f, 74f), activationLayout(diagram("A->>+B: start")).bars.single())
  }

  private fun frameList(body: String): List<Frame> {
    val input = diagram(body)
    val columns = columns(input, measure)
    val rows = rows(input, columns, measure)
    return frames(input, columns, rows, bars(input, columns, rows), measure)
  }

  @Test
  fun `nested frames surround the messages with room on each side`() {
    val (outer, inner) = frameList("opt; loop; A->>B: hi; B->>A: bye; end; end")
    assertEquals(40f to 220f, inner.left to inner.right)
    assertEquals(30f to 230f, outer.left to outer.right)
    assertEquals(0, outer.depth)
    assertEquals(1, inner.depth)
    val empty = frameList("participant A; participant B; loop; end").single()
    assertEquals(40f to 220f, empty.left to empty.right)
  }

  @Test
  fun `frames include the divider text and the outer edges of notes and loops`() {
    val frame = frameList("alt yes; A->>B: hi; else $long; B->>A: bye; end").single()
    assertEquals(listOf(90f to "else $long"), frame.dividers)
    assertEquals(406f, frame.right - frame.left)
    val sides = frameList("rect red; Note left of A: note; A->>A: self; end").single()
    assertEquals(-14f to 120f, sides.left to sides.right)
  }

  @Test
  fun `sample dimensions and all drawing items agree with the board`() {
    val drawing = layoutSequence(sample, measure)
    assertEquals(drawing, layoutSequence(sample, measure))
    assertEquals(424f to 270f, drawing.width to drawing.height)
    val lines = drawing.items.filterIsInstance<DrawItem.Line>()
    assertEquals(listOf(52f, 212f, 372f), lines.filter { it.tone == Tone.NODE_LINE }.map { it.points.first() })
    val note = drawing.items.filterIsInstance<DrawItem.Box>().single { it.fill == Tone.NOTE }
    assertEquals(42f to 222f, note.x to note.x + note.w)
    assertEquals(132f to 162f, note.y to note.y + note.h)
    assertEquals(6, lines.count { it.tone == Tone.EDGE })
    assertInside(drawing)
  }

  private fun assertInside(drawing: Drawing) {
    fun bounds(x: Float, y: Float, w: Float, h: Float) {
      check(x >= 0 && y >= 0 && x + w <= drawing.width && y + h <= drawing.height) {
        "$x, $y plus $w by $h in ${drawing.width} by ${drawing.height}"
      }
    }
    for (item in drawing.items) when (item) {
      is DrawItem.Box -> bounds(item.x, item.y, item.w, item.h)
      is DrawItem.Line -> item.points.chunked(2).forEach { (x, y) -> bounds(x, y, 0f, 0f) }
      is DrawItem.Words -> {
        val w = measure.width(item.text, item.size)
        val h = lineHeight(item.size)
        bounds(if (item.anchor == Anchor.MIDDLE) item.x - w / 2 else item.x, item.y - h / 2, w, h)
      }
      is DrawItem.Figure -> bounds(item.cx - 6, item.cy - 8, 12f, 16f)
      is DrawItem.Circle, is DrawItem.Diamond -> error("Unexpected shape")
    }
  }

  @Test
  fun `outer notes, frames, wide titles and actor figures stay inside the drawing`() {
    for (body in listOf("", "title $long", "loop $long; end", "Note left of A: $long; Note right of B: $long",
                        "title $long; actor A; alt $long; A->>+B: first; else B; B-->>-A: second; end", "A->>A: $long")) {
      assertInside(layoutSequence(diagram(body), measure))
    }
    val actor = layoutSequence(diagram("actor A"), measure)
    assertEquals(16f, actor.items.filterIsInstance<DrawItem.Figure>().single().cx)
  }

  @Test
  fun `a multiline self message stays below the previous arrow and centres on the loop`() {
    val drawing = layoutSequence(diagram("A->>B: first; B->>B: two<br>three<br>four<br>five"), measure)
    assertInside(drawing)
    val (first, loop) = drawing.items.filterIsInstance<DrawItem.Line>().filter { it.tone == Tone.EDGE }
    val labels = drawing.items.filterIsInstance<DrawItem.Words>().takeLast(4)
    check(labels.first().y - 8 > first.points.last())
    assertEquals((loop.points[1] + loop.points.last()) / 2, (labels.first().y + labels.last().y) / 2)
  }

  @Test
  fun `large sequence completes within the budget and checks cancellation during the steps`() {
    val input = diagram(buildString {
      repeat(400) { appendLine("participant P$it") }
      repeat(800) { appendLine("P0->>P399: hello") }
    })
    org.junit.jupiter.api.Assertions.assertTimeout(java.time.Duration.ofSeconds(2)) {
      val drawing = layoutSequence(input, measure)
      assertEquals(800, drawing.items.filterIsInstance<DrawItem.Line>().count { it.tone == Tone.EDGE })
    }
    var checks = 0
    org.junit.jupiter.api.assertThrows<Stopped> { layoutSequence(input, measure, Stop { ++checks > 900 }) }
    assertEquals(901, checks)
  }

  @Test
  fun `deep activations leave room for arrows, loops and notes before the next participant`() {
    val input = diagram("participant A; participant B; " + "activate A; ".repeat(40) +
                        "A->>B: hi; B->>A: back; A->>A: $long; Note right of A: $long; Note left of B: $long")
    val drawing = layoutSequence(input, measure)
    val lines = drawing.items.filterIsInstance<DrawItem.Line>()
    val (forward, back, loop) = lines.filter { it.tone == Tone.EDGE }
    val second = lines.filter { it.tone == Tone.NODE_LINE }[1].points.first()
    val bars = drawing.items.filterIsInstance<DrawItem.Box>().filter { it.corner == 2f }
    val edge = bars.last().x + bars.last().w
    check(forward.points[0] < forward.points[2] && back.points[0] > back.points[2])
    assertEquals(edge, forward.points[0])
    assertEquals(edge, loop.points[0])
    val loopText = drawing.items.filterIsInstance<DrawItem.Words>().single { it.text == long && it.anchor == Anchor.START }
    check(loopText.x + measure.width(long, SECONDARY_SIZE) < second)
    for (note in drawing.items.filterIsInstance<DrawItem.Box>().filter { it.fill == Tone.NOTE }) {
      check(note.x > edge && note.x + note.w < second)
    }
    assertInside(drawing)
  }

  @Test
  fun `forty active bars never reverse a short arrow`() {
    val input = diagram("activate A; ".repeat(40) + "A->>B: hi")
    val ends = activationLayout(input)
    check(ends.fromX.last() < ends.toX.last())
  }
}
