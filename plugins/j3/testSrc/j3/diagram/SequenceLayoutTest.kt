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
}
