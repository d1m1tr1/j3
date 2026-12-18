package j3.ui

/** The relative luminance of the colour [rgb] (`0xRRGGBB`), as WCAG 2 defines it. */
fun luminance(rgb: Int): Double {
  fun channel(value: Int): Double {
    val c = value / 255.0
    return if (c <= 0.03928) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)
  }
  return 0.2126 * channel(rgb shr 16 and 0xFF) + 0.7152 * channel(rgb shr 8 and 0xFF) + 0.0722 * channel(rgb and 0xFF)
}

/** The contrast of two colours (`0xRRGGBB`), from 1 to 21, as WCAG 2 defines it. */
fun contrast(a: Int, b: Int): Double {
  val (light, dark) = luminance(a).let { la -> luminance(b).let { lb -> maxOf(la, lb) to minOf(la, lb) } }
  return (light + 0.05) / (dark + 0.05)
}

/** The least contrast of words that are read, and of a placeholder or the label of a disabled control. */
const val TEXT_CONTRAST = 4.5
const val QUIET_CONTRAST = 3.0

/**
 * The words of one part of a window on their ground, each as `0xRRGGBB`: [name] says which, and [limit] is the
 * least contrast they must have.
 */
data class Ink(val name: String, val text: Int, val ground: Int, val limit: Double = TEXT_CONTRAST) {
  val ratio: Double get() = contrast(text, ground)
  val readable: Boolean get() = ratio >= limit

  /** `Allow once: #FFFFFF on #3574F0 4.27:1 (needs 4.5:1)`. */
  fun line(): String = "$name: #%06X on #%06X %.2f:1 (needs %.1f:1)".format(java.util.Locale.US, text, ground, ratio, limit)
}

/** The inks of a family in the theme that is [dark] or light. */
fun ink(name: String, text: Shade, ground: Shade, dark: Boolean, limit: Double = TEXT_CONTRAST): Ink =
  Ink(name, if (dark) text.dark else text.light, if (dark) ground.dark else ground.light, limit)

/** A contrast pair resolved from the same tokens as the panel. */
fun ink(name: String, text: j3.ui.kit.KitColor, ground: j3.ui.kit.KitColor, dark: Boolean, limit: Double = TEXT_CONTRAST): Ink =
  Ink(name, text.of(dark), ground.of(dark), limit)

/**
 * An ink that is known to be under its limit: its [name], the theme ([dark] or light), both colours as `0xRRGGBB`,
 * and [least], the lowest contrast that is accepted for it.
 */
data class LowContrast(val name: String, val dark: Boolean, val text: Int, val ground: Int, val least: Double)

/**
 * The inks that are known to be under their limit: the boards draw them so, and the user decides. White on the
 * accent is the one exception. An entry holds for its theme, its two colours and its ratio only: an ink of that
 * name in another colour, or with less contrast, is not accepted ([acceptedLow]). The kit's `primary button` is the
 * pair the user's README flags: white on the user's dark accent `#4573E8` (4.31) and light accent `#3574F0` (4.28).
 * The two older entries stay while panels draw the old accent.
 */
val KNOWN_LOW_CONTRAST: List<LowContrast> = listOf(true, false).flatMap { dark ->
  listOf("main button", "Allow once").map { LowContrast(it, dark, text = 0xFFFFFF, ground = 0x3574F0, least = 4.27) }
} + listOf(
  LowContrast(j3.ui.kit.PRIMARY_BUTTON, dark = true, text = j3.ui.kit.KitColor.InkOnAccent.dark, ground = j3.ui.kit.KitColor.Accent.dark, least = 4.31),
  LowContrast(j3.ui.kit.PRIMARY_BUTTON, dark = false, text = j3.ui.kit.KitColor.InkOnAccent.light, ground = j3.ui.kit.KitColor.Accent.light, least = 4.27),
)

/** Whether [ink], which is under its limit in the theme that is [dark] or light, is one of [KNOWN_LOW_CONTRAST]: by name, theme, both colours and ratio. */
fun acceptedLow(ink: Ink, dark: Boolean, known: List<LowContrast> = KNOWN_LOW_CONTRAST): Boolean =
  known.any { it.name == ink.name && it.dark == dark && it.text == ink.text && it.ground == ink.ground && ink.ratio >= it.least }
