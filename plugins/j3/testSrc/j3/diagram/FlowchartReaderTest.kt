package j3.diagram

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test

class FlowchartReaderTest {
  private fun chart(text: String): Flowchart = when (val read = readFlowchart(text)) {
    is Read.Ok -> read.value
    is Read.Bad -> fail("mistakes: ${read.mistakes.map { it.text }}")
  }

  private fun mistakes(text: String): List<String> = when (val read = readFlowchart(text)) {
    is Read.Ok -> fail("no mistake in: $text")
    is Read.Bad -> read.mistakes.map { it.text }
  }

  private fun ids(text: String) = chart(text).nodes.map { it.id }

  private fun split(text: String) = statements(text, 1, "").map { it.line to it.text }

  // Task 4: the direction and the statements.

  @Test
  fun `the direction is the first word after the kind, and down when there is none`() {
    assertEquals(Direction.DOWN, chart("flowchart TB").direction)
    assertEquals(Direction.DOWN, chart("flowchart TD").direction)
    assertEquals(Direction.UP, chart("flowchart BT").direction)
    assertEquals(Direction.RIGHT, chart("flowchart LR").direction)
    assertEquals(Direction.LEFT, chart("graph RL").direction)
    assertEquals(Direction.DOWN, chart("graph").direction)
    assertEquals(Direction.DOWN, chart("graph;").direction)
    assertEquals(Direction.RIGHT, chart("graph LR;").direction)
  }

  @Test
  fun `a direction j3 does not know is a mistake of line 1`() {
    assertEquals(listOf("Line 1: j3 does not know the direction \"XY\"."), mistakes("flowchart XY"))
    assertEquals(listOf("Line 3: j3 does not know the direction \"XY\"."), mistakes("\n%% x\nflowchart XY\n  A"))
  }

  @Test
  fun `what stands after a semicolon on the first line is a statement`() {
    assertEquals(listOf("A", "B"), ids("graph LR; A; B"))
    assertEquals(listOf("A"), ids("graph;A"))
  }

  @Test
  fun `a statement ends at a line end or at a semicolon outside quotes and shapes`() {
    assertEquals(listOf(2 to "A", 2 to "B"), split("flowchart TD\nA; B"))
    assertEquals(listOf(2 to "A[\"x;y\"]"), split("flowchart TD\nA[\"x;y\"]"))
    assertEquals(listOf(2 to "A[x;y]", 3 to "B"), split("flowchart TD\nA[x;y]\n  B  "))
    assertEquals(listOf(2 to "A{x;y}", 2 to "C"), split("flowchart TD\nA{x;y}; C"))
    assertEquals(listOf(2 to "A", 4 to "B"), split("flowchart TD\nA;;\n%% B; C\nB"))
    assertEquals(listOf(1 to "A", 1 to "B", 2 to "C"), statements("graph LR\nC", 1, "; A; B").map { it.line to it.text })
    // A shape ends at its own closer: another bracket inside it is text.
    assertEquals(listOf(2 to "A>x;y]", 2 to "B"), split("flowchart TD\nA>x;y]; B"))
    assertEquals(listOf(2 to "A[x(y]", 2 to "B"), split("flowchart TD\nA[x(y]; B"))
    assertEquals(listOf(2 to "A((x];y))", 2 to "B"), split("flowchart TD\nA((x];y)); B"))
    assertEquals(listOf(2 to "A -->|f(x| B", 2 to "C"), split("flowchart TD\nA -->|f(x| B; C"))
    assertEquals(listOf(2 to "subgraph one [a;b]", 2 to "C"), split("flowchart TD\nsubgraph one [a;b]; C"))
    assertEquals(listOf(2 to "A-->B", 2 to "C"), split("flowchart TD\nA-->B; C"))
    // An unclosed shape ends at the line end.
    assertEquals(listOf(2 to "A[x;", 3 to "B"), split("flowchart TD\nA[x;\nB"))
  }

  @Test
  fun `a comment line between statements changes nothing`() {
    assertEquals(listOf("A", "B"), ids("flowchart TD\n  A\n  %% A comment; with C\n  B"))
    assertEquals(listOf("A", "B"), ids("flowchart TD\r\n  A\r\n  B\r\n"))
  }

