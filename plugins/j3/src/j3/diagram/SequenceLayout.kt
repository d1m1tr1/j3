package j3.diagram

/** Each life line starts at [x] below a box of [boxW] by [boxH]. All boxes have the same height. */
internal class Columns(
  val x: FloatArray, val boxW: FloatArray, val boxH: Float, val names: List<List<String>>, val noteShift: FloatArray,
)

private const val BAR_SHIFT = 4f

/** A message number belongs to the first line of the text. */
private fun Message.caption(number: Int?) = if (number == null) text else "$number. $text"

private fun Measure.widest(text: String): Float = text.lineSequence().maxOf { width(it, SECONDARY_SIZE) }

/** Keep the initial gaps between boxes. Increase the distances in step order when a message or note needs more room. */
internal fun columns(diagram: Sequence, measure: Measure, stop: Stop = Stop { false }): Columns {
  val names = diagram.participants.map {
    stop.check()
    wrap(it.name, BODY_SIZE, measure)
  }
  val boxW = FloatArray(names.size) { i ->
    val width = names[i].maxOf { measure.width(it, BODY_SIZE) }
    maxOf(100f, width + 28) + if (diagram.participants[i].actor) 16 else 0
  }
  val boxH = (names.maxOfOrNull { it.size } ?: 1) * lineHeight(BODY_SIZE) + 12
  val gaps = FloatArray((names.size - 1).coerceAtLeast(0)) { (boxW[it] + boxW[it + 1]) / 2 + 60 }
  val depth = IntArray(names.size)
  val furthest = FloatArray(names.size)
  val noteShift = FloatArray(diagram.steps.size)
  fun offset(who: Int) = (depth[who] - 1).coerceAtLeast(0) * BAR_SHIFT
  fun change(who: Int, on: Boolean) {
    depth[who] += if (on) 1 else -1
    furthest[who] = maxOf(furthest[who], offset(who))
  }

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
  for ((i, step) in diagram.steps.withIndex()) {
    stop.check()
    when (step) {
      is Message -> {
        if (step.on) change(step.to, true)
        if (step.off) change(step.from, false)
        val width = measure.widest(step.caption(if (diagram.numbered) ++number else null))
        if (step.from == step.to) grow(step.from, width + 48)
        else span(step.from, step.to, width + 34)
      }
      is Note -> {
        val width = measure.widest(step.text)
        when (step.place) {
          NotePlace.LEFT -> grow(step.a - 1, width + 40)
          NotePlace.RIGHT -> {
            noteShift[i] = offset(step.a)
            grow(step.a, width + 40)
          }
          NotePlace.OVER -> if (step.a == step.b) {
            grow(step.a - 1, (width + 40) / 2)
            grow(step.a, (width + 40) / 2)
          }
          else span(step.a, step.b, width)
        }
      }
      is Activate -> change(step.who, step.on)
      is Open, is Divide, Close -> Unit
    }
  }

  val x = FloatArray(names.size)
  if (x.isNotEmpty()) x[0] = boxW[0] / 2
  // Each message stays centred between the life lines. Give each half room for the deepest bar on the left.
  for (i in gaps.indices) x[i + 1] = x[i] + gaps[i] + 2 * furthest[i]
  return Columns(x, boxW, boxH, names, noteShift)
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
  return diagram.steps.mapIndexed { i, step ->
    stop.check()
    val row = when (step) {
      is Message -> {
        val lines = step.caption(if (diagram.numbered) ++number else null).lines()
        val textHeight = STEP_LINE * lines.size
        val from = x[step.from]
        val to = x[step.to]
        if (step.from == step.to) {
          val width = lines.maxOf { measure.width(it, SECONDARY_SIZE) }
          val height = maxOf(textHeight, 16f) + 20
          val line = if (lines.size == 1) top + 10 else top + height / 2 - 8
          Row(top, line, height, from, from + 36 + width, lines)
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
          NotePlace.RIGHT -> a + 10 + columns.noteShift[i]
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
    return x + BAR_SHIFT * level + if (other >= who) 5 else -5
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

private fun MutableList<DrawItem>.dashedLine(x: Float, y: Float, endX: Float, endY: Float) {
  add(DrawItem.Line(listOf(x, y, endX, endY), 0f, Tone.NODE_LINE, 1f, 4f, 4f, Head.NONE, Head.NONE))
}

private fun MutableList<DrawItem>.centredLines(lines: List<String>, x: Float, y: Float, size: Int, spacing: Float) {
  for ((i, text) in lines.withIndex()) {
    add(DrawItem.Words(text, x, y + (i - lines.lastIndex / 2f) * spacing, size, Tone.TEXT, Anchor.MIDDLE))
  }
}

/** Draw the frames in opening order, with the dividers inside each frame. */
private fun MutableList<DrawItem>.drawFrames(frames: List<Frame>, dx: Float, stop: Stop) {
  for (frame in frames) {
    stop.check()
    val left = frame.left + dx
    val right = frame.right + dx
    add(DrawItem.Box(left, frame.top + 2, right - left, frame.bottom - frame.top, 4f, null, Tone.NODE_LINE))
    if (frame.label.isNotEmpty()) add(DrawItem.Words(frame.label, left + 8, frame.top + 11, SECONDARY_SIZE, Tone.DIM, Anchor.START))
    for ((y, text) in frame.dividers) {
      dashedLine(left, y + 2, right, y + 2)
      add(DrawItem.Words(text, left + 8, y + 11, SECONDARY_SIZE, Tone.DIM, Anchor.START))
    }
  }
}

/** Return a drawing with two units of space around the whole diagram, including notes outside the life lines. */
fun layoutSequence(diagram: Sequence, measure: Measure, stop: Stop = Stop { false }): Drawing {
  stop.check()
  val columns = columns(diagram, measure, stop)
  val rows = rows(diagram, columns, measure, stop)
  val active = bars(diagram, columns, rows, stop)
  val frames = frames(diagram, columns, rows, active, measure, stop)
  val title = diagram.title?.replace('\n', ' ')
  val top = diagram.boxTop() + 2
  val x = columns.x
  val end = lifeEnd(diagram, columns, rows) + 2
  var left = 0f
  var right = if (x.isEmpty()) 0f else x.last() + columns.boxW.last() / 2
  for (frame in frames) {
    left = minOf(left, frame.left)
    right = maxOf(right, frame.right)
  }
  for (bar in active.bars) right = maxOf(right, x[bar.who] + BAR_SHIFT * bar.level + 5)
  for ((i, step) in diagram.steps.withIndex()) {
    stop.check()
    val row = rows[i]
    left = minOf(left, row.left)
    right = maxOf(right, row.right)
    if (step is Message && step.from == step.to) {
      right = maxOf(right, maxOf(active.fromX[i], active.toX[i]) + (row.right - row.left))
    }
  }
  val width = maxOf(right - left, title?.let { measure.width(it, BODY_SIZE) } ?: 0f) + 4
  val dx = (width - (right - left)) / 2 - left
  val items = buildList<DrawItem> {
    drawFrames(frames, dx, stop)
    for (at in x) dashedLine(at + dx, top + columns.boxH, at + dx, end)
    for (bar in active.bars) {
      stop.check()
      add(DrawItem.Box(x[bar.who] + dx + BAR_SHIFT * bar.level - 5, bar.from + 2, 10f, bar.to - bar.from, 2f, Tone.NODE, Tone.NODE_LINE))
    }
    val captions = ArrayList<DrawItem.Words>()
    for ((i, step) in diagram.steps.withIndex()) {
      stop.check()
      if (step !is Message) continue
      val row = rows[i]
      val y = row.line + 2
      val from = active.fromX[i] + dx
      val to = active.toX[i] + dx
      val loop = step.from == step.to
      val side = maxOf(from, to) + 30
      val points = if (loop) listOf(from, y, side, y, side, y + 16, to, y + 16) else listOf(from, y, to, y)
      add(DrawItem.Line(points, if (loop) 6f else 0f, Tone.EDGE, 1.3f, if (step.dashed) 5f else 0f, if (step.dashed) 4f else 0f,
                        step.head, Head.NONE))
      for ((index, line) in row.lines.withIndex()) {
        if (loop) {
          val centre = y + 8 + (index - row.lines.lastIndex / 2f) * STEP_LINE
          captions.add(DrawItem.Words(line, side + 6, centre, SECONDARY_SIZE, Tone.TEXT, Anchor.START))
        }
        else {
          val centre = y - 13.5f - (row.lines.lastIndex - index) * STEP_LINE
          captions.add(DrawItem.Words(line, (row.left + row.right) / 2 + dx, centre, SECONDARY_SIZE, Tone.TEXT, Anchor.MIDDLE))
        }
      }
    }
    for ((i, step) in diagram.steps.withIndex()) {
      if (step !is Note) continue
      stop.check()
      val row = rows[i]
      val h = row.height - 12
      add(DrawItem.Box(row.left + dx, row.line + 2, row.right - row.left, h, 6f, Tone.NOTE, Tone.NOTE_LINE))
      centredLines(row.lines, (row.left + row.right) / 2 + dx, row.line + 2 + h / 2, SECONDARY_SIZE, STEP_LINE)
    }
    for ((i, participant) in diagram.participants.withIndex()) {
      stop.check()
      val start = x[i] + dx - columns.boxW[i] / 2
      val centre = top + columns.boxH / 2
      add(DrawItem.Box(start, top, columns.boxW[i], columns.boxH, 8f, Tone.NODE, Tone.NODE_LINE))
      if (participant.actor) add(DrawItem.Figure(start + 14, centre, Tone.TEXT))
      val nameX = x[i] + dx + if (participant.actor) 8 else 0
      centredLines(columns.names[i], nameX, centre, BODY_SIZE, lineHeight(BODY_SIZE))
    }
    addAll(captions)
    if (title != null) add(DrawItem.Words(title, width / 2, 2 + lineHeight(BODY_SIZE) / 2, BODY_SIZE, Tone.TEXT, Anchor.MIDDLE))
  }
  val height = when {
    x.isNotEmpty() -> end + 2
    rows.isNotEmpty() -> rows.last().let { it.top + it.height + 4 }
    title != null -> lineHeight(BODY_SIZE) + 4
    else -> 4f
  }
  return Drawing(width, height, items)
}
