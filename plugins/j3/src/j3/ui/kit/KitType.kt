package j3.ui.kit

/**
 * One text style at a base size: [size] and [line] height in whole px at 100 %, [weight] (400, 500, 600), and
 * whether it is set in the editor's [mono] family.
 */
data class KitStyle(val size: Int, val line: Int, val weight: Int, val mono: Boolean = false)

/** `ceil(size × l / s)` in integers: `(size * l + s - 1) / s`, so 13 × 18 / 13 is 18 and not 19 by a float error. */
fun lineOf(size: Int, l: Int, s: Int): Int = (size * l + s - 1) / s

/** The weights of the user's styles. */
const val WEIGHT_REGULAR = 400
const val WEIGHT_MEDIUM = 500
const val WEIGHT_STRONG = 600

/** The Appearance size the user's values are given at: Inter 13, the platform's default. */
const val KIT_BASE = 13

/** The least sizes of the styles under the base, as the spec says: `secondary` never under 11, `badge` never under 10. */
const val SECONDARY_FLOOR = 11
const val BADGE_FLOOR = 10

/** The ten styles of spec 3.3, each at its size for one base. */
data class KitTypeSet(
  val title: KitStyle,
  val heading: KitStyle,
  val body: KitStyle,
  val bodyStrong: KitStyle,
  val secondary: KitStyle,
  val badge: KitStyle,
  val chat: KitStyle,
  val chatStrong: KitStyle,
  val code: KitStyle,
  val terminal: KitStyle,
)

/**
 * The ten styles of spec 3.3 at the Appearance size [base] and the terminal's [terminal] size. Each style is a step
 * from the base, and its line height keeps the user's factor (the line of the style at 13 over its size at 13).
 */
fun kitType(base: Int = KIT_BASE, terminal: Int = base): KitTypeSet {
  fun style(size: Int, l: Int, s: Int, weight: Int, mono: Boolean = false) = KitStyle(size, lineOf(size, l, s), weight, mono)
  val secondary = maxOf(SECONDARY_FLOOR, base - 1)
  val badge = maxOf(BADGE_FLOOR, base - 2)
  return KitTypeSet(
    title = style(base + 3, 22, 16, WEIGHT_STRONG),
    heading = style(base + 1, 20, 14, WEIGHT_STRONG),
    body = style(base, 18, 13, WEIGHT_REGULAR),
    bodyStrong = style(base, 18, 13, WEIGHT_STRONG),
    secondary = style(secondary, 16, 12, WEIGHT_REGULAR),
    badge = style(badge, 14, 11, WEIGHT_MEDIUM),
    chat = style(base + 1, 22, 14, WEIGHT_REGULAR),
    chatStrong = style(base + 1, 22, 14, WEIGHT_STRONG),
    code = style(base - 1, 18, 12, WEIGHT_REGULAR, mono = true),
    terminal = style(terminal, 20, 13, WEIGHT_REGULAR, mono = true),
  )
}
