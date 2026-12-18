package j3.ui

import j3.ui.kit.KitColor
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSizes
import j3.ui.kit.KitSpace

/** What a set of choices is drawn as: see [choiceControl]. */
enum class Control { TEXT, TABS, SELECT }

/**
 * The control for [count] choices. A select is the last resort: one choice (or none) is plain text, two to four fixed
 * choices that [fits] are underlined tabs ([TabWord]), all of them on show, and a select is left for five or more,
 * for a list that [grows] (projects, branches, models), and for a row with no room for the tabs.
 */
fun choiceControl(count: Int, grows: Boolean, fits: Boolean): Control = when {
  count <= 1 -> Control.TEXT
  !grows && count <= 4 && fits -> Control.TABS
  else -> Control.SELECT
}

/** The space inside the field around its value, in px at 100 %: room for the chevron at the end. */
data class SelectPadding(val start: Int, val end: Int, val vertical: Int)

/** The list of a select: a rounded popup with padding, rows with rounded corners, [chosenGround] under the row the pointer or the keys are on. Colours as `0xRRGGBB`. */
data class SelectList(
  val ground: Int, val line: Int, val radius: Int, val padding: Int, val rowRadius: Int,
  val chosenGround: Int, val chosenText: Int, val hoverGround: Int, val text: Int,
)

/**
 * The look of every select of j3, for the Compose one and the Swing one alike: the field's [ground], its [line] of
 * [lineWidth], the 2 px accent [ring] with keyboard focus (null without), the value's [text], the [chevron], the
 * corner [radius], the [padding], and its [list]. Colours as `0xRRGGBB`; sizes in px at 100 %.
 */
data class SelectLook(
  val ground: Int?, val line: Int?, val lineWidth: Int, val ring: Int?, val ringWidth: Int,
  val text: Int, val chevron: Int, val radius: Int, val padding: SelectPadding, val list: SelectList,
)

/**
 * The look of a select that is [focused] by the keyboard, [open], [enabled], showing a [placeholder] or a value, in
 * the theme that is [dark] or light. As the user decided on 2026-12-01: the value as text and a chevron after it,
 * with no pill outline and no ground; the list opens under it.
 */
fun selectLook(focused: Boolean, open: Boolean, enabled: Boolean, placeholder: Boolean, dark: Boolean): SelectLook {
  fun of(token: KitColor) = token.of(dark)
  val list = SelectList(
    ground = of(KitColor.SurfaceIsland), line = of(KitColor.Border), radius = KitRadius.popup, padding = KitSpace.s1, rowRadius = KitRadius.control,
    chosenGround = of(KitColor.Selection), chosenText = of(KitColor.Ink), hoverGround = of(KitColor.SurfaceControl), text = of(KitColor.Ink),
  )
  return SelectLook(
    // A select is its value and a chevron: no ground and no outline, closed or open. Only the keyboard draws a ring.
    ground = null,
    line = null,
    lineWidth = 1,
    ring = of(KitColor.FocusRing).takeIf { focused && enabled },
    ringWidth = KitSpace.s0_5,
    text = of(when {
      !enabled -> KitColor.InkSubtle
      placeholder -> KitColor.InkMuted
      else -> KitColor.Ink
    }),
    chevron = of(if (enabled) KitColor.InkMuted else KitColor.InkSubtle),
    radius = KitRadius.card,
    padding = SelectPadding(start = KitSpace.s1_5, end = KitSpace.s1_5, vertical = KitSizes.ROW_ROOM / 2),
    list = list,
  )
}

/** The width of the list of a select whose field is [field] wide and whose rows need [content]: never narrower than the field. */
fun popupWidth(field: Int, content: Int): Int = maxOf(field, content)

/** The words of a select in each state on the ground they stand on, in the theme that is [dark] or light: for the states sheet and its test. */
fun selectInks(dark: Boolean): List<Ink> {
  fun field(name: String, enabled: Boolean = true, placeholder: Boolean = false, limit: Double = TEXT_CONTRAST): Ink {
    val look = selectLook(focused = false, open = false, enabled = enabled, placeholder = placeholder, dark = dark)
    return Ink(name, look.text, look.ground ?: KitColor.SurfaceIsland.of(dark), limit)
  }
  val list = selectLook(focused = false, open = true, enabled = true, placeholder = false, dark = dark).list
  return listOf(
    field("select value"), field("select placeholder", placeholder = true, limit = QUIET_CONTRAST), field("select that is off", enabled = false),
    Ink("row of a select", list.text, list.ground), Ink("row of a select under the pointer", list.text, list.hoverGround),
    Ink("chosen row of a select", list.chosenText, list.chosenGround),
  )
}

