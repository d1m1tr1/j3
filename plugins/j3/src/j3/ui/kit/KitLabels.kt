package j3.ui.kit

/**
 * The colours of a thread's colour label, as the board `RowMenu` has them (Ruling 1 of #47: in the kit, unchanged;
 * they are not tokens of the user's system). In the dark theme they are the board's own. In the light theme, which the
 * board does not draw, the board's hues are made darker until no two are alike in lightness. Each is at least 3 to 1
 * on `surfaceIsland`.
 */
object KitLabels {
  /** The eight labels, in the order of the swatches. */
  val names: List<String> = listOf("Red", "Orange", "Yellow", "Green", "Teal", "Blue", "Purple", "Pink")

  private val dark = intArrayOf(0xDB5C5C, 0xE08855, 0xD6AE58, 0x5FAD65, 0x4FB3A9, 0x6B9BFA, 0xA571E6, 0xD571B5)
  private val light = intArrayOf(0x732D2D, 0xA2613B, 0xA58642, 0x3C7140, 0x3B8A82, 0x344E82, 0x452D63, 0x844470)

  /** The colour of the label [name] (whatever its case) as `0xRRGGBB`, of the [dark] theme or the light one; null for a name that is no label. */
  fun of(name: String, dark: Boolean): Int? {
    val at = names.indexOfFirst { it.equals(name, ignoreCase = true) }.takeIf { it >= 0 } ?: return null
    return (if (dark) this.dark else light)[at]
  }
}
