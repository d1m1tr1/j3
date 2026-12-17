package j3.diagram

import kotlin.math.ceil

/** A box and the lines of text that fit inside it. */
internal class Sized(val w: Float, val h: Float, val lines: List<String>)

internal fun nodeSize(node: FlowNode, measure: Measure): Sized {
  val lines = wrap(node.text, BODY_SIZE, measure)
  val width = ceil(lines.maxOf { measure.width(it, BODY_SIZE) }) + 28f
  val height = lineHeight(BODY_SIZE) * lines.size + 18f
  return when (node.shape) {
    Shape.BOX, Shape.ROUND, Shape.STADIUM -> Sized(width, height, lines)
    Shape.DIAMOND -> Sized(ceil(width * 1.6f), ceil(height * 1.6f), lines)
    Shape.CIRCLE -> maxOf(width, height).let { Sized(it, it, lines) }
  }
}

internal fun labelSize(label: String, measure: Measure): Sized {
  val lines = wrap(label, SECONDARY_SIZE, measure)
  return Sized(ceil(lines.maxOf { measure.width(it, SECONDARY_SIZE) }) + 8f, lineHeight(SECONDARY_SIZE) * lines.size, lines)
}

/** Each path in [points] runs from the lower rank number to the higher one. [turned] marks a reversed arrow. */
internal class Ranked(val rank: IntArray, val turned: BooleanArray, val seq: IntArray, val points: List<IntArray>, val ranks: Int)

private const val MAX_POINTS = 25_000

/** Each line needs a text layout in the painter, even when many arrows share one label. */
private const val MAX_TEXT_LINES = 4_096

/** Use the first node in each group as the end of an arrow to that group. */
private fun groupEnds(chart: Flowchart, stop: Stop): IntArray {
  val first = IntArray(chart.groups.size) { -1 }
  for ((index, node) in chart.nodes.withIndex()) {
    stop.check()
    var group = node.group
    while (group != null && first[group] < 0) {
      first[group] = index
      group = chart.groups[group].parent
    }
  }
  return first
}

/** A depth-first walk marks the arrows back to the current path. A loop does not change the rank. */
private fun backEdges(out: Array<ArrayList<Int>>, to: IntArray, stop: Stop): BooleanArray {
  val turned = BooleanArray(to.size)
  val next = IntArray(out.size)
  val seen = BooleanArray(out.size)
  val active = BooleanArray(out.size)
  val stack = ArrayDeque<Int>()
  for (start in out.indices) {
    if (seen[start]) continue
    stack.addLast(start)
    while (stack.isNotEmpty()) {
      stop.check()
      val node = stack.last()
      seen[node] = true
      active[node] = true
      if (next[node] == out[node].size) {
        active[stack.removeLast()] = false
        continue
      }
      val edge = out[node][next[node]++]
      val target = to[edge]
      if (active[target]) turned[edge] = true
      else if (!seen[target]) stack.addLast(target)
    }
  }
  return turned
}

internal fun rankNodes(chart: Flowchart, stop: Stop): Ranked {
  val first = groupEnds(chart, stop)
  fun end(value: End): Int = when (value) {
    is End.Node -> value.index
    is End.Group -> first[value.index]
  }
  val count = chart.nodes.size
  val from = IntArray(chart.edges.size) { end(chart.edges[it].from) }
  val to = IntArray(chart.edges.size) { end(chart.edges[it].to) }
  val out = Array(count) { ArrayList<Int>() }
  for (e in from.indices) {
    stop.check()
    if (from[e] != to[e]) out[from[e]].add(e)
  }
  val turned = backEdges(out, to, stop)
  for (edges in out) edges.clear()
  val incoming = IntArray(count)
  for (e in from.indices) {
    if (from[e] == to[e]) continue
    if (turned[e]) {
      val old = from[e]
      from[e] = to[e]
      to[e] = old
    }
    out[from[e]].add(to[e])
    incoming[to[e]]++
  }

  val ready = ArrayDeque<Int>()
  for (node in incoming.indices) if (incoming[node] == 0) ready.addLast(node)
  val rank = IntArray(count)
  while (ready.isNotEmpty()) {
    stop.check()
    val node = ready.removeFirst()
    for (target in out[node]) {
      rank[target] = maxOf(rank[target], rank[node] + 1)
      if (--incoming[target] == 0) ready.addLast(target)
    }
  }

  var extra = 0
  for (e in from.indices) {
    extra += (rank[to[e]] - rank[from[e]] - 1).coerceAtLeast(0)
    if (extra > MAX_POINTS) throw Stopped()
  }
  val all = rank.copyOf(count + extra)
  var next = count
  val paths = from.indices.map { e ->
    stop.check()
    val start = from[e]
    val last = to[e]
    val span = rank[last] - rank[start]
    if (span == 0) intArrayOf(start, last)
    else IntArray(span + 1) { step ->
      when (step) {
        0 -> start
        span -> last
        else -> next++.also { all[it] = rank[start] + step }
      }
    }
  }
  return Ranked(all, turned, IntArray(all.size) { it }, paths, (rank.maxOrNull() ?: -1) + 1)
}