  @Test
  fun `the styling words and click are read and left out`() {
    val text = """
      flowchart TD
        direction LR
        classDef warm fill:#f96
        class A warm
        style A fill:#f9f
        linkStyle 0 stroke:#ff3
        click A href "https://example.com"
        click B callback
        A
    """.trimIndent()
    assertEquals(listOf("A"), ids(text))
    assertEquals(Direction.DOWN, chart(text).direction)
    assertEquals(listOf("classy"), ids("flowchart TD\n  classy"))
    assertEquals(listOf("styles", "clicked"), ids("flowchart TD\n  styles\n  clicked"))
  }

  @Test
  fun `a bare id is a box with its id as its text`() {
    val node = chart("flowchart TD\n  A").nodes.single()
    assertEquals(FlowNode("A", Shape.BOX, "A", null), node)
  }

  @Test
  fun `the stop signal is asked for each statement`() {
    var asked = 0
    readFlowchart("flowchart TD\n  A\n  B; C\n  %% x\n", Stop { asked++; false })
    assertEquals(3, asked)
  }

  // Task 5: nodes, shapes and their text.

  private fun node(line: String) = chart("flowchart TD\n  $line").nodes.single()

  @Test
  fun `each form of the spec gives its shape and its text`() {
    val forms = mapOf(
      "id[text]" to Shape.BOX, "id(text)" to Shape.ROUND, "id([text])" to Shape.STADIUM, "id{text}" to Shape.DIAMOND,
      "id((text))" to Shape.CIRCLE, "id[[text]]" to Shape.BOX, "id[(text)]" to Shape.BOX, "id>text]" to Shape.BOX,
      "id[/text/]" to Shape.BOX, "id[\\text\\]" to Shape.BOX, "id{{text}}" to Shape.BOX,
      "id[/text\\]" to Shape.BOX, "id[\\text/]" to Shape.BOX, "id(((text)))" to Shape.CIRCLE,
    )
    for ((form, shape) in forms) assertEquals(FlowNode("id", shape, "text", null), node(form), form)
  }

  @Test
  fun `the text of a shape can be quoted, and is a label`() {
    assertEquals("a ] b", node("A[\"a ] b\"]").text)
    assertEquals("a ] b", node("A[ \"a ] b\" ]").text)
    assertEquals("one\ntwo", node("A[one<br>two]").text)
    assertEquals("a b", node("A[  a b  ]").text)
    assertEquals("x;y", node("A[\"x;y\"]").text)
    assertEquals("(x)", node("A[(x)]").text.let { "($it)" })
    assertEquals("f(x)", node("A[\"f(x)\"]").text)
  }

  @Test
  fun `a class after a node is read and left out`() {
    assertEquals(FlowNode("A", Shape.BOX, "x", null), node("A[x]:::warm"))
    assertEquals(FlowNode("A", Shape.BOX, "A", null), node("A:::warm-ish"))
  }

  @Test
  fun `a class touching a line leaves the line and its destination in place`() {
    val plain = chart("flowchart TD\nA---B")
    assertEquals(Read.Ok(plain, true), readFlowchart("flowchart TD\nA:::warm---B"))
  }

  @Test
  fun `a class touching an arrow stops before its first dash`() {
    for (arrow in listOf("-->", "-.->", "--o", "--x")) {
      val plain = chart("flowchart TD\nA${arrow}B")
      for (name in listOf("warm", "warm-ish")) {
        val text = "flowchart TD\nA:::$name${arrow}B"
        assertEquals(Read.Ok(plain, true), readFlowchart(text), text)
      }
    }
  }

  @Test
  fun `an id is letters, digits and underscores, with a dash or a dot between them`() {
    assertEquals(listOf("my-node", "a.b", "a_1", "1x"), ids("flowchart TD\n  my-node\n  a.b\n  a_1\n  1x"))
  }

  @Test
  fun `a node named again keeps its first shape, unless the first was bare`() {
    assertEquals(FlowNode("A", Shape.BOX, "First", null), chart("flowchart TD\n  A[First]\n  A(Second)").nodes.single())
    assertEquals(FlowNode("A", Shape.DIAMOND, "Late", null), chart("flowchart TD\n  A\n  A{Late}\n  A[Later]").nodes.single())
  }