/** A key that moves in the list of a select. */
enum class ListKey { UP, DOWN, HOME, END }

/** The row after [key] from [current] (-1 for none) in a list of [count] rows; it stops at the ends. -1 for an empty list. */
fun listMove(current: Int, count: Int, key: ListKey): Int {
  if (count <= 0) return -1
  return when (key) {
    ListKey.UP -> (current - 1).coerceIn(0, count - 1)
    ListKey.DOWN -> (current + 1).coerceIn(0, count - 1)
    ListKey.HOME -> 0
    ListKey.END -> count - 1
  }
}

/** The first row after [from] whose label begins with [typed], ignoring case, round the end of the list; -1 for none. */
fun typeToFind(labels: List<String>, typed: String, from: Int): Int {
  if (typed.isEmpty() || labels.isEmpty()) return -1
  for (step in 1..labels.size) {
    val at = Math.floorMod(from + step, labels.size)
    if (labels[at].startsWith(typed, ignoreCase = true)) return at
  }
  return -1
}

/** A row of a popup as it is drawn: its [ground] (null for none) and the colour of its [text], as `0xRRGGBB`. */
data class PopupRowLook(val ground: Int?, val text: Int)

/**
 * A row of a popup that lists actions, drawn as a row of a select's list ([SelectList]): the row [under] the
 * pointer or the keys filled, and no other; the [chosen] row has a tick at its end. A row that is off has no ground.
 */
fun popupRowLook(chosen: Boolean, under: Boolean, enabled: Boolean, dark: Boolean): PopupRowLook {
  val list = selectLook(focused = false, open = true, enabled = true, placeholder = false, dark = dark).list
  return when {
    !enabled -> PopupRowLook(null, KitColor.InkSubtle.of(dark))
    // Only the row under the pointer or the keys is filled: the chosen row is told by its tick ([endTick]), so two rows never look selected.
    under -> PopupRowLook(list.chosenGround, list.chosenText)
    else -> PopupRowLook(null, list.text)
  }
}

/** Whether a row has a tick at its end: the chosen row of a list of which one row is chosen. Where several can be ticked ([multi]) the tick stands before the words ([rowPicture]). */
fun endTick(multi: Boolean, chosen: Boolean): Boolean = chosen && !multi

/** A row of the [list] of a select: as a row of a popup ([popupRowLook]), the ground for the row [under] the keys or the pointer, never for being [chosen]. */
@Suppress("UNUSED_PARAMETER")
fun listRowLook(chosen: Boolean, under: Boolean, list: SelectList): PopupRowLook =
  if (under) PopupRowLook(list.chosenGround, list.chosenText) else PopupRowLook(null, list.text)

/**
 * A row of a menu as the board `RowMenu` draws it: [padX] and [padY] inside the row, corners of [rowRadius]; a
 * separator is a [line] with [linePad] above and below it, as wide as the rows.
 */
data class MenuLook(val padX: Int, val padY: Int, val rowRadius: Int, val linePad: Int, val line: Int) {
  /** How high a separator is above the row it belongs to. */
  val above: Int get() = linePad + line + linePad
}

val MENU_LOOK = MenuLook(padX = KitSpace.s2, padY = KitSpace.s1, rowRadius = KitRadius.control, linePad = KitSpace.s1, line = 1)

/** What stands before the words of a row. */
enum class RowPicture { NONE, OWN, TICK, TICK_ROOM, LINE }

/**
 * The picture before a row's words. Where several rows can be ticked ([multi]) a tick says which, and the others
 * keep its room. Group headings keep their own icons. Elsewhere a row that can be ticked ([toggle]) has none: its ground says that it is chosen. Any
 * other row has its [own] picture, when it has one that is a picture: the platform gives a row beside rows that
 * can be ticked an empty one as wide as a tick ([ownEmpty]), which would set its words in from the others'.
 */
fun rowPicture(multi: Boolean, chosen: Boolean, toggle: Boolean, own: Boolean, ownEmpty: Boolean, line: Boolean = false): RowPicture = when {
  multi && !toggle && own && !ownEmpty -> RowPicture.OWN
  multi -> if (chosen) RowPicture.TICK else RowPicture.TICK_ROOM
  line -> RowPicture.LINE
  toggle || !own || ownEmpty -> RowPicture.NONE
  else -> RowPicture.OWN
}

/** Where the ground of a row stands in its cell, as top and height: under what is [above] it, to the cell's end. */
fun rowGround(cellHeight: Int, above: Int): IntArray = intArrayOf(above, maxOf(cellHeight - above, 0))

