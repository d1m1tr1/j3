package j3.diagram

/** Each life line starts at [x] below a box of [boxW] by [boxH]. All boxes have the same height. */
internal class Columns(val x: FloatArray, val boxW: FloatArray, val boxH: Float, val names: List<List<String>>)

/** A message number belongs to the first line of the text. */
private fun Message.caption(number: Int?) = if (number == null) text else "$number. $text"

private fun Measure.widest(text: String): Float = text.lineSequence().maxOf { width(it, SECONDARY_SIZE) }

/** Keep the initial gaps between boxes. Increase the distances in step order when a message or note needs more room. */
internal fun columns(diagram: Sequence, measure: Measure): Columns {
  val names = diagram.participants.map { wrap(it.name, BODY_SIZE, measure) }
  val boxW = FloatArray(names.size) { i ->
    val width = names[i].maxOf { measure.width(it, BODY_SIZE) }
    maxOf(100f, width + 28) + if (diagram.participants[i].actor) 16 else 0
  }
  val boxH = (names.maxOfOrNull { it.size } ?: 1) * lineHeight(BODY_SIZE) + 12
  val gaps = FloatArray((names.size - 1).coerceAtLeast(0)) { (boxW[it] + boxW[it + 1]) / 2 + 60 }

  fun grow(index: Int, width: Float) {
    if (index in gaps.indices) gaps[index] = maxOf(gaps[index], width)
  }

  fun span(a: Int, b: Int, width: Float) {
    val first = minOf(a, b)
    val last = maxOf(a, b)
    var available = 0f
    for (i in first until last) available += gaps[i]
    if (available >= width) return
    val extra = (width - available) / (last - first)
    for (i in first until last) gaps[i] += extra
  }

  var number = 0
  for (step in diagram.steps) {
    when (step) {
      is Message -> {
        val width = measure.widest(step.caption(if (diagram.numbered) ++number else null))
        if (step.from == step.to) grow(step.from, width + 48)
        else span(step.from, step.to, width + 34)
      }
      is Note -> {
        val width = measure.widest(step.text)
        when (step.place) {
          NotePlace.LEFT -> grow(step.a - 1, width + 40)
          NotePlace.RIGHT -> grow(step.a, width + 40)
          NotePlace.OVER -> if (step.a == step.b) {
            grow(step.a - 1, (width + 40) / 2)
            grow(step.a, (width + 40) / 2)
          }
          else span(step.a, step.b, width)
        }
      }
      is Activate, is Open, is Divide, Close -> Unit
    }
  }

  val x = FloatArray(names.size)
  if (x.isNotEmpty()) x[0] = boxW[0] / 2
  for (i in gaps.indices) x[i + 1] = x[i] + gaps[i]
  return Columns(x, boxW, boxH, names)
}

/** The position of one step. [line] is the arrow, the top of a note or a frame line. */
internal class Row(
  val top: Float, val line: Float, val height: Float,
  val left: Float = 0f, val right: Float = 0f, val lines: List<String> = emptyList(),
)

private const val STEP_LINE = 17f

private fun Sequence.boxTop(): Float = if (title == null) 0f else 28f

internal fun rows(diagram: Sequence, columns: Columns, measure: Measure, stop: Stop = Stop { false }): List<Row> {
  var top = diagram.boxTop() + columns.boxH + 4
  var number = 0
  var previousArrow: Float? = null
  val x = columns.x
  return diagram.steps.map { step ->
    stop.check()
    val row = when (step) {
      is Message -> {
        val lines = step.caption(if (diagram.numbered) ++number else null).lines()
        val textHeight = STEP_LINE * lines.size
        val from = x[step.from]
        val to = x[step.to]
        if (step.from == step.to) {
          val width = lines.maxOf { measure.width(it, SECONDARY_SIZE) }
          Row(top, top + 10, maxOf(textHeight, 16f) + 20, from, from + 36 + width, lines)
        }
        else Row(top, top + textHeight + 9, textHeight + 13, minOf(from, to), maxOf(from, to), lines)
      }
      is Note -> {
        val textWidth = measure.widest(step.text) + 20
        val a = x[step.a]
        val b = x[step.b]
        val width = when (step.place) {
          NotePlace.OVER -> maxOf(textWidth, if (step.a == step.b) 60f else kotlin.math.abs(a - b) + 20)
          NotePlace.LEFT, NotePlace.RIGHT -> textWidth
        }
        val left = when (step.place) {
          NotePlace.OVER -> (a + b - width) / 2
          NotePlace.LEFT -> a - width - 10
          NotePlace.RIGHT -> a + 10
        }
        val lines = step.text.lines()
        Row(top, top + 6, STEP_LINE * lines.size + 25, left, left + width, lines)
      }
      is Open, is Divide -> Row(top, top + 4, 22f)
      Close -> Row(top, top + 4, 8f)
      is Activate -> Row(top, previousArrow ?: top, 0f)
    }
    if (step is Message) previousArrow = row.line
    top += row.height
    row
  }
}

