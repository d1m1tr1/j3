package j3.ui.kit

/**
 * The sizes of spec 3.4 for one base, in px at 100 %: a row of one line ([row1]), of two lines ([row2]), a control
 * ([controlH]) and an island's header ([headerH]); the [icon] and the status [dot] keep their size.
 */
data class KitSizes(val row1: Int, val row2: Int, val controlH: Int, val headerH: Int, val icon: Int = ICON, val dot: Int = DOT) {
  companion object {
    /** The user's `icon` and `dot`. */
    const val ICON = 16
    const val DOT = 8

    /** The user's sizes at 13, which are also the least ones. */
    const val ROW1 = 24
    const val ROW2 = 40
    const val CONTROL_H = 28
    const val HEADER_H = 40

    /** What a row, a control and a header add round the lines they hold. */
    const val ROW_ROOM = 6
    const val CONTROL_ROOM = 10
    const val HEADER_ROOM = 20
  }
}

/**
 * Spec 3.4, from [type]: `row1 = max(24, body.line + 6)`, `row2 = max(40, body.line + secondary.line + 6)`,
 * `controlH = max(28, body.line + 10)`, `headerH = max(40, heading.line + 20)`. At 13 they are the user's 24, 40, 28
 * and 40; they grow with the Appearance font, so nothing clips at 15 or 18. At 18 they are 31, 54, 35 and 48: the
 * spec's table says 52 and 46 for `row2` and `headerH`, which are errors of arithmetic in the table (its own lines,
 * body 25, secondary 23, heading 28, give 54 and 48). The formula is kept (the lead's ruling).
 */
fun kitSize(type: KitTypeSet): KitSizes = KitSizes(
  row1 = maxOf(KitSizes.ROW1, type.body.line + KitSizes.ROW_ROOM),
  row2 = maxOf(KitSizes.ROW2, type.body.line + type.secondary.line + KitSizes.ROW_ROOM),
  controlH = maxOf(KitSizes.CONTROL_H, type.body.line + KitSizes.CONTROL_ROOM),
  headerH = maxOf(KitSizes.HEADER_H, type.heading.line + KitSizes.HEADER_ROOM),
)