  @Test
  fun `the nodes stand in the order they were first written`() {
    assertEquals(listOf("C", "A", "B"), ids("flowchart TD\n  C\n  A[x]\n  B\n  A"))
  }

  // Task 6: edges, their labels, chains and groups of nodes.

  private fun edge(line: String) = chart("flowchart TD\n  $line").edges.single()
  private fun look(e: FlowEdge) = listOf(e.line, e.head, e.tail)

  @Test
  fun `the links of the spec give their line, head and tail`() {
    val links = mapOf(
      "-->" to listOf(EdgeLine.SOLID, Head.ARROW, Head.NONE),
      "---" to listOf(EdgeLine.SOLID, Head.NONE, Head.NONE),
      "-.->" to listOf(EdgeLine.DOTTED, Head.ARROW, Head.NONE),
      "-.-" to listOf(EdgeLine.DOTTED, Head.NONE, Head.NONE),
      "==>" to listOf(EdgeLine.THICK, Head.ARROW, Head.NONE),
      "===" to listOf(EdgeLine.THICK, Head.NONE, Head.NONE),
      "--o" to listOf(EdgeLine.SOLID, Head.CIRCLE, Head.NONE),
      "--x" to listOf(EdgeLine.SOLID, Head.CROSS, Head.NONE),
      "<-->" to listOf(EdgeLine.SOLID, Head.ARROW, Head.ARROW),
      "---->" to listOf(EdgeLine.SOLID, Head.ARROW, Head.NONE),
      "====>" to listOf(EdgeLine.THICK, Head.ARROW, Head.NONE),
      "-...->" to listOf(EdgeLine.DOTTED, Head.ARROW, Head.NONE),
      "<==>" to listOf(EdgeLine.THICK, Head.ARROW, Head.ARROW),
      "<-.->" to listOf(EdgeLine.DOTTED, Head.ARROW, Head.ARROW),
      "==o" to listOf(EdgeLine.THICK, Head.CIRCLE, Head.NONE),
      "-.-x" to listOf(EdgeLine.DOTTED, Head.CROSS, Head.NONE),
    )
    for ((link, expected) in links) {
      val e = edge("A $link B")
      assertEquals(expected, look(e), link)
      assertEquals(End.Node(0), e.from, link)
      assertEquals(End.Node(1), e.to, link)
      assertEquals(null, e.label, link)
      assertEquals(look(e), look(edge("A${link}B")), "$link with no spaces")
    }
  }

  @Test
  fun `a label is written in the link or between bars after it`() {
    assertEquals("yes", edge("A -->|yes| B").label)
    assertEquals("yes", edge("A --> |yes| B").label)
    assertEquals("yes", edge("A -- yes --> B").label)
    assertEquals("yes", edge("A -. yes .-> B").label)
    assertEquals("yes", edge("A == yes ==> B").label)
    assertEquals(listOf(EdgeLine.DOTTED, Head.ARROW, Head.NONE), look(edge("A -. yes .-> B")))
    assertEquals(listOf(EdgeLine.THICK, Head.ARROW, Head.NONE), look(edge("A == yes ==> B")))
    assertEquals(listOf(EdgeLine.SOLID, Head.NONE, Head.NONE), look(edge("A -- yes --- B")))
    assertEquals("a | b", edge("A -->|\"a | b\"| B").label)
    assertEquals("two words", edge("A -- two words --> B").label)
    assertEquals("later", edge("A -- first -->|later| B").label)
    assertEquals("a-b", edge("A -- a-b --> B").label)
    assertEquals("one\ntwo", edge("A -->|one<br>two| B").label)
  }

  @Test
  fun `a chain gives an edge for each link, and a group of nodes an edge for each pair`() {
    val chain = chart("flowchart TD\n  A --> B --> C")
    assertEquals(listOf("A", "B", "C"), chain.nodes.map { it.id })
    assertEquals(listOf(End.Node(0) to End.Node(1), End.Node(1) to End.Node(2)), chain.edges.map { it.from to it.to })
    val groups = chart("flowchart TD\n  A & B --> C & D")
    assertEquals(listOf("A", "B", "C", "D"), groups.nodes.map { it.id })
    assertEquals(listOf(0 to 2, 0 to 3, 1 to 2, 1 to 3), groups.edges.map { (it.from as End.Node).index to (it.to as End.Node).index })
    val mixed = chart("flowchart TD\n  A --> B & C -.-> D")
    assertEquals(listOf(0 to 1, 0 to 2, 1 to 3, 2 to 3), mixed.edges.map { (it.from as End.Node).index to (it.to as End.Node).index })
    assertEquals(listOf(EdgeLine.SOLID, EdgeLine.SOLID, EdgeLine.DOTTED, EdgeLine.DOTTED), mixed.edges.map { it.line })
  }