/** Nodes of one group stay together. Each child group contributes all its nodes to the mean. */
private class RankPart(val node: Int) {
  val children = ArrayList<RankPart>()
  var sum = 0.0
  var count = 0
  var first = Int.MAX_VALUE

  fun include(key: Double, seq: Int) {
    sum += key
    count++
    first = minOf(first, seq)
  }
}

private val partOrder = compareBy<RankPart> { it.sum / it.count }.thenBy { it.first }

private fun sortRank(chart: Flowchart, ranked: Ranked, row: IntArray, neighbours: Array<ArrayList<Int>>, position: IntArray) {
  val root = RankPart(-1)
  val groups = HashMap<Int, RankPart>()
  for (id in row) {
    val next = neighbours[id]
    val key = if (next.isEmpty()) position[id].toDouble() else next.sumOf { position[it].toDouble() } / next.size
    val leaf = RankPart(id)
    leaf.include(key, ranked.seq[id])
    var child: RankPart? = leaf
    var group = chart.nodes.getOrNull(id)?.group
    while (group != null) {
      val groupId = group
      val parent = groups[groupId]
      val part = parent ?: RankPart(-1).also { groups[groupId] = it }
      part.include(key, ranked.seq[id])
      if (child != null) part.children.add(child)
      child = if (parent == null) part else null
      group = chart.groups[group].parent
    }
    if (child != null) root.children.add(child)
  }
  val stack = ArrayDeque<RankPart>()
  stack.addLast(root)
  var index = 0
  while (stack.isNotEmpty()) {
    val part = stack.removeLast()
    if (part.node >= 0) row[index++] = part.node
    else {
      part.children.sortWith(partOrder)
      for (i in part.children.indices.reversed()) stack.addLast(part.children[i])
    }
  }
}

/** Four passes put neighbours close to one another. Text order breaks a tie. */
internal fun orderRanks(chart: Flowchart, ranked: Ranked, stop: Stop): List<IntArray> {
  val size = ranked.rank.size
  val above = Array(size) { ArrayList<Int>() }
  val below = Array(size) { ArrayList<Int>() }
  for (path in ranked.points) {
    stop.check()
    for (i in 1 until path.size) {
      val a = path[i - 1]
      val b = path[i]
      if (a == b) continue
      above[b].add(a)
      below[a].add(b)
    }
  }
  val rows = List(ranked.ranks) { ArrayList<Int>() }
  for (id in ranked.rank.indices) rows[ranked.rank[id]].add(id)
  val order = rows.map { it.toIntArray() }
  val position = IntArray(size)
  fun update(row: IntArray) {
    for (i in row.indices) position[row[i]] = i
  }
  for (row in order) update(row)
  repeat(4) { pass ->
    val down = pass % 2 == 0
    val indices = if (down) 1 until order.size else order.size - 2 downTo 0
    for (index in indices) {
      stop.check()
      val row = order[index]
      sortRank(chart, ranked, row, if (down) above else below, position)
      update(row)
    }
  }
  if (order.size == 1) sortRank(chart, ranked, order.single(), above, position)
  return order
}

/** The first two values of a group are its starts on the main and cross axes. The last two are its sizes. */
internal class Placed(
  val mainStart: FloatArray, val crossStart: FloatArray, val bandStart: FloatArray, val bandSize: FloatArray,
  val groups: List<FloatArray>,
)