internal data class Bar(val who: Int, val level: Int, val from: Float, val to: Float)

/** Arrow endpoints and bars from the same walk. Each endpoint uses the active level at that step. */
internal class Activations(val bars: List<Bar>, val fromX: FloatArray, val toX: FloatArray)

private fun lifeEnd(diagram: Sequence, columns: Columns, rows: List<Row>): Float =
  (rows.lastOrNull()?.let { it.top + it.height } ?: (diagram.boxTop() + columns.boxH + 4)) + 10

internal fun bars(diagram: Sequence, columns: Columns, rows: List<Row>, stop: Stop = Stop { false }): Activations {
  val end = lifeEnd(diagram, columns, rows)
  val result = ArrayList<Bar>()
  val active = Array(columns.x.size) { ArrayDeque<Int>() }
  val fromX = FloatArray(rows.size)
  val toX = FloatArray(rows.size)
  fun change(who: Int, on: Boolean, line: Float) {
    val stack = active[who]
    if (on) {
      result.add(Bar(who, stack.size, line, end))
      stack.addLast(result.lastIndex)
    }
    else {
      val index = stack.removeLast()
      result[index] = result[index].copy(to = line)
    }
  }
  fun endpoint(who: Int, other: Int): Float {
    val level = active[who].size - 1
    val x = columns.x[who]
    if (level < 0) return x
    return x + 4 * level + if (other >= who) 5 else -5
  }
  for ((i, step) in diagram.steps.withIndex()) {
    stop.check()
    val line = rows[i].line
    when (step) {
      is Activate -> change(step.who, step.on, line)
      is Message -> {
        fromX[i] = endpoint(step.from, step.to)
        if (step.on) change(step.to, true, line)
        if (step.off) change(step.from, false, line)
        toX[i] = endpoint(step.to, step.from)
      }
      is Open, is Divide, is Note, Close -> Unit
    }
  }
  return Activations(result, fromX, toX)
}

private fun frameWords(word: String, text: String): String =
  if (word == "rect") "" else "$word $text".trimEnd().replace('\n', ' ')

internal class Frame(
  val depth: Int, val top: Float, val bottom: Float, val left: Float, val right: Float,
  val word: String, val text: String, val dividers: List<Pair<Float, String>>,
) {
  val label = frameWords(word, text)
}

/** A frame grows to include each step and each inner frame as it closes. */
private class PendingFrame(val start: Open, val top: Float, val index: Int) {
  val dividers = ArrayList<Pair<Float, String>>()
  var left = Float.POSITIVE_INFINITY
  var right = Float.NEGATIVE_INFINITY

  fun include(a: Float, b: Float) {
    left = minOf(left, a, b)
    right = maxOf(right, a, b)
  }

  fun finish(depth: Int, bottom: Float, columns: Columns, measure: Measure): Frame {
    if (!left.isFinite()) include(columns.x.firstOrNull() ?: 0f, columns.x.lastOrNull() ?: 0f)
    val caption = frameWords(start.word, start.text)
    val widest = maxOf(measure.widest(caption), dividers.maxOfOrNull { measure.widest(it.second) } ?: 0f)
    return Frame(depth, top, bottom, left - 10, maxOf(right + 10, left - 10 + widest + 16), start.word, start.text, dividers)
  }
}

internal fun frames(
  diagram: Sequence, columns: Columns, rows: List<Row>, active: Activations, measure: Measure, stop: Stop = Stop { false },
): List<Frame> {
  val open = ArrayDeque<PendingFrame>()
  val result = ArrayList<Frame?>()
  for ((i, step) in diagram.steps.withIndex()) {
    stop.check()
    val row = rows[i]
    when (step) {
      is Open -> {
        open.addLast(PendingFrame(step, row.line, result.size))
        result.add(null)
      }
      is Divide -> open.last().dividers.add(row.line to frameWords(step.word, step.text))
      Close -> {
        val pending = open.removeLast()
        val frame = pending.finish(open.size, row.line, columns, measure)
        result[pending.index] = frame
        open.lastOrNull()?.include(frame.left, frame.right)
      }
      is Note -> open.lastOrNull()?.include(row.left, row.right)
      is Message -> {
        val frame = open.lastOrNull() ?: continue
        frame.include(active.fromX[i], active.toX[i])
        frame.include(row.left, row.right)
        if (step.from == step.to) frame.include(row.left, row.right + maxOf(active.fromX[i], active.toX[i]) - row.left)
      }
      is Activate -> Unit
    }
  }
  return result.requireNoNulls()
}
