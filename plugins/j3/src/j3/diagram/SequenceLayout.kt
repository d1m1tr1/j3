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
