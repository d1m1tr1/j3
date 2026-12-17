package j3.diagram

import kotlin.math.min
import kotlin.math.sqrt

/**
 * The colour of a drawn item, by its role. A painter maps each ink to a colour of the theme. [Tone] holds the roles
 * of Mermaid's drawings. PlantUML adds inks of its own.
 */
interface DiagramInk

/** The roles of colour in a drawing. The painters map them to the kit's tokens. */
enum class Tone : DiagramInk { NODE, NODE_LINE, EDGE, NOTE, NOTE_LINE, GROUP, GROUND, TEXT, DIM }

/** The end of a line: none, a filled arrow, an open arrow, a cross, or a small circle. */
enum class Head { NONE, ARROW, OPEN, CROSS, CIRCLE }

/** Where a line of text stands at its x: begins there, or has its middle there. */
enum class Anchor { START, MIDDLE }

/** The text size of node text and participant names, in units. It is the kit's `body` style (13 on a line of 18). */
const val BODY_SIZE = 13

/**
 * The text size of edge labels, group titles, messages and notes, in units. It is the kit's `secondary` style (12 on
 * a line of 16). The design system keeps 11 for badges only, so no text of a drawing is smaller.
 */
const val SECONDARY_SIZE = 12

/**
 * A diagram as a list of items to draw, in units. One unit is 1 sp in a card. Both painters draw the same list. The
 * list is made once for a text and a measurer. A painter does not move, wrap or cut anything in it.
 */
data class Drawing(val width: Float, val height: Float, val items: List<DrawItem>)

/** One thing to draw. Every number is in units. */
sealed interface DrawItem {
  /** A box with rounded corners of [corner]. Its line is 1 wide. A null [fill] or [line] is not drawn. */
  data class Box(val x: Float, val y: Float, val w: Float, val h: Float, val corner: Float, val fill: DiagramInk?, val line: DiagramInk?) : DrawItem

  /** A diamond centred on [cx], [cy], [w] wide and [h] high. */
  data class Diamond(val cx: Float, val cy: Float, val w: Float, val h: Float, val fill: DiagramInk, val line: DiagramInk) : DrawItem

  /** A circle centred on [cx], [cy] with the radius [r]. */
  data class Circle(val cx: Float, val cy: Float, val r: Float, val fill: DiagramInk, val line: DiagramInk) : DrawItem

  /**
   * A line through [points] (x, y, x, y, …), with its inner corners rounded by [corner] ([roundedPath]). [dash] 0 is a
   * solid line, else dashes of [dash] with gaps of [gap]. [head] is at the last point, [tail] at the first.
   */
  data class Line(
    val points: List<Float>,
    val corner: Float,
    val tone: DiagramInk,
    val width: Float,
    val dash: Float,
    val gap: Float,
    val head: Head,
    val tail: Head,
  ) : DrawItem

  /** One line of [text] at [size]. [y] is the middle of the line. [anchor] says what of the line stands at [x]. */
  data class Words(val text: String, val x: Float, val y: Float, val size: Int, val tone: DiagramInk, val anchor: Anchor) : DrawItem

  /** The small figure of an actor, 12 wide and 16 high, centred on [cx], [cy]. */
  data class Figure(val cx: Float, val cy: Float, val tone: DiagramInk) : DrawItem
}

/** A step of a path: a move, a straight line, or a quadratic curve with the control point [cx], [cy]. */
sealed interface PathStep {
  data class Move(val x: Float, val y: Float) : PathStep
  data class To(val x: Float, val y: Float) : PathStep
  data class Curve(val cx: Float, val cy: Float, val x: Float, val y: Float) : PathStep
}

/**
 * The path through [points] (x, y, x, y, …). At each inner point the line stops `r` before it and curves to `r` after
 * it, with the point as the control point. `r` is [corner], and at most half of the shorter of the two segments. A
 * point equal to the one before it is left out.
 */