private val Direction.vertical: Boolean
  get() = when (this) {
    Direction.DOWN, Direction.UP -> true
    Direction.RIGHT, Direction.LEFT -> false
  }

private fun Sized.main(direction: Direction) = if (direction.vertical) h else w
private fun Sized.cross(direction: Direction) = if (direction.vertical) w else h

private fun ancestors(chart: Flowchart, id: Int): List<Int> = buildList {
  var group = chart.nodes.getOrNull(id)?.group
  while (group != null) {
    add(group)
    group = chart.groups[group].parent
  }
}

internal fun place(
  chart: Flowchart, sizes: List<Sized>, ranked: Ranked, order: List<IntArray>, direction: Direction,
  labels: List<Sized?> = emptyList(),
): Placed {
  val n = ranked.rank.size
  val main = FloatArray(n) { sizes.getOrNull(it)?.main(direction) ?: 0f }
  val cross = FloatArray(n) { sizes.getOrNull(it)?.cross(direction) ?: 0f }
  val loops = FloatArray(n)
  val captionSpace = FloatArray(order.size)
  for ((edge, path) in ranked.points.withIndex()) {
    val node = path.first()
    val label = labels.getOrNull(edge)
    if (node == path.last()) {
      loops[node] = maxOf(loops[node], if (label == null) 18f else 22f + label.cross(direction))
    }
    else if (label != null && path.size == 2) {
      // The gap before the next rank holds the caption and leaves 12 units at each end for an arrowhead.
      val next = ranked.rank[path.last()]
      captionSpace[next] = maxOf(captionSpace[next], label.main(direction) + 24f)
    }
  }

  val groups = chart.groups
  val paths = List(sizes.size) { ancestors(chart, it) }
  val first = IntArray(groups.size) { Int.MAX_VALUE }
  val last = IntArray(groups.size) { -1 }
  for ((node, path) in paths.withIndex()) for (group in path) {
    first[group] = minOf(first[group], ranked.rank[node])
    last[group] = maxOf(last[group], ranked.rank[node])
  }
  val titleSide = when (direction) {
    Direction.DOWN -> 0
    Direction.UP -> 2
    Direction.RIGHT, Direction.LEFT -> 1
  }
  fun room(group: Int, side: Int) = if (side == titleSide && groups[group].title.isNotBlank()) 31f else 14f
  fun gap(left: Int, right: Int): Float {
    val a = paths.getOrNull(left).orEmpty()
    val b = paths.getOrNull(right).orEmpty()
    var space = 8f
    for (g in a) if (g !in b) space += room(g, 3)
    for (g in b) if (g !in a) space += room(g, 1)
    return maxOf(36f, space)
  }

  val mainStart = FloatArray(n)
  val crossStart = FloatArray(n)
  val bandStart = FloatArray(order.size)
  val bandSize = FloatArray(order.size)
  var previousEnd = 0f
  for ((rank, row) in order.withIndex()) {
    var width = 0f
    var before = 0f
    var after = 0f
    for ((index, node) in row.withIndex()) {
      if (index > 0) width += gap(row[index - 1], node)
      crossStart[node] = width
      width += cross[node] + loops[node]
      bandSize[rank] = maxOf(bandSize[rank], main[node])
      var start = 0f
      var end = 0f
      for (g in paths.getOrNull(node).orEmpty()) {
        if (first[g] == rank) start += room(g, 0)
        if (last[g] == rank) end += room(g, 2)
      }
      before = maxOf(before, start)
      after = maxOf(after, end)
    }
    if (rank > 0) {
      val space = maxOf(16f, captionSpace[rank]) + previousEnd + before
      bandStart[rank] = bandStart[rank - 1] + bandSize[rank - 1] + maxOf(46f, space)
    }
    previousEnd = after
    for (node in row) {
      crossStart[node] -= width / 2
      mainStart[node] = bandStart[rank] + (bandSize[rank] - main[node]) / 2
    }
  }

  val boxes = List(groups.size) { floatArrayOf(Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE) }
  fun include(group: Int, m: Float, c: Float, h: Float, w: Float) {
    val box = boxes[group]
    box[0] = minOf(box[0], m)
    box[1] = minOf(box[1], c)
    box[2] = maxOf(box[2], m + h)
    box[3] = maxOf(box[3], c + w)
  }
  for ((i, node) in chart.nodes.withIndex()) {
    node.group?.let { include(it, mainStart[i], crossStart[i], main[i], cross[i] + loops[i]) }
  }
  for (g in groups.indices.reversed()) {
    val box = boxes[g]
    box[0] -= room(g, 0)
    box[1] -= room(g, 1)
    box[2] += room(g, 2) - box[0]
    box[3] += room(g, 3) - box[1]
    groups[g].parent?.let { include(it, box[0], box[1], box[2], box[3]) }
  }
  return Placed(mainStart, crossStart, bandStart, bandSize, boxes)
}

