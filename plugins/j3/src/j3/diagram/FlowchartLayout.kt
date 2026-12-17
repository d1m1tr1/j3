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
