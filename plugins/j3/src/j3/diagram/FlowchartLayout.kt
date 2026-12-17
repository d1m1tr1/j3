package j3.diagram

import kotlin.math.ceil

/** A box and the lines of text that fit inside it. */
internal class Sized(val w: Float, val h: Float, val lines: List<String>)

internal fun nodeSize(node: FlowNode, measure: Measure): Sized {
  val lines = wrap(node.text, 13, measure)
  val width = ceil(lines.maxOf { measure.width(it, 13) }) + 28f
  val height = 18f * lines.size + 18f
  return when (node.shape) {
    Shape.BOX, Shape.ROUND, Shape.STADIUM -> Sized(width, height, lines)
    Shape.DIAMOND -> Sized(ceil(width * 1.6f), ceil(height * 1.6f), lines)
    Shape.CIRCLE -> maxOf(width, height).let { Sized(it, it, lines) }
  }
}

internal fun labelSize(label: String, measure: Measure): Sized {
  val lines = wrap(label, 11, measure)
  return Sized(ceil(lines.maxOf { measure.width(it, 11) }) + 8f, 15f * lines.size, lines)
}

/** Each path in [points] runs from the lower rank number to the higher one. [turned] marks a reversed arrow. */
internal class Ranked(val rank: IntArray, val turned: BooleanArray, val seq: IntArray, val points: List<IntArray>, val ranks: Int)

private const val MAX_POINTS = 25_000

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
