package j3.ui

/** What a set of choices is drawn as: see [choiceControl]. */
enum class Control { TEXT, PILLS, SELECT }

/**
 * The control for [count] choices. A select is the last resort: one choice (or none) is plain text, two to four fixed
 * choices that [fitsAsPills] are pills, and a select is left for five or more, for a list that [grows] (projects,
 * branches, models), and for a row with no room for pills.
 */
fun choiceControl(count: Int, grows: Boolean, fitsAsPills: Boolean): Control = when {
  count <= 1 -> Control.TEXT
  !grows && count <= 4 && fitsAsPills -> Control.PILLS
  else -> Control.SELECT
}

/** The space inside the field around its value, in px at 100 %: room for the chevron at the end. */
data class SelectPadding(val start: Int, val end: Int, val vertical: Int)

/** The list of a select: a rounded popup with padding, rows with rounded corners, the chosen row filled. Colours as `0xRRGGBB`. */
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
  val ground: Int, val line: Int, val lineWidth: Int, val ring: Int?, val ringWidth: Int,
  val text: Int, val chevron: Int, val radius: Int, val padding: SelectPadding, val list: SelectList,
)

/** The ground of a field that takes a choice: the board's `#2B2D30` in the dark theme. */
val FIELD_GROUND = Shade(0xFFFFFF, 0x2B2D30)

/**
 * The look of a select that is [focused] by the keyboard, [open], [enabled], showing a [placeholder] or a value, in
 * the theme that is [dark] or light. As the board draws it: a 1 px line, 6 px corners, the value at the start, a
 * chevron at the end. A select that is off has no fill, as a button that is off, so its words stay readable.
 */
fun selectLook(focused: Boolean, open: Boolean, enabled: Boolean, placeholder: Boolean, dark: Boolean): SelectLook {
  fun of(shade: Shade) = if (dark) shade.dark else shade.light
  val list = SelectList(
    ground = of(J3Palette.panel), line = of(J3Palette.strongLine), radius = 8, padding = 4, rowRadius = 4,
    chosenGround = of(J3Palette.selection), chosenText = of(J3Palette.text), hoverGround = of(J3Palette.hover), text = of(J3Palette.text),
  )
  return SelectLook(
    ground = of(if (enabled) FIELD_GROUND else J3Palette.panel),
    line = of(when {
      !enabled -> J3Palette.line
      open -> J3Palette.accent
      else -> J3Palette.strongLine
    }),
    lineWidth = 1,
    ring = of(J3Palette.accent).takeIf { focused && enabled },
    ringWidth = 2,
    text = of(when {
      !enabled -> J3Palette.disabledText
      placeholder -> J3Palette.dim
      else -> J3Palette.text
    }),
    chevron = of(if (enabled) J3Palette.soft else J3Palette.disabledText),
    radius = 6,
    padding = SelectPadding(start = 10, end = 30, vertical = 3),
    list = list,
  )
}

/** The width of the list of a select whose field is [field] wide and whose rows need [content]: never narrower than the field. */
fun popupWidth(field: Int, content: Int): Int = maxOf(field, content)

/** The words of a select in each state on the ground they stand on, in the theme that is [dark] or light: for the states sheet and its test. */
fun selectInks(dark: Boolean): List<Ink> {
  fun field(name: String, enabled: Boolean = true, placeholder: Boolean = false, limit: Double = TEXT_CONTRAST): Ink {
    val look = selectLook(focused = false, open = false, enabled = enabled, placeholder = placeholder, dark = dark)
    return Ink(name, look.text, look.ground, limit)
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