  @Test
  fun `links with no spaces, shapes at both ends, and the edges in the order written`() {
    val c = chart("graph LR; A --> B")
    assertEquals(2, c.nodes.size)
    assertEquals(1, c.edges.size)
    assertEquals(listOf("A", "B"), ids("flowchart TD\n  A-->B"))
    val shaped = chart("flowchart TD\n  A[Start]-->|go|B{Ask}\n  B --> A")
    assertEquals(listOf(Shape.BOX, Shape.DIAMOND), shaped.nodes.map { it.shape })
    assertEquals(listOf("go", null), shaped.edges.map { it.label })
    assertEquals(listOf(End.Node(0), End.Node(1)), shaped.edges.map { it.from })
    assertEquals(listOf("my-node", "B"), ids("flowchart TD\n  my-node-->B"))
    assertEquals(listOf("classy", "B"), ids("flowchart TD\n  classy --> B"))
  }

  // Task 7: subgraphs.

  @Test
  fun `a subgraph with a title holds the nodes named inside it`() {
    val c = chart("flowchart TD\n  subgraph one [The first]\n    A --> B\n  end")
    assertEquals(listOf(FlowGroup("one", "The first", null)), c.groups)
    assertEquals(listOf(0, 0), c.nodes.map { it.group })
    assertEquals(FlowGroup("one", "The first", null), chart("flowchart TD\n  subgraph one[\"The first\"]\n    A\n  end").groups.single())
    assertEquals(FlowGroup("one", "The first", null), chart("flowchart TD\n  subgraph one [\"The first\"]\n    A\n  end").groups.single())
  }

  @Test
  fun `a subgraph in a subgraph has its parent`() {
    val c = chart("flowchart TD\n  subgraph a\n    subgraph b\n      X\n    end\n    Y\n  end\n  Z")
    assertEquals(listOf(FlowGroup("a", "a", null), FlowGroup("b", "b", 0)), c.groups)
    assertEquals(listOf(1, 0, null), c.nodes.map { it.group })
  }

  @Test
  fun `the rest of the line is the title and the id`() {
    assertEquals(FlowGroup("Front end", "Front end", null), chart("flowchart TD\n  subgraph Front end\n    A\n  end").groups.single())
    assertEquals(FlowGroup("My group", "My group", null), chart("flowchart TD\n  subgraph \"My group\"\n    A\n  end").groups.single())
    assertEquals(FlowGroup("subgraph 1", "", null), chart("flowchart TD\n  subgraph\n    A\n  end").groups.single())
    assertEquals(listOf("subgraph 1", "subgraph 2"), chart("flowchart TD\n  subgraph\n    A\n  end\n  subgraph\n    B\n  end").groups.map { it.id })
  }

  @Test
  fun `an edge to a subgraph's id ends at the subgraph, and no node has that id`() {
    val c = chart("flowchart TD\n  subgraph one\n    A\n  end\n  X --> one\n  one --> Y")
    assertEquals(listOf("A", "X", "Y"), c.nodes.map { it.id })
    assertEquals(listOf(End.Node(1) to End.Group(0), End.Group(0) to End.Node(2)), c.edges.map { it.from to it.to })
    // Named before the subgraph is opened.
    val before = chart("flowchart TD\n  X --> one\n  subgraph one\n    A\n  end")
    assertEquals(listOf("X", "A"), before.nodes.map { it.id })
    assertEquals(End.Group(0), before.edges.single().to)
  }

  @Test
  fun `a node named outside and then inside a subgraph belongs to it, and stays in the first one`() {
    val c = chart("flowchart TD\n  A --> B\n  subgraph g\n    B\n  end\n  subgraph h\n    B\n    C\n  end")
    assertEquals(listOf(null, 0, 1), c.nodes.map { it.group })
  }

