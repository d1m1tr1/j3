package j3.ui.windows

/*
 * The number keys of the windows, the pure part: ⌘1 Threads, ⌘2 Files, then the stripes in the boards' order
 * (right: Changes, Plan, Details; bottom: Terminal, Git log, Usages). Threads and Files had their keys before; the
 * others came with the numbers, are announced once when they take a key from something else, and can be taken back.
 */

/** The number key of a window: the j3 action that shows and hides it, and whether the key came with the numbers ([added]) or was the window's before. */
data class WindowKey(val window: J3Window, val action: String, val digit: Int, val added: Boolean)

/** The j3 action that shows and hides each window that has a number. Artifacts has none: the numbers are those of the plan, and all of them are taken. */
private val KEY_ACTIONS: Map<J3Window, String> = mapOf(
  J3Window.THREADS to "j3.ToggleThreads", J3Window.FILES to "j3.ToggleFiles", J3Window.CHANGES to "j3.ToggleChanges", J3Window.PLAN to "j3.TogglePlan",
  J3Window.DETAILS to "j3.ToggleDetails", J3Window.TERMINAL to "j3.ToggleTerminal", J3Window.GIT_LOG to "j3.ToggleGitLog", J3Window.USAGES to "j3.ToggleUsages",
)

/** The windows that had a number before the numbers followed the stripes. */
private val KEYED_BEFORE = setOf(J3Window.THREADS, J3Window.FILES)

/** The keys, by number: Threads and Files, then the right stripe from the top, then the bottom group from the top. */
val WINDOW_KEYS: List<WindowKey> = (
  listOf(J3Window.THREADS, J3Window.FILES) +
  listOf(Anchor.RIGHT, Anchor.BOTTOM).flatMap { anchor -> J3Window.entries.filter { it.anchor == anchor && !it.secondary && it in KEY_ACTIONS }.sortedBy { it.order } }
).mapIndexed { at, window -> WindowKey(window, KEY_ACTIONS.getValue(window), at + 1, added = window !in KEYED_BEFORE) }

/** The key as a keymap writes it: `meta 3` on a Mac, `control 3` elsewhere. */
fun keyStroke(key: WindowKey, mac: Boolean): String = (if (mac) "meta " else "control ") + key.digit

/** The key as a person reads it: `⌘3`, `Ctrl+3`. */
fun keyShown(key: WindowKey, mac: Boolean): String = (if (mac) "⌘" else "Ctrl+") + key.digit

/** Whether the action [actionId] is j3's own: one of its actions, or the platform's action for one of j3's windows ([windowActions]), which carries the same key. */
fun isJ3s(actionId: String, windowActions: Set<String>): Boolean = actionId.startsWith("j3.") || actionId in windowActions

/**
 * The keys among [keys] that came with the numbers and that something else had: [othersOn] gives the actions that
 * are not j3's and that the keymap has on the same key.
 */
fun replacedKeys(keys: List<WindowKey>, othersOn: (WindowKey) -> List<String>): List<WindowKey> = keys.filter { it.added && othersOn(it).isNotEmpty() }

const val WINDOW_KEYS_REVERT: String = "Revert"

/** What is said once about the keys that were [replaced]: which they are and what each shows now. Null for none. */
fun windowKeysNotice(replaced: List<WindowKey>, mac: Boolean): String? {
  if (replaced.isEmpty()) return null
  val first = "${keyShown(replaced[0], mac)} now shows ${replaced[0].window.title}"
  val more = replaced.drop(1).map { "${keyShown(it, mac)} ${it.window.title}" }
  val list = when {
    more.isEmpty() -> first
    else -> (listOf(first) + more.dropLast(1)).joinToString(", ") + " and " + more.last()
  }
  return "$list. The key${if (replaced.size == 1) "" else "s"} did something else before."
}

/** What is said after Revert. */
fun windowKeysReverted(mac: Boolean, still: List<WindowKey> = emptyList()): String {
  val (one, two) = WINDOW_KEYS.filter { !it.added }.map { keyShown(it, mac) }
  val stay = "$one and $two stay."
  if (still.isEmpty()) return "j3's number keys for windows are off. $stay"
  // Keys the user's own keymap holds for itself: j3 writes no keymap of the user's, and says so.
  val names = still.map { keyShown(it, mac) }
  val list = if (names.size == 1) names[0] else names.dropLast(1).joinToString(", ") + " and " + names.last()
  val one1 = names.size == 1
  return "j3's number keys for windows are off, but $list ${if (one1) "is" else "are"} set in your own keymap and stay${if (one1) "s" else ""}: take ${if (one1) "it" else "them"} off in Settings, Keymap. $stay"
}

/** What is done about the keys at a start. */
enum class KeysStep {
  NOTHING,

  /** Say once which keys were taken, with Revert. */
  ANNOUNCE,

  /** A new installation: nobody knew the keys as something else, so there is no news in them. Kept as said. */
  NOTHING_NEW,

  /** The user took the keys back: they are taken out of the keymap for this run. */
  TAKE_OFF,
}

/**
 * What a start does: with the keys [on], the notice once ([said]) when [replaced] keys were something else's; with
 * the keys off, they are taken out of the keymap, which is as the plugin declares it at every start.
 */
fun keysStep(on: Boolean, said: Boolean, replaced: Int, firstStart: Boolean = false): KeysStep = when {
  !on -> KeysStep.TAKE_OFF
  !said && firstStart -> KeysStep.NOTHING_NEW
  !said && replaced > 0 -> KeysStep.ANNOUNCE
  else -> KeysStep.NOTHING
}
