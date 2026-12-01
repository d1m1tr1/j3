package j3.ui

/*
 * A thread's colour label and the list's filter by label and unread, the pure parts. The label is one of eight
 * names kept with the thread; the colours are numbers here, so that nothing of this file draws.
 */

/** The eight labels, in the order of the swatches. */
val LABELS: List<String> = listOf("Red", "Orange", "Yellow", "Green", "Teal", "Blue", "Purple", "Pink")

/** The swatch that takes a label off. */
const val LABEL_DEFAULT: String = "Default (no label)"

/*
 * In the dark theme the colours are the board's own (`RowMenu`), as they are written there. Three of them (orange,
 * green, blue) are alike in lightness: there a label is told by its hue and its place among the swatches. In the
 * light theme, which the board does not draw, the board's hues are made darker until no two are alike in lightness,
 * from the darkest to the lightest: purple, red, blue, pink, green, orange, teal, yellow. Every one stands at least
 * 3 to 1 against the ground it is drawn on.
 */
private val DARK = longArrayOf(0xDB5C5C, 0xE08855, 0xD6AE58, 0x5FAD65, 0x4FB3A9, 0x6B9BFA, 0xA571E6, 0xD571B5)
private val LIGHT = longArrayOf(0x732D2D, 0xA2613B, 0xA58642, 0x3C7140, 0x3B8A82, 0x344E82, 0x452D63, 0x844470)

/** The label [name] names, as it is kept with a thread (`Red`, whatever its case and the blanks around it); null for none, the default, and a name that is no label. */
fun labelNamed(name: String?): String? {
  if (name == null || name.length > 40) return null
  val asked = name.trim()
  return LABELS.firstOrNull { it.equals(asked, ignoreCase = true) }
}

/** The colour of the label [name] as `0xAARRGGBB`, for the dark theme or the light one; null for no label. */
fun labelArgb(name: String?, dark: Boolean): Long? {
  val label = labelNamed(name) ?: return null
  return 0xFF000000 or (if (dark) DARK else LIGHT)[LABELS.indexOf(label)]
}

/** What the list's filter needs to know of a thread. */
data class ThreadMarks(val id: String, val projectPath: String, val label: String?, val unread: Boolean)

/** The filter popup's choices: the [projects] that are ticked (none: all projects), the [labels] that are on (several may be: any of them), and `Unread only`. */
data class MarksFilter(val projects: Set<String> = emptySet(), val labels: Set<String> = emptySet(), val unreadOnly: Boolean = false) {
  /** Whether it leaves anything out. */
  val narrows: Boolean get() = projects.isNotEmpty() || labels.isNotEmpty() || unreadOnly

  /** With the swatch of [name] switched [on] or off; a name that is no label changes nothing. */
  fun withLabel(name: String, on: Boolean): MarksFilter {
    val label = labelNamed(name) ?: return this
    // Every spelling of it goes; switched on, it is kept as it is named.
    val others = labels.filterTo(LinkedHashSet()) { labelNamed(it) != label }
    return copy(labels = if (on) others + label else others)
  }
}

/**
 * The [threads] the [filter] leaves, in their order: of a ticked project (when any is), with one of the labels that
 * are on (when any is), and unread (when asked). The three narrow together. [marks] reads a thread's facts.
 */
fun <T> filterByMarks(threads: List<T>, filter: MarksFilter, marks: (T) -> ThreadMarks): List<T> {
  if (!filter.narrows) return threads
  val labels = filter.labels.mapNotNullTo(HashSet()) { labelNamed(it) }
  // Labels that were asked for and are none are on no thread.
  val byLabel = filter.labels.isNotEmpty()
  return threads.filter { thread ->
    val facts = marks(thread)
    (filter.projects.isEmpty() || facts.projectPath in filter.projects) && (!byLabel || labelNamed(facts.label) in labels) && (!filter.unreadOnly || facts.unread)
  }
}

/** The colour of the label [name] for drawing, in the dark theme or the light one; null for no label. */
fun labelColour(name: String?, dark: Boolean): androidx.compose.ui.graphics.Color? = labelArgb(name, dark)?.let { androidx.compose.ui.graphics.Color(it) }

/** A row of swatches (board `RowMenu`): circles of [SWATCH] in a row, [SWATCH_GAP] apart, from [SWATCH_PAD] on. */
const val SWATCH: Int = 16
const val SWATCH_GAP: Int = 8
const val SWATCH_PAD: Int = 10

/** The label whose swatch holds the point [x] of the row, in the row's own units; null between two swatches and outside them. */
fun swatchAt(x: Int): String? {
  val from = x - SWATCH_PAD
  val step = SWATCH + SWATCH_GAP
  if (from < 0 || from >= LABELS.size * step) return null
  return if (from % step < SWATCH) LABELS[from / step] else null
}

/** What the Details window says for the label [name]: its name, or `Default` for none. */
fun labelSaid(name: String?): String = labelNamed(name) ?: "Default"