internal fun popupHint(enabled: Boolean, selected: Boolean): KitColor = when {
  !enabled -> KitColor.InkSubtle
  selected -> KitColor.InkOnSelectionMuted
  else -> KitColor.InkMuted
}

/** The words of a popup that lists actions on the ground they stand on, in the theme that is [dark] or light: for the states sheet and its test. */
fun popupInks(dark: Boolean): List<Ink> {
  val list = selectLook(focused = false, open = true, enabled = true, placeholder = false, dark = dark).list
  fun row(name: String, chosen: Boolean = false, under: Boolean = false, enabled: Boolean = true): Ink =
    popupRowLook(chosen, under, enabled, dark).let { Ink(name, it.text, it.ground ?: list.ground) }
  fun of(token: KitColor) = token.of(dark)
  return listOf(
    row("row of a popup"), row("row of a popup under the pointer", under = true), row("chosen row of a popup", chosen = true),
    row("row of a popup that is off", enabled = false),
    Ink("heading in a popup", of(KitColor.InkMuted), list.ground), Ink("key of a row of a popup", of(KitColor.InkMuted), list.ground),
    Ink("key of a row of a popup under the pointer", of(KitColor.InkOnSelectionMuted), list.chosenGround), Ink("key of the chosen row of a popup", of(KitColor.InkOnSelectionMuted), list.chosenGround),
  )
}

/** A key pressed on a select that is closed and has the keyboard. */
enum class ClosedKey { OPEN, UP, DOWN, HOME, END }

/** The [ClosedKey] of the AWT key [code]; null for a key that is not one. */
fun closedKey(code: Int): ClosedKey? = when (code) {
  java.awt.event.KeyEvent.VK_ENTER, java.awt.event.KeyEvent.VK_SPACE -> ClosedKey.OPEN
  java.awt.event.KeyEvent.VK_UP -> ClosedKey.UP
  java.awt.event.KeyEvent.VK_DOWN -> ClosedKey.DOWN
  java.awt.event.KeyEvent.VK_HOME -> ClosedKey.HOME
  java.awt.event.KeyEvent.VK_END -> ClosedKey.END
  else -> null
}

/**
 * The row the list of a closed select opens at for [key], with the row [current] chosen (-1 for none) among [count]:
 * every key opens the list, and nothing is picked before Enter. -1 for an empty list.
 */
fun rowOnOpen(current: Int, count: Int, key: ClosedKey): Int = when {
  count <= 0 -> -1
  key == ClosedKey.HOME -> 0
  key == ClosedKey.END -> count - 1
  current in 0 until count -> current
  // Nothing is chosen: the list is entered from the end the key comes from.
  key == ClosedKey.UP -> count - 1
  else -> 0
}

/** The row the list of a closed select opens at when [typed] was typed on it: the first that begins with it, the chosen row first. */
fun rowOnTyped(labels: List<String>, typed: Char, current: Int): Int {
  val chosen = current.takeIf { it in labels.indices }
  return typeToFind(labels.map { it.trimStart() }, typed.toString(), (chosen ?: 0) - 1).takeIf { it >= 0 } ?: rowOnOpen(current, labels.size, ClosedKey.OPEN)
}

/**
 * The headings drawn above the row [index] of a popup: the [title] of the popup above its first row, then the
 * heading of the separator above the row. The title is a heading on the ground of the list, not a band of its own.
 */
fun headingsAbove(index: Int, title: String?, separator: String?): List<String> =
  listOfNotNull(title?.takeIf { index == 0 && it.isNotBlank() }, separator?.takeIf { it.isNotEmpty() })

/**
 * Whether a click at [y] from the top of a row's cell is on what stands above the row: its headings and its line,
 * [above] high. That part is no row: a click on it chooses nothing.
 */
fun aboveRow(y: Int, above: Int): Boolean = y in 0 until above

/** How long after a letter the next one goes on with the same word, in a list that is searched by typing. */
const val TYPE_AHEAD_MS = 700L

/**
 * The word a list is searched for after [letter] was typed at [now]: it goes on with [typed], typed last at
 * [typedAt], when that was less than [TYPE_AHEAD_MS] ago, and is a new word after a pause.
 */
fun typedWord(typed: String, typedAt: Long, letter: Char, now: Long): String = (if (now - typedAt in 0 until TYPE_AHEAD_MS) typed else "") + letter

/** How a list opens: the [key] that opened it, or the letter [typed] on the closed select. */
data class OpenHow(val key: ClosedKey, val typed: Char?)

/** How the next list opens, said by the closed select that was given a key and taken once by the list. For the UI thread. */
class Opening {
  var next: OpenHow? = null

  fun take(): OpenHow? = next.also { next = null }
}
