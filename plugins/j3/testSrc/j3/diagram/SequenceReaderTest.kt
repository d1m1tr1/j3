package j3.diagram

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class SequenceReaderTest {
  private fun diagram(body: String): Sequence = when (val read = readSequence("sequenceDiagram\n$body")) {
    is Read.Ok -> read.value
    is Read.Bad -> fail("mistakes: ${read.mistakes.map { it.text }}")
  }

  @Test
  fun `the first declaration gives the name and kind`() {
    val diagram = diagram("participant A as Alice; actor U as The user; actor A as Bob; participant U; participant C; actor D")
    assertEquals(listOf(
      Participant("A", "Alice", false), Participant("U", "The user", true),
      Participant("C", "C", false), Participant("D", "D", true),
    ), diagram.participants)
    assertEquals(emptyList<Step>(), diagram.steps)
  }

  @Test
  fun `a message introduces its sender first and a later declaration keeps the first name`() {
    val diagram = diagram("B->>A: x\nactor B as Guest\nAlice Smith ->> Bob: hi\nA->>A: think")
    assertEquals(listOf("B", "A", "Alice Smith", "Bob").map { Participant(it, it, false) }, diagram.participants)
    assertEquals(listOf(
      Message(0, 1, "x", false, Head.ARROW, false, false),
      Message(2, 3, "hi", false, Head.ARROW, false, false),
      Message(1, 1, "think", false, Head.ARROW, false, false),
    ), diagram.steps)
  }

  @Test
  fun `the first arrow sets the line and head even when the text contains another arrow`() {
    val arrows = mapOf("->>" to Head.ARROW, "-x" to Head.CROSS, "-)" to Head.OPEN, "->" to Head.NONE)
    for ((arrow, head) in arrows) for (prefix in listOf("", "-")) {
      val diagram = diagram("A$prefix${arrow}B: C -->> D: hi")
      assertEquals(Message(0, 1, "C -->> D: hi", prefix.isNotEmpty(), head, false, false), diagram.steps.single(), prefix + arrow)
    }
  }

  @Test
  fun `arrows can activate the receiver or deactivate the sender`() {
    val diagram = diagram("A->>+B: go; B-->>-A: done")
    assertEquals(listOf(
      Message(0, 1, "go", false, Head.ARROW, true, false),
      Message(1, 0, "done", true, Head.ARROW, false, true),
    ), diagram.steps)
  }

  @Test
  fun `message labels keep line breaks and quoted punctuation`() {
    val diagram = diagram("A->>B: one<br>two; B->>A: \"a;b\"")
    assertEquals(listOf("one\ntwo", "a;b"), diagram.steps.map { (it as Message).text })
  }

  @Test
  fun `only a flowchart treats bars and shapes as part of a statement`() {
    val line = "A[open;close]; B -->|x;y| C"
    assertEquals(listOf("A[open;close]", "B -->|x;y| C"), statements("", 1, line).map { it.text })
    assertEquals(listOf("A[open", "close]", "B -->|x", "y| C"), statements("", 1, line, flowchart = false).map { it.text })
  }

  @Test
  fun `the reader checks the stop signal between statements`() {
    var checks = 0
    assertThrows<Stopped> { readSequence("sequenceDiagram\nparticipant A; A->>B: hi", Stop { ++checks == 2 }) }
  }
}