/** Pairs in [points] are main and cross coordinates, from the source to the target. */
internal class Routed(val points: List<Float>, val labelMain: Float, val labelCross: Float)

private data class Point(val m: Float, val c: Float) {
  fun distance(other: Point) = kotlin.math.hypot(m - other.m, c - other.c)
  fun toward(other: Point, t: Float) = Point(m + t * (other.m - m), c + t * (other.c - c))
}

/** Distance from the centre to the outline at an offset from the middle of the side. */
private fun extent(shape: Shape, radius: Float, halfSide: Float, offset: Float): Float {
  val fraction = (kotlin.math.abs(offset) / halfSide).coerceAtMost(1f)
  return when (shape) {
    Shape.DIAMOND -> radius * (1 - fraction)
    Shape.CIRCLE -> radius * kotlin.math.sqrt(1 - fraction * fraction)
    Shape.BOX, Shape.ROUND, Shape.STADIUM -> radius
  }
}

private fun simplify(points: List<Point>): List<Point> {
  val result = ArrayList<Point>()
  for (point in points) {
    if (point == result.lastOrNull()) continue
    if (result.size >= 2) {
      val a = result[result.lastIndex - 1]
      val b = result.last()
      if ((b.m - a.m) * (point.c - b.c) == (b.c - a.c) * (point.m - b.m)) result.removeAt(result.lastIndex)
    }
    result.add(point)
  }
  return result
}

/** Keep the line up to its first entry into the group, starting from outside. */
private fun cutAtGroup(points: List<Point>, box: FloatArray): List<Point> {
  for (i in 1 until points.size) {
    val a = points[i - 1]
    val b = points[i]
    var enter = 0f
    var leave = 1f
    fun within(start: Float, delta: Float, low: Float, high: Float): Boolean {
      if (delta == 0f) return start in low..high
      val t = (low - start) / delta
      val u = (high - start) / delta
      enter = maxOf(enter, minOf(t, u))
      leave = minOf(leave, maxOf(t, u))
      return enter <= leave
    }
    if (within(a.m, b.m - a.m, box[0], box[0] + box[2]) && within(a.c, b.c - a.c, box[1], box[1] + box[3])) {
      return points.take(i) + a.toward(b, enter)
    }
  }
  return points
}

private fun midpoint(points: List<Point>): Point {
  var left = 0f
  for (i in 1 until points.size) left += points[i - 1].distance(points[i])
  left /= 2
  for (i in 1 until points.size) {
    val length = points[i - 1].distance(points[i])
    if (length > 0 && left <= length) return points[i - 1].toward(points[i], left / length)
    left -= length
  }
  return points.last()
}

