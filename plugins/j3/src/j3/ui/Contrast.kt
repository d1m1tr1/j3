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

/**
 * The inks that are known to be under their limit, by name: the boards draw them so, and the user decides. A test
 * holds the inks of every family against this list, so a new one that is hard to read fails it.
 */
val KNOWN_LOW_CONTRAST: Set<String> = setOf("main button", "Allow once")