fun roundedPath(points: List<Float>, corner: Float): List<PathStep> {
  val xs = ArrayList<Float>(points.size / 2)
  val ys = ArrayList<Float>(points.size / 2)
  var index = 0
  while (index + 1 < points.size) {
    val x = points[index]
    val y = points[index + 1]
    if (xs.isEmpty() || xs.last() != x || ys.last() != y) {
      xs.add(x)
      ys.add(y)
    }
    index += 2
  }
  if (xs.isEmpty()) return emptyList()
  val steps = ArrayList<PathStep>(xs.size * 2)
  steps.add(PathStep.Move(xs[0], ys[0]))
  for (i in 1 until xs.size - 1) {
    val inX = xs[i] - xs[i - 1]
    val inY = ys[i] - ys[i - 1]
    val outX = xs[i + 1] - xs[i]
    val outY = ys[i + 1] - ys[i]
    val inLength = sqrt(inX * inX + inY * inY)
    val outLength = sqrt(outX * outX + outY * outY)
    val r = min(corner, min(inLength, outLength) / 2)
    if (r <= 0f) {
      steps.add(PathStep.To(xs[i], ys[i]))
      continue
    }
    steps.add(PathStep.To(xs[i] - inX / inLength * r, ys[i] - inY / inLength * r))
    steps.add(PathStep.Curve(xs[i], ys[i], xs[i] + outX / outLength * r, ys[i] + outY / outLength * r))
  }
  if (xs.size > 1) steps.add(PathStep.To(xs.last(), ys.last()))
  return steps
}

/** The length and the half width of a head. */
private const val HEAD_LENGTH = 7f
private const val HEAD_HALF = 3.5f

/**
 * The shape of [head] with its tip at [tipX], [tipY], for a line that comes from [fromX], [fromY]. `ARROW`: the three
 * corners of a triangle 7 long and 7 wide, the tip first. `OPEN`: the two strokes of that triangle as one line of
 * three points. `CROSS`: two strokes (four points) across a square of 7 that ends at the tip. `CIRCLE`: the centre
 * and the radius 3.5 of a circle that touches the tip. `NONE`, or a tip equal to its start: empty.
 */
fun headShape(head: Head, tipX: Float, tipY: Float, fromX: Float, fromY: Float): List<Float> {
  val dx = tipX - fromX
  val dy = tipY - fromY
  val length = sqrt(dx * dx + dy * dy)
  if (head == Head.NONE || length == 0f) return emptyList()
  val ux = dx / length
  val uy = dy / length
  // The normal: the direction turned by a quarter.
  val nx = -uy
  val ny = ux
  val backX = tipX - ux * HEAD_LENGTH
  val backY = tipY - uy * HEAD_LENGTH
  return when (head) {
    Head.ARROW -> listOf(tipX, tipY, backX - nx * HEAD_HALF, backY - ny * HEAD_HALF, backX + nx * HEAD_HALF, backY + ny * HEAD_HALF)
    Head.OPEN -> listOf(backX - nx * HEAD_HALF, backY - ny * HEAD_HALF, tipX, tipY, backX + nx * HEAD_HALF, backY + ny * HEAD_HALF)
    Head.CROSS -> listOf(
      backX - nx * HEAD_HALF, backY - ny * HEAD_HALF, tipX + nx * HEAD_HALF, tipY + ny * HEAD_HALF,
      backX + nx * HEAD_HALF, backY + ny * HEAD_HALF, tipX - nx * HEAD_HALF, tipY - ny * HEAD_HALF,
    )
    Head.CIRCLE -> listOf(tipX - ux * HEAD_HALF, tipY - uy * HEAD_HALF, HEAD_HALF)
    Head.NONE -> emptyList()
  }
}

/** The height of one line of text at [size]: the kit's line for its style (13: 18, 12: 16), else in the same ratio. */
fun lineHeight(size: Int): Float = when (size) {
  BODY_SIZE -> 18f
  SECONDARY_SIZE -> 16f
  else -> ((size * 18 + 12) / 13).toFloat()
}

/** The words a screen reader says for a drawing: `Flowchart, 6 boxes, 7 arrows`. */
fun described(kind: DiagramKind, first: Int, second: Int): String = when (kind) {
  DiagramKind.FLOWCHART -> "${kind.title}, ${count(first, "box", "boxes")}, ${count(second, "arrow", "arrows")}"
  DiagramKind.SEQUENCE -> "${kind.title}, ${count(first, "participant", "participants")}, ${count(second, "message", "messages")}"
}

private fun count(n: Int, one: String, many: String): String = "$n ${if (n == 1) one else many}"