internal fun routes(
  chart: Flowchart, sizes: List<Sized>, labels: List<Sized?>, ranked: Ranked, placed: Placed, stop: Stop,
): List<Routed> {
  val direction = chart.direction
  val pairs = ranked.points.map { it.first() to it.last() }
  val totals = pairs.groupingBy { it }.eachCount()
  val used = HashMap<Pair<Int, Int>, Int>()
  fun halfMain(id: Int) = sizes[id].main(direction) / 2
  fun halfCross(id: Int) = sizes[id].cross(direction) / 2
  fun middle(id: Int) = placed.mainStart[id] + halfMain(id)
  fun centre(id: Int) = placed.crossStart[id] + halfCross(id)
  fun clip(points: List<Point>, end: End, other: Int): List<Point> = when (end) {
    is End.Node -> points
    is End.Group -> if (end.index in ancestors(chart, other)) points else cutAtGroup(points, placed.groups[end.index])
  }
  return chart.edges.mapIndexed { index, edge ->
    stop.check()
    val path = ranked.points[index]
    val pair = pairs[index]
    val (a, b) = pair
    val points: List<Point>
    val label: Point
    if (a == b) {
      val m = middle(a)
      val side = centre(a) + halfCross(a)
      val outline = centre(a) + extent(chart.nodes[a].shape, halfCross(a), halfMain(a), 6f)
      points = listOf(Point(m - 6, outline), Point(m - 6, side + 18), Point(m + 6, side + 18), Point(m + 6, outline))
      label = Point(m, side + 22 + (labels[index]?.cross(direction) ?: 0f) / 2)
    }
    else {
      val k = used[pair] ?: 0
      used[pair] = k + 1
      val shift = (k - (totals.getValue(pair) - 1) / 2f) * 14
      fun end(id: Int, sign: Int): Point {
        val limit = halfCross(id) - 8
        val offset = shift.coerceIn(-limit, limit)
        val distance = extent(chart.nodes[id].shape, halfMain(id), halfCross(id), offset)
        return Point(middle(id) + sign * distance, centre(id) + offset)
      }
      val start = end(a, 1)
      val last = end(b, -1)
      val raw = buildList {
        add(start)
        val rank = ranked.rank[a]
        add(Point(placed.bandStart[rank] + placed.bandSize[rank], start.c))
        for (i in 1 until path.lastIndex) {
          val r = ranked.rank[path[i]]
          val c = placed.crossStart[path[i]]
          add(Point(placed.bandStart[r], c))
          add(Point(placed.bandStart[r] + placed.bandSize[r], c))
        }
        add(Point(placed.bandStart[ranked.rank[b]], last.c))
        add(last)
      }
      val reversed = ranked.turned[index]
      val forward = if (reversed) raw.asReversed() else raw
      val atTarget = clip(forward, edge.to, if (reversed) b else a)
      val atSource = clip(atTarget.asReversed(), edge.from, if (reversed) a else b)
      points = simplify(atSource.asReversed())
      // Nodes of different sizes can put the middle of the whole path outside the gap that holds its caption.
      label = if (path.size == 2 && labels[index] != null && edge.from is End.Node && edge.to is End.Node) {
        raw[1].toward(raw[2], 0.5f)
      }
      else midpoint(points)
    }
    Routed(points.flatMap { listOf(it.m, it.c) }, label.m, label.c)
  }
}

/** The screen rectangle of an item, before the drawing moves to the origin. */
private data class Rect(val x: Float, val y: Float, val w: Float, val h: Float)

private fun Direction.screen(m: Float, c: Float, h: Float = 0f, w: Float = 0f): Rect = when (this) {
  Direction.DOWN -> Rect(c, m, w, h)
  Direction.UP -> Rect(c, -m - h, w, h)
  Direction.RIGHT -> Rect(m, c, h, w)
  Direction.LEFT -> Rect(-m - h, c, h, w)
}

private fun MutableList<DrawItem>.words(text: Sized, x: Float, y: Float, size: Int, ink: Tone) {
  for ((index, line) in text.lines.withIndex()) {
    val middle = y + (index - text.lines.lastIndex / 2f) * lineHeight(size)
    add(DrawItem.Words(line, x, middle, size, ink, Anchor.MIDDLE))
  }
}