  @Test
  fun `an empty subgraph is a box with its title, in its parent`() {
    val c = chart("flowchart TD\n  subgraph outer\n    A\n    subgraph inner [Nothing here]\n    end\n  end\n  A --> inner")
    assertEquals(listOf(FlowGroup("outer", "outer", null)), c.groups)
    assertEquals(listOf(FlowNode("A", Shape.BOX, "A", 0), FlowNode("inner", Shape.BOX, "Nothing here", 0)), c.nodes)
    assertEquals(End.Node(1), c.edges.single().to)
    val lone = chart("flowchart TD\n  subgraph\n  end")
    assertEquals(listOf(FlowNode("subgraph 1", Shape.BOX, "", null)), lone.nodes)
    assertEquals(emptyList<FlowGroup>(), lone.groups)
  }

  @Test
  fun `a node that is also a subgraph inside another keeps the indexes right`() {
    val c = chart("flowchart TD\n  subgraph a\n    subgraph b\n      X\n    end\n  end\n  subgraph c\n    Y\n  end\n  b --> c")
    assertEquals(listOf("a", "b", "c"), c.groups.map { it.id })
    assertEquals(listOf(null, 0, null), c.groups.map { it.parent })
    assertEquals(listOf("X", "Y"), c.nodes.map { it.id })
    assertEquals(listOf(1, 2), c.nodes.map { it.group })
    assertEquals(End.Group(1) to End.Group(2), c.edges.single().let { it.from to it.to })
  }

  @Test
  fun mistakesByLine() {
    val cases = mapOf(
      "A[Paste] --> B{Has pictures?" to "the shape that begins with { has no end.",
      "A[\"abc" to "the text that begins with \" has no end.",
      "A -->|x" to "the label that begins with | has no end.",
      "A -->" to "the arrow has no box after it.",
      "--> A" to "the arrow has no box before it.",
      "A &" to "\"&\" has no box after it.",
      "end" to "\"end\" has no subgraph to close.",
      "subgraph x" to "the subgraph that begins here has no end.",
      "?".repeat(41) to "j3 cannot read \"" + "?".repeat(40) + "…\".",
    )
    for ((body, words) in cases) assertEquals(listOf("Line 2: $words"), mistakes("flowchart TD\n$body"))
    for (op in listOf("--", "==", "-.")) {
      assertEquals(listOf("Line 2: the arrow text that begins with $op has no arrow after it."), mistakes("flowchart TD\nA $op text"))
    }
    assertEquals(3, mistakes("flowchart TD\n" + "end\n".repeat(5)).size)
  }

  @Test
  fun boxAndArrowLimits() {
    val nodes = "flowchart TD\n" + (1..400).joinToString("\n") { "N$it" }
    assertEquals(400, chart(nodes).nodes.size)
    for (extra in listOf("X", "subgraph X\nend")) {
      assertEquals(listOf("This diagram has over 400 boxes."), mistakes("$nodes\n$extra"))
    }
    val edges = "flowchart TD\n" + "A --> B\n".repeat(800)
    assertEquals(800, chart(edges).edges.size)
    for (text in listOf(edges + "A --> B", "flowchart TD\n" + "A & B & C --> D & E & F\n".repeat(100))) {
      assertEquals(listOf("This diagram has over 800 arrows."), mistakes(text))
    }
  }

  @Test
  fun depthLabelAndSourceLimits() {
    val head = "flowchart TD\n"
    val nested = head + "subgraph\n".repeat(16)
    chart(nested + "X\n" + "end\n".repeat(16))
    assertEquals(listOf("Line 18: a subgraph is over 16 deep."), mistakes(nested + "subgraph\nend"))
    for (body in listOf("A[%s]", "A -->|%s| B", "subgraph g[%s]\nX\nend", "%s")) {
      chart(head + body.format("a".repeat(2000)))
      assertEquals(listOf("Line 2: a label is over 2 000 characters."), mistakes(head + body.format("a".repeat(2001)) + "\nend"))
    }
    val full = head.padEnd(65536)
    chart(full)
    assertEquals(listOf("This diagram is over 64 KB."), mistakes(full + " "))
    assertEquals(listOf("Line 2: \"end\" has no subgraph to close.", "Line 3: a label is over 2 000 characters."),
                 mistakes(head + "end\nA[" + "a".repeat(2001) + "]\nend"))
  }
}
