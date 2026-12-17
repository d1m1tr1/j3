package j3.ui.chat

import j3.diagram.DiagramResult
import j3.diagram.Drawing
import j3.diagram.TOO_LARGE

const val SOURCE = "Source"
const val OPEN = "Open"

data class CardLook(
  val head: String,
  val drawing: Drawing? = null,
  val description: String? = null,
  val tools: Boolean = false,
  val foot: List<String> = emptyList(),
  val footRed: Boolean = false,
)

/** An open fence always shows the source, even if another block has the same text. */
fun cardLook(arriving: Boolean, result: DiagramResult?): CardLook {
  if (arriving || result == null) return CardLook("Diagram")
  return when (result) {
    is DiagramResult.Drawn -> CardLook(result.title, result.drawing, result.description, tools = true)
    is DiagramResult.NotDrawn -> CardLook("Diagram", foot = listOf(result.words))
    is DiagramResult.Mistaken -> CardLook(result.title ?: "Diagram", foot = result.lines, footRed = true)
    is DiagramResult.TooLarge -> CardLook(result.title, foot = listOf(TOO_LARGE))
  }
}

/** Keep a choice by the text of the block while the card is out of view. */
class SourceShown(private val cap: Int = 256) {
  private val entries = LinkedHashMap<String, Unit>(16, 0.75f, true)

  @Synchronized
  fun shown(code: String): Boolean = entries[code] != null

  @Synchronized
  fun set(code: String, shown: Boolean) {
    if (!shown) {
      entries.remove(code)
      return
    }
    entries[code] = Unit
    if (entries.size > cap) entries.remove(entries.keys.first())
  }
}

internal val SourceChoices = SourceShown()

private const val MIN_SCALE = 0.5f

fun fitScale(width: Float, room: Float): Float =
  if (width <= room || room <= 0f) 1f else (room / width).coerceAtLeast(MIN_SCALE)

/** Compare at the smallest scale to avoid a scroll bar from rounding at an exact fit. */
fun scrolls(width: Float, room: Float): Boolean = room > 0f && width * MIN_SCALE > room
