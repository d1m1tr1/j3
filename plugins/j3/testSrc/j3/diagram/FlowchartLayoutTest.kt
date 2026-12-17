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
    val label = labelSize("yes", Measure { text, size ->
      assertEquals(SECONDARY_SIZE, size)
      measure.width(text, size)
    })
    assertEquals(26f to 16f, label.w to label.h)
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

  @Test
  fun expandedLabelsAreBoundedBeforeDrawing() {
    val left = (1..20).joinToString(" & ") { "A$it" }
    val right = (1..40).joinToString(" & ") { "B$it" }
    fun fan(label: String) = "flowchart TD\n$left -->|$label| $right"
    val large = fan("x<br>".repeat(350) + "x")
    assertEquals(800, (readFlowchart(large) as Read.Ok).value.edges.size)
    var measurements = 0
    val counted = Measure { text, size ->
      assertTrue(++measurements <= 2_000, "The same label was measured for every arrow")
      measure.width(text, size)
    }
    assertEquals(DiagramResult.TooLarge("Flowchart"), readDiagram(large, counted))
    assertEquals(DiagramResult.TooLarge("Flowchart"), readDiagram(fan("word ".repeat(70)), measure))
    val ordinary = readDiagram(fan("yes"), measure) as DiagramResult.Drawn
    assertEquals(800, ordinary.drawing.items.filterIsInstance<DrawItem.Words>().count { it.text == "yes" })
  }

  @Test
  fun orderAndGroups() {
    fun order(body: String): List<List<Int>> {
      val chart = chart(body)
      return orderRanks(chart, rankNodes(chart, running), running).map { it.toList() }
    }
    assertEquals(listOf(2, 3), order(sample)[2])
    assertEquals(listOf(3, 2), order("A; B; C; D; A --> D; B --> C")[1])
    assertEquals(listOf(listOf(0, 1), listOf(2, 3)), order("A & B; A --> C; B --> D"))
    val grouped = "X; Y; Z; subgraph G; X; Z; end"
    assertEquals(listOf(0, 2, 1), order(grouped).single())
    val skip = "A --> X --> B; A --> B; A --> Z; subgraph G; X; Z; end"
    assertEquals(listOf(4, 1, 3), order(skip)[1])
    assertEquals(order(skip), order(skip))
  }

  @Test
  fun bandsAndGroups() {
    fun layout(body: String): Placed {
      val chart = chart(body)
      val ranks = rankNodes(chart, running)
      return place(chart, chart.nodes.map { nodeSize(it, measure) }, ranks, orderRanks(chart, ranks, running), chart.direction)
    }
    val board = layout(sample)
    assertEquals(listOf(0f, 82f, 186f, 268f), board.bandStart.toList())
    assertEquals(listOf(36f, 58f, 36f, 36f), board.bandSize.toList())
    assertEquals(listOf(-31.5f, -95.5f, -130f, 39f, -52.5f), board.crossStart.toList())
    val groups = layout("subgraph G; subgraph H; X; end; end; subgraph J; Y; end")
    val (outer, inner, beside) = groups.groups
    assertEquals(31f, inner[0] - outer[0])
    assertEquals(14f, inner[1] - outer[1])
    assertEquals(31f, groups.mainStart[0] - inner[0])
    assertTrue(outer[1] + outer[3] <= beside[1])
    val vertical = layout("subgraph G; A; end; subgraph H; B; end; A --> B")
    assertTrue(vertical.groups[0][0] + vertical.groups[0][2] <= vertical.groups[1][0])
  }

  @Test
  fun paths() {
    fun routes(body: String): List<Routed> {
      val chart = chart(body)
      val ranks = rankNodes(chart, running)
      val sizes = chart.nodes.map { nodeSize(it, measure) }
      val labels = chart.edges.map { edge -> edge.label?.let { labelSize(it, measure) } }
      val boxes = place(chart, sizes, ranks, orderRanks(chart, ranks, running), chart.direction, labels)
      return routes(chart, sizes, labels, ranks, boxes, running)
    }
    val yes = routes(sample)[1]
    assertEquals(listOf(140f, 0f, 186f, -63.5f), yes.points)
    assertEquals(163f, yes.labelMain)
    assertEquals(-31.75f, yes.labelCross)
    val pair = routes("A --> B --> A")
    assertEquals(14f, pair[1].points.last() - pair[0].points[1])
    assertEquals(36f, pair[1].points.takeLast(2).first())
    val loop = routes("A --> A").single()
    assertEquals(8, loop.points.size)
    assertEquals(18f, loop.points[3] - loop.points[1])
    val group = routes("A --> G; subgraph G; B; end").single()
    assertEquals(52f, group.points.takeLast(2).first())
    val skip = routes("A --> B --> C; A --> C").last()
    assertEquals(8, skip.points.size)
    assertEquals(skip.points[3], skip.points[5])
  }

  @Test
  fun horizontalCaptionsLeaveBothNodesAndArrowheadsVisible() {
    for (direction in listOf(Direction.RIGHT, Direction.LEFT)) {
      for (extra in listOf("", "; C[A much wider node on the starting rank]")) {
        val input = chart("A -->|A moderately long explanation| B$extra").copy(direction = direction)
        val boxes = layoutFlowchart(input, measure).items.filterIsInstance<DrawItem.Box>()
        val nodes = boxes.filter { it.fill == Tone.NODE }.take(2).sortedBy { it.x }
        val label = boxes.single { it.fill == Tone.GROUND }
        assertTrue(nodes[0].x + nodes[0].w + 10 <= label.x)
        assertTrue(label.x + label.w + 10 <= nodes[1].x)
      }
    }
  }

  @Test
  fun verticalCaptionsLeaveBothNodesAndArrowheadsVisible() {
    for (direction in listOf(Direction.DOWN, Direction.UP)) {
      val input = chart("A -->|one<br>two<br>three<br>four| B").copy(direction = direction)
      val boxes = layoutFlowchart(input, measure).items.filterIsInstance<DrawItem.Box>()
      val nodes = boxes.filter { it.fill == Tone.NODE }.sortedBy { it.y }
      val label = boxes.single { it.fill == Tone.GROUND }
      assertTrue(nodes[0].y + nodes[0].h + 10 <= label.y)
      assertTrue(label.y + label.h + 10 <= nodes[1].y)
    }
  }

  @Test
  fun drawing() {
    val chart = chart(sample)
    val down = layoutFlowchart(chart, measure)
    assertEquals(264f to 308f, down.width to down.height)
    val nodes = down.items.filterIsInstance<DrawItem.Box>().filter { it.fill == Tone.NODE }
    assertEquals(listOf(100.5f to 2f, 2f to 188f, 171f to 188f, 79.5f to 270f), nodes.map { it.x to it.y })
    for (direction in Direction.entries) {
      val input = chart.copy(direction = direction)
      val drawing = layoutFlowchart(input, measure)
      assertEquals(drawing, layoutFlowchart(input, measure))
      assertInside(drawing)
      for (line in drawing.items.filterIsInstance<DrawItem.Line>()) {
        val points = line.points
        assertTrue(when (direction) {
          Direction.DOWN -> points[1] < points.last()
          Direction.UP -> points[1] > points.last()
          Direction.RIGHT -> points.first() < points[points.size - 2]
          Direction.LEFT -> points.first() > points[points.size - 2]
        })
      }
    }
  }

  private fun assertInside(drawing: Drawing) {
    fun inside(x: Float, y: Float, w: Float, h: Float) {
      assertTrue(x >= 0 && y >= 0 && x + w <= drawing.width && y + h <= drawing.height, "$x $y $w $h")
    }
    for (item in drawing.items) when (item) {
      is DrawItem.Box -> inside(item.x, item.y, item.w, item.h)
      is DrawItem.Circle -> inside(item.cx - item.r, item.cy - item.r, 2 * item.r, 2 * item.r)
      is DrawItem.Diamond -> inside(item.cx - item.w / 2, item.cy - item.h / 2, item.w, item.h)
      is DrawItem.Line -> item.points.chunked(2).forEach { (x, y) -> inside(x, y, 0f, 0f) }
      is DrawItem.Words -> {
        val w = measure.width(item.text, item.size)
        val h = lineHeight(item.size)
        inside(if (item.anchor == Anchor.MIDDLE) item.x - w / 2 else item.x, item.y - h / 2, w, h)
      }
      is DrawItem.Figure -> error("A flowchart has no actors")
    }
  }

  @Test
  fun groupTitleAndLoopLabelStayInside() {
    val chart = chart("subgraph g[The title of the outer group]; X((A)); X -->|again| X; end")
    for (direction in Direction.entries) assertInside(layoutFlowchart(chart.copy(direction = direction), measure))
  }

  private fun randomChart(count: Int, edges: Int, seed: Int): Flowchart {
    val random = kotlin.random.Random(seed)
    return chart(buildString {
      repeat(count) { appendLine("N$it") }
      repeat(edges) {
        val from = random.nextInt(count)
        val to = random.nextInt(maxOf(0, from - 20), minOf(count, from + 21))
        appendLine("N$from --> N$to")
      }
    })
  }

  @Test
  fun randomSpacingAndEndpoints() {
    val random = randomChart(60, 90, 1)
    val chart = random.copy(nodes = random.nodes.mapIndexed { i, node -> node.copy(shape = Shape.entries[i % Shape.entries.size]) })
    val ranks = rankNodes(chart, running)
    val order = orderRanks(chart, ranks, running)
    val sizes = chart.nodes.map { nodeSize(it, measure) }
    val boxes = place(chart, sizes, ranks, order, chart.direction)
    for (row in order) {
      val ids = row.filter { it < sizes.size }
      for ((a, b) in ids.zipWithNext()) assertTrue(boxes.crossStart[b] >= boxes.crossStart[a] + sizes[a].w + 36)
    }
    fun onOutline(end: End, m: Float, c: Float) {
      val id = (end as End.Node).index
      val size = sizes[id]
      val x = kotlin.math.abs(2 * (c - boxes.crossStart[id]) / size.w - 1)
      val y = kotlin.math.abs(2 * (m - boxes.mainStart[id]) / size.h - 1)
      val radius = when (chart.nodes[id].shape) {
        Shape.CIRCLE -> x * x + y * y
        Shape.DIAMOND -> x + y
        Shape.BOX, Shape.ROUND, Shape.STADIUM -> maxOf(x, y)
      }
      assertEquals(1f, radius, 0.001f)
    }
    val paths = routes(chart, sizes, List(chart.edges.size) { null }, ranks, boxes, running)
    for ((i, path) in paths.withIndex()) {
      val p = path.points
      onOutline(chart.edges[i].from, p[0], p[1])
      onOutline(chart.edges[i].to, p[p.size - 2], p.last())
    }
  }

  @Test
  fun largeChartAndCancellation() {
    val chart = randomChart(400, 800, 7)
    org.junit.jupiter.api.Assertions.assertTimeout(java.time.Duration.ofSeconds(2)) {
      val drawing = layoutFlowchart(chart, measure)
      assertEquals(800, drawing.items.filterIsInstance<DrawItem.Line>().size)
    }
    var checks = 0
    org.junit.jupiter.api.assertThrows<Stopped> { layoutFlowchart(chart, measure, Stop { ++checks > 1000 }) }
    assertEquals(1001, checks)
  }
}
