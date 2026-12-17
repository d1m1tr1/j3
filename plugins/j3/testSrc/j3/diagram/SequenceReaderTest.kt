package j3.diagram

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class SequenceReaderTest {
  private fun mistakes(body: String): List<String> = when (val read = readSequence("sequenceDiagram\n$body")) {
    is Read.Ok -> fail("expected a mistake")
    is Read.Bad -> read.mistakes.map { it.text }
  }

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

  @Test
  fun `activations and notes introduce participants in order`() {
    val diagram = diagram("activate A; Note left of A: left; note right of B: right; " +
                          "NOTE over C: solo; Note over A, C: a<br>b; deactivate A")
    assertEquals(listOf("A", "B", "C"), diagram.participants.map { it.id })
    assertEquals(listOf(
      Activate(0, true), Note(NotePlace.LEFT, 0, 0, "left"), Note(NotePlace.RIGHT, 1, 1, "right"),
      Note(NotePlace.OVER, 2, 2, "solo"), Note(NotePlace.OVER, 0, 2, "a\nb"), Activate(0, false),
    ), diagram.steps)
  }

  @Test
  fun `the title and numbering are properties of the diagram`() {
    val diagram = diagram("title First diagram; autonumber 10 5")
    assertEquals(true, diagram.numbered)
    assertEquals("First diagram", diagram.title)
    assertEquals("Other: title", diagram("title: Other: title").title)
    assertEquals(true, diagram("autonumber").numbered)
    assertEquals(false, diagram("participant A").numbered)
    assertEquals(emptyList<Step>(), diagram.steps)
  }

  @Test
  fun `metadata and lifetime commands do not introduce participants`() {
    val ignored = "links A: {\"x\": \"https://example.com\"}; link A: page; properties A: {}; create participant C; destroy D"
    assertEquals(emptyList<Participant>(), diagram(ignored).participants)
    assertEquals(emptyList<Step>(), diagram(ignored).steps)
    assertEquals(listOf("A", "C"), diagram("$ignored; A->>C: x").participants.map { it.id })
  }

  @Test
  fun `the last block to open closes first`() {
    val diagram = diagram("opt awake; loop every minute; A->>B: ping; end; end")
    assertEquals(listOf(
      Open("opt", "awake"), Open("loop", "every minute"), Message(0, 1, "ping", false, Head.ARROW, false, false), Close, Close,
    ), diagram.steps)
    assertEquals(listOf(Open("rect", ""), Open("break", "done"), Close, Close),
                 diagram("rect rgb(0, 0, 0); break done; end; end").steps)
  }

  @Test
  fun `each divider belongs to the block it divides`() {
    for ((open, divide) in mapOf("alt" to "else", "par" to "and", "critical" to "option")) {
      val diagram = diagram("$open first; $divide second; $divide third; end")
      assertEquals(listOf(Open(open, "first"), Divide(divide, "second"), Divide(divide, "third"), Close), diagram.steps)
    }
  }

  @Test
  fun `a box keeps its participants and consumes its own end`() {
    val diagram = diagram("box Team; participant A; actor B; end")
    assertEquals(listOf(Participant("A", "A", false), Participant("B", "B", true)), diagram.participants)
    assertEquals(emptyList<Step>(), diagram.steps)
  }

  @Test
  fun malformedStatements() {
    val cases = mapOf(
      "A->>B" to "the message has no \":\" before its text.",
      "->>B: x" to "the message has no sender.",
      "A->>: x" to "the message has no receiver.",
      "Note over A" to "the note has no \":\" before its text.",
      "Note under A: x" to "j3 cannot read the place of the note.",
      "Note over A,B,C: x" to "j3 cannot read the place of the note.",
      "else" to "\"else\" stands outside an \"alt\" block.",
      "and" to "\"and\" stands outside a \"par\" block.",
      "option" to "\"option\" stands outside a \"critical\" block.",
      "end" to "\"end\" has no block to close.",
      "loop x" to "the \"loop\" block that begins here has no end.",
      "?".repeat(41) to "j3 cannot read \"" + "?".repeat(40) + "…\".",
    )
    for ((statement, words) in cases) assertEquals(listOf("Line 3: $words"), mistakes("%% comment\n$statement"), statement)
    assertEquals((2..4).map { "Line $it: \"end\" has no block to close." }, mistakes("end\n".repeat(5)))
  }

  @Test
  fun missingNames() {
    for (body in listOf("participant", "actor", "participant A as \"\"", "participant A as", "actor as Alice")) {
      assertEquals(listOf("Line 2: the participant has no name."), mistakes(body), body)
    }
  }

  @Test
  fun activationDepth() {
    diagram("activate A; B->>+A: next; deactivate A; A-->>-B: end")
    for (body in listOf("deactivate A", "A-->>-B: end", "activate A; deactivate A; deactivate A")) {
      assertEquals(listOf("Line 2: \"A\" is not active here."), mistakes(body))
    }
    assertEquals(listOf("Line 2: \"" + "x".repeat(40) + "\" is not active here."), mistakes("deactivate " + "x".repeat(80)))
  }

  @Test
  fun participantAndMessageLimits() {
    val participants = (1..400).joinToString("\n") { "participant A$it" }
    assertEquals(400, diagram(participants).participants.size)
    assertEquals(listOf("This diagram has over 400 participants."), mistakes("$participants\nA1->>new: test\nend"))
    val messages = "A->>B: hi\nNote over A: reply\n".repeat(400)
    assertEquals(800, diagram(messages).steps.size)
    for (extra in listOf("Note left of A: extra", "A->>B: extra")) {
      assertEquals(listOf("This diagram has over 800 messages."), mistakes(messages + extra))
    }
  }

  @Test
  fun depthAndLabelLimits() {
    val nested = "loop x\n".repeat(16)
    diagram(nested + "end\n".repeat(16))
    assertEquals(listOf("Line 18: a block is over 16 deep."), mistakes(nested + "box y\nend"))
    for (body in listOf("A->>B: %s", "Note over A: %s", "title %s", "actor A as %s", "loop %s; end", "alt x; else %s; end")) {
      diagram(body.format("a".repeat(2000)))
      assertEquals(listOf("Line 2: $LABEL_LONG"), mistakes(body.format("a".repeat(2001))))
    }
    assertEquals(listOf("Line 2: \"end\" has no block to close.", "Line 3: $LABEL_LONG"),
                 mistakes("end\ntitle " + "x".repeat(2001) + "\nend"))
  }

  @Test
  fun sourceLimit() {
    val padding = " ".repeat(TEXT_MAX - "sequenceDiagram\n".length)
    diagram(padding)
    assertEquals(listOf(OVER_SIZE), mistakes(padding + " "))
  }
}