/** Lay out the chart on its two axes. Turn those axes into screen coordinates only once. */
fun layoutFlowchart(chart: Flowchart, measure: Measure, stop: Stop = Stop { false }): Drawing {
  stop.check()
  val direction = chart.direction
  var linesLeft = MAX_TEXT_LINES - chart.groups.count { it.title.isNotBlank() }
  fun counted(size: Sized): Sized {
    linesLeft -= size.lines.size
    if (linesLeft < 0) throw Stopped()
    return size
  }
  val sizes = chart.nodes.map {
    stop.check()
    counted(nodeSize(it, measure))
  }
  // A link between sets can give hundreds of arrows. Wrap once, but count each copy before making any drawing items.
  val measured = HashMap<String, Sized>()
  val labels = chart.edges.map { edge ->
    stop.check()
    edge.label?.let { text -> counted(measured.getOrPut(text) { labelSize(text, measure) }) }
  }
  val ranked = rankNodes(chart, stop)
  val order = orderRanks(chart, ranked, stop)
  val placed = place(chart, sizes, ranked, order, direction, labels)
  val paths = routes(chart, sizes, labels, ranked, placed, stop)
  if (sizes.isEmpty()) return Drawing(4f, 4f, emptyList())

  var left = Float.MAX_VALUE
  var top = Float.MAX_VALUE
  var right = -Float.MAX_VALUE
  var bottom = -Float.MAX_VALUE
  fun include(rect: Rect): Rect {
    left = minOf(left, rect.x)
    top = minOf(top, rect.y)
    right = maxOf(right, rect.x + rect.w)
    bottom = maxOf(bottom, rect.y + rect.h)
    return rect
  }
  val groups = placed.groups.map { include(direction.screen(it[0], it[1], it[2], it[3])) }
  val nodes = sizes.mapIndexed { i, size ->
    include(direction.screen(placed.mainStart[i], placed.crossStart[i], size.main(direction), size.cross(direction)))
  }
  val lines = paths.map { path ->
    stop.check()
    val points = path.points
    List(points.size / 2) { i -> include(direction.screen(points[2 * i], points[2 * i + 1])) }
  }
  val captions = labels.mapIndexed { i, size ->
    if (size == null) null
    else {
      val centre = direction.screen(paths[i].labelMain, paths[i].labelCross)
      include(Rect(centre.x - size.w / 2, centre.y - size.h / 2, size.w, size.h))
    }
  }
  val dx = 2 - left
  val dy = 2 - top
  val items = buildList<DrawItem> {
    for (box in groups) add(DrawItem.Box(box.x + dx, box.y + dy, box.w, box.h, 8f, Tone.GROUP, Tone.NODE_LINE))
    for ((i, box) in groups.withIndex()) {
      val title = chart.groups[i].title.replace('\n', ' ')
      if (title.isBlank()) continue
      val width = box.w - 20
      val text = if (measure.width(title, SECONDARY_SIZE) <= width) title else cut(title, SECONDARY_SIZE, measure, width)
      add(DrawItem.Words(text, box.x + dx + 10, box.y + dy + 12.5f, SECONDARY_SIZE, Tone.DIM, Anchor.START))
    }
    for ((i, line) in lines.withIndex()) {
      stop.check()
      val edge = chart.edges[i]
      val points = line.flatMap { listOf(it.x + dx, it.y + dy) }
      val dash = if (edge.line == EdgeLine.DOTTED) 4f else 0f
      val width = if (edge.line == EdgeLine.THICK) 2.2f else 1.3f
      add(DrawItem.Line(points, 6f, Tone.EDGE, width, dash, dash, edge.head, edge.tail))
    }
    for ((i, box) in nodes.withIndex()) {
      stop.check()
      val cx = box.x + dx + box.w / 2
      val cy = box.y + dy + box.h / 2
      val shape = chart.nodes[i].shape
      add(when (shape) {
        Shape.CIRCLE -> DrawItem.Circle(cx, cy, box.w / 2, Tone.NODE, Tone.NODE_LINE)
        Shape.DIAMOND -> DrawItem.Diamond(cx, cy, box.w, box.h, Tone.NODE, Tone.NODE_LINE)
        Shape.BOX, Shape.ROUND, Shape.STADIUM -> {
          val radius = if (shape == Shape.BOX) 8f else if (shape == Shape.ROUND) 18f else box.h / 2
          DrawItem.Box(box.x + dx, box.y + dy, box.w, box.h, minOf(radius, box.h / 2), Tone.NODE, Tone.NODE_LINE)
        }
      })
      words(sizes[i], cx, cy, BODY_SIZE, Tone.TEXT)
    }
    for ((i, box) in captions.withIndex()) {
      if (box == null) continue
      add(DrawItem.Box(box.x + dx, box.y + dy, box.w, box.h, 4f, Tone.GROUND, null))
      words(labels[i]!!, box.x + dx + box.w / 2, box.y + dy + box.h / 2, SECONDARY_SIZE, Tone.DIM)
    }
  }
  return Drawing(right - left + 4, bottom - top + 4, items)
}
