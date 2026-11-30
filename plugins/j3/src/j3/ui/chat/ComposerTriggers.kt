package j3.ui.chat

import j3.agents.AgentCommand

enum class TriggerKind { COMMAND, FILE, SKILL }

/** A `/`, `@` or `$` the caret stands in: [start] is the index of that character, [end] the caret, [query] what is between. */
data class Trigger(val kind: TriggerKind, val query: String, val start: Int, val end: Int)

/**
 * Whether the caret stands in something that opens a menu.
 *
 * `/` counts only as the first character of the message, while the caret is still in that first word. `@` counts at
 * the start of the text or after whitespace, with no whitespace up to the caret. A `/` or `@` anywhere else is
 * ordinary text: a path, an e-mail address. `$` counts as `@` does, and only when the agent has [skills] to offer:
 * for any other agent it is a plain character.
 */
fun composerTrigger(text: String, caret: Int, skills: Boolean = false): Trigger? {
  val end = caret.coerceAtMost(text.length)
  if (end <= 0) return null
  var start = end
  while (start > 0 && !text[start - 1].isWhitespace()) start--
  if (start == end) return null
  val query = text.substring(start + 1, end)
  return when {
    start == 0 && text[0] == '/' -> Trigger(TriggerKind.COMMAND, query, start, end)
    text[start] == '@' -> Trigger(TriggerKind.FILE, query, start, end)
    skills && text[start] == '$' -> Trigger(TriggerKind.SKILL, query, start, end)
    else -> null
  }
}

/** A command as it is typed: its name with one `/` in front, whether or not the agent sent the name with one. */
fun commandText(command: AgentCommand): String = "/" + command.name.removePrefix("/")

/**
 * The commands to offer for [query]: those whose name starts with it, then those whose name contains it, each group
 * in the order of the names. Case does not matter.
 */
fun matchCommands(commands: List<AgentCommand>, query: String, limit: Int = 8): List<AgentCommand> {
  val wanted = query.lowercase()
  val named = commands.map { it to it.name.removePrefix("/").lowercase() }.sortedBy { it.second }
  val starts = named.filter { it.second.startsWith(wanted) }
  val contains = named.filter { !it.second.startsWith(wanted) && wanted in it.second }
  return (starts + contains).take(limit).map { it.first }
}

/** The text and caret after picking: the trigger's range replaced by [insert] and one space. */
fun applyPick(text: String, trigger: Trigger, insert: String): Pair<String, Int> =
  (text.substring(0, trigger.start) + insert + " " + text.substring(trigger.end)) to (trigger.start + insert.length + 1)

/**
 * Whether a menu is shown: there is a trigger, there is something to offer for it, and the user has not closed the
 * menu for exactly this trigger. [dismissed] is the trigger as it was when Esc was pressed; typing changes the
 * trigger and brings the menu back.
 */
fun menuOpen(trigger: Trigger?, itemCount: Int, dismissed: Trigger?): Boolean = trigger != null && itemCount > 0 && trigger != dismissed

/** The row ↑ or ↓ selects from [selected] in a menu of [count] rows, round and round. 0 for an empty menu. */
fun menuMove(selected: Int, count: Int, up: Boolean): Int {
  if (count <= 0) return 0
  val from = selected.coerceIn(0, count - 1)
  return if (up) (from - 1 + count) % count else (from + 1) % count
}

/** What is left of an Esc once the trigger is [trigger]: the dismissal holds for the trigger it was made for and no other. */
fun keptDismissal(trigger: Trigger?, dismissed: Trigger?): Trigger? = dismissed?.takeIf { it == trigger }

/**
 * A key that a menu took when it was pressed. The menu is gone by the time the key repeats or is let go, and what
 * the box does with the same key (Enter sends) must not happen for that one press. Used from the UI thread only.
 */
class HeldKey<K> {
  private var held: K? = null

  fun take(key: K) {
    held = key
  }

  /** Forgets the press that was taken: the focus left, and the release of the key will not be seen here. */
  fun letGo() {
    held = null
  }

  /** True when this event belongs to the press that was taken; letting the key go ends it. */
  fun swallows(key: K, released: Boolean): Boolean {
    if (held == null || held != key) return false
    if (released) held = null
    return true
  }
}
