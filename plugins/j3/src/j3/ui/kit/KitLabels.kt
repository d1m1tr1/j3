package j3.ui.kit

/**
 * The colours of a thread's colour label (Ruling 1 of #47: in the kit; they are not tokens of the user's system). In the
 * dark theme they are the board `RowMenu`'s, but Red and Purple are made lighter, with their hues kept, so that they read
 * on the selection too. In the light theme, which the board does not draw, the board's hues are made darker until no two
 * are alike in lightness; Yellow is darker again and stands between Teal and Orange. One set for every place: each is
 * at least 3 to 1 on `surfaceIsland`, `surfaceControl` (hover) and `selection` of its theme (the user, 2026-12-16).
 */
object KitLabels {
  /** The eight labels, in the order of the swatches. */
  val names: List<String> = listOf("Red", "Orange", "Yellow", "Green", "Teal", "Blue", "Purple", "Pink")

  private val dark = intArrayOf(0xDE6B6B, 0xE08855, 0xD6AE58, 0x5FAD65, 0x4FB3A9, 0x6B9BFA, 0xAA7AE8, 0xD571B5)
  private val light = intArrayOf(0x732D2D, 0xA2613B, 0x8E7439, 0x3C7140, 0x3B8A82, 0x344E82, 0x452D63, 0x844470)

  /** The colour of the label [name] (whatever its case) as `0xRRGGBB`, of the [dark] theme or the light one; null for a name that is no label. */
  fun of(name: String, dark: Boolean): Int? {
    val at = names.indexOfFirst { it.equals(name, ignoreCase = true) }.takeIf { it >= 0 } ?: return null
    return (if (dark) this.dark else light)[at]
  }
}
