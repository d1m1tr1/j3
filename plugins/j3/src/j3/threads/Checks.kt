package j3.threads

/**
 * A name of the form `<plugin>:<role>` as an agent gives it to a subagent, a skill or a command. [id] is the
 * plugin's id in small letters and [name] what j3 calls the plugin: its own name for the few it [known]s, else the
 * id. [role] is the rest of the name.
 */
data class PluginRef(val id: String, val name: String, val role: String, val known: Boolean) {
  /** [role] in words: `code-reviewer` is `code reviewer`. */
  val roleWords: String get() = role.replace('-', ' ').replace('_', ' ')
}

/** A check of the thread's work by another agent, through that agent's plugin: who checks, and as what. */
data class CheckInfo(val agent: String, val role: String)

/** What j3 calls a plugin it knows, and the agent whose plugin it is, when it is the plugin of another agent. */
private class KnownPlugin(val name: String, val mark: String, val agent: String? = null)

/**
 * The one thing j3 knows per plugin: its name, and for the plugin of another agent, that agent. Everything else
 * about what a plugin does is read from general signals. A plugin that is not here is shown by its own id.
 */
private val PLUGINS = mapOf(
  "codex" to KnownPlugin("Codex", "Cx", agent = "Codex"),
  "superpowers" to KnownPlugin("Superpowers", "Sp"),
)

/**
 * The mark j3 draws for the plugin or the agent called [name], when it is one of the few it knows: `Cx` for Codex,
 * `Sp` for Superpowers. Null for any other name: its mark is made of its letters. Letters only, drawn by j3.
 */
fun knownMark(name: String): String? = PLUGINS[name.trim().lowercase()]?.mark

private const val PLUGIN_SHOWN = 40
private const val ROLE_SHOWN = 80
private const val KIND_SHOWN = 60

/** [text] for showing in a line: without characters that are not seen or that turn the writing round, and at most [limit] long. */
private fun shown(text: String, limit: Int): String {
  val out = StringBuilder(minOf(text.length, limit) + 1)
  var cut = false
  for (ch in text) {
    if (ch < ' ' || ch == '\u007F' || ch in '\u0080'..'\u009F' || ch == '\u061C' || ch in '\u200B'..'\u200F' || ch in '\u202A'..'\u202E' || ch in '\u2060'..'\u2069' || ch == '\uFEFF') continue
    if (out.length >= limit) {
      cut = true
      break
    }
    out.append(ch)
  }
  return if (cut) "$out…" else out.toString()
}

/**
 * The plugin and the role in a name of the form `<plugin>:<role>`, split at its first colon; null for a name with
 * no plugin in front. Both parts are shown clipped and are never used as a path.
 */
fun pluginOf(name: String): PluginRef? {
  val at = name.indexOf(':')
  if (at <= 0) return null
  val plugin = shown(name.substring(0, at).trim(), PLUGIN_SHOWN)
  val role = shown(name.substring(at + 1).trim(), ROLE_SHOWN)
  if (plugin.isBlank() || role.isBlank()) return null
  val id = plugin.lowercase()
  val known = PLUGINS[id]
  return PluginRef(id, known?.name ?: plugin, role, known != null)
}

/**
 * The check [sub] is, when it is one: a subagent of the plugin of another agent (`codex:codex-rescue`). Null for a
 * subagent with no kind, with a kind of its own, and of a plugin that is not another agent's.
 */
fun checkOf(sub: SubagentInfo): CheckInfo? {
  val ref = sub.kind?.let { pluginOf(it) } ?: return null
  val agent = PLUGINS[ref.id]?.agent ?: return null
  return CheckInfo(agent, ref.role)
}

/**
 * What a subagent of [kind] is called: `Codex check` for a check by another agent, `<Plugin> · <role>` for one of
 * any other plugin, and the kind alone for one that has no plugin. Null for no kind.
 */
fun subagentTitle(kind: String?): String? {
  val text = kind?.trim().orEmpty()
  if (text.isEmpty()) return null
  val ref = pluginOf(text) ?: return shown(text, KIND_SHOWN).ifBlank { null }
  val agent = PLUGINS[ref.id]?.agent
  return if (agent != null) "$agent check" else "${ref.name} · ${ref.roleWords}"
}

/** A result longer than this is not looked through for findings. */
const val FINDINGS_SCANNED = 200_000
private val ATX = Regex("""^ {0,3}(#{1,6})\s+(.*)$""")
private val ITEM = Regex("""^ ?(?:[-*+]|\d{1,3}[.)]) +\S""")
private val RULE = Regex("""^[-*_ ]+$""")

/** What a line says, as words only: no marks of emphasis, no stop at the end, small letters, one space between words. */
private fun plainWords(line: String): String =
  line.replace("*", "").replace("_", "").trim().trimEnd('.', '!').trim().lowercase().replace(Regex("""\s+"""), " ")

/** A line that says by itself, wherever it stands, that a check found nothing. */
private val SAYS_NO_FINDINGS = setOf(
  "no findings", "no findings found", "no findings to report", "findings: none", "findings: none found",
  "no issues found", "no problems found", "no issues to report",
)

/** A line under a heading that names findings that says that there are none. */
private val SAYS_NONE = SAYS_NO_FINDINGS + setOf("none", "none found", "nothing found", "nothing to report", "no issues", "no problems")

/**
 * How many findings [result] lists, when that can be counted plainly: the items at the top level of the numbered or
 * bulleted lists under a heading that has "finding" in it, the headings below that one included. A heading is a
 * line of `#`s, a line that is bold as a whole, or a short line that ends with a colon. 0 only when no item is
 * counted and the result says so plainly: a line of its own as `No findings.` ([SAYS_NO_FINDINGS]), or under such a
 * heading a line or an item as `None.` ([SAYS_NONE]), with no other words under that heading. Code, in a fence or
 * indented, says nothing. Else null: then nothing is said of the findings. Nothing else is guessed from the words.
 */
fun findingsCount(result: String): Int? {
  // A result too long to look through whole has no count: a count of its start would be a wrong number.
  if (result.length > FINDINGS_SCANNED) return null
  var count = 0
  // A line said plainly that nothing was found.
  var saidNone = false
  // A section of findings holds words that are no item and say no none: they can be a finding.
  var prose = false
  // The level of the heading whose findings are being counted; 0 outside one. A heading that is not of `#`s is level 7.
  var level = 0
  // The fence that is open, as its character and its length; a fence ends only with one of its kind that is as long.
  var fence: Pair<Char, Int>? = null
  for (line in result.lineSequence()) {
    val trimmed = line.trim()
    // A fence stands at most three spaces in, and only spaces stand before it: further in, or after a tab or any
    // other character, the line is code or text.
    val lead = line.indexOfFirst { it != ' ' }.let { if (it < 0) line.length else it }
    val mark = line.getOrNull(lead)?.takeIf { (it == '`' || it == '~') && lead <= 3 }
    var run = 0
    if (mark != null) while (lead + run < line.length && line[lead + run] == mark) run++
    val rest = line.substring(lead + run)
    val open = fence
    if (open != null) {
      // The fence that ends has only spaces and tabs after it.
      if (mark == open.first && run >= open.second && rest.all { it == ' ' || it == '\t' }) fence = null
      continue
    }
    // What follows the backticks that open a fence has no backtick in it: with one, the line is code in a line.
    if (mark != null && run >= 3 && !(mark == '`' && '`' in rest)) {
      fence = mark to run
      continue
    }
    // Four columns in is code, a tab reaching the next stop of four: it says nothing.
    var column = 0
    for (c in line) { if (c == ' ') column++ else if (c == '\t') column += 4 - column % 4 else break }
    val code = column >= 4
    val words = plainWords(trimmed)
    // A none that is bold as a whole is said, not a heading.
    if (!code && (words in SAYS_NO_FINDINGS || (level > 0 && words in SAYS_NONE))) {
      saidNone = true
      continue
    }
    val atx = ATX.find(line)
    val heading = when {
      atx != null -> atx.groupValues[1].length to atx.groupValues[2]
      trimmed.length in 5..80 && trimmed.startsWith("**") && trimmed.endsWith("**") && trimmed.indexOf("**", 2) == trimmed.length - 2 -> 7 to trimmed
      trimmed.length in 2..60 && trimmed.endsWith(":") && line == trimmed && !ITEM.containsMatchIn(line) && trimmed.count { it == ' ' } <= 3 -> 7 to trimmed
      else -> null
    }
    if (heading != null) {
      val names = heading.second.contains("finding", ignoreCase = true)
      when {
        // Inside a section a deeper heading is part of it; one of the same level or above ends it, or starts the next.
        level in 1..6 && heading.first > level -> {}
        names -> level = heading.first
        heading.first <= 6 -> level = 0
        // A bold line or a line with a colon that names no findings ends only a section begun by such a line.
        level == 7 -> level = 0
      }
      continue
    }
    val item = ITEM.containsMatchIn(line) && !RULE.matches(trimmed)
    if (level > 0 && item && plainWords(trimmed.replaceFirst(Regex("""^(?:[-*+]|\d{1,3}[.)]) +"""), "")) in SAYS_NONE) saidNone = true
    else if (level > 0 && item) count++
    else if (level > 0 && trimmed.isNotEmpty() && !RULE.matches(trimmed)) prose = true
  }
  return if (count > 0) count else if (saidNone && !prose) 0 else null
}

/**
 * The agents that have checked a thread, when [items] is its transcript, the keys of the turn's calls begin with
 * [turnPrefix] and [before] is what the thread has: each agent once, in the order of its first check that ended
 * well. [before] itself when nothing is new.
 */
fun checkedWith(before: List<String>, items: List<TranscriptItem>, turnPrefix: String): List<String> {
  val answered = HashMap<String, TranscriptItem.Permission>()
  for (item in items) if (item is TranscriptItem.Permission && item.resolved) answered[item.toolCallKey] = item
  val new = LinkedHashSet<String>()
  for (item in items) {
    if (item !is TranscriptItem.ToolCall || !item.key.startsWith(turnPrefix)) continue
    // Only a check that ended well has checked anything: not one that runs, failed, was refused, or was cut off with its turn.
    if (item.toolName !in SUBAGENT_TOOLS || item.interrupted || callEnd(item, answered[item.key]) != CallEnd.DONE) continue
    // A check that runs in the background ended its call with a receipt. It gave no answer yet.
    if (isLaunchReceipt(item.output)) continue
    val ref = item.subject?.let { pluginOf(it) } ?: continue
    PLUGINS[ref.id]?.agent?.takeIf { it !in before }?.let { new += it }
  }
  return if (new.isEmpty()) before else before + new
}

/** `Codex checking` while a check among [subagents] runs or waits for the user; null when none does. */
fun checkingText(subagents: List<SubagentInfo>): String? =
  subagents.firstNotNullOfOrNull { sub -> checkOf(sub)?.takeIf { sub.state == SubagentState.RUNNING || sub.state == SubagentState.WAITING } }?.let { "${it.agent} checking" }

/** How a tool call ended; [OPEN] while it has not. */
enum class CallEnd { DONE, FAILED, REJECTED, INTERRUPTED, OPEN }

/**
 * How [tool] ended, when [permission] is the answered request for it, if there was one. The one rule for it: the
 * work log draws a call by it, and a check counts by it.
 */
fun callEnd(tool: TranscriptItem.ToolCall, permission: TranscriptItem.Permission?): CallEnd {
  val chosen = permission?.takeIf { it.resolved }?.let { asked -> asked.choices.firstOrNull { it.id == asked.chosenId } }
  return when {
    // Said first: a call the user refused is not one that simply ran, whatever the agent calls it afterwards.
    chosen != null && !chosen.allows -> CallEnd.REJECTED
    // A command the agent calls completed that says itself it went wrong.
    tool.status == j3.agents.ToolStatus.DONE && tool.exitCode != null && tool.exitCode != 0 -> CallEnd.FAILED
    tool.status == j3.agents.ToolStatus.DONE -> CallEnd.DONE
    tool.status == j3.agents.ToolStatus.FAILED -> if (tool.interrupted) CallEnd.INTERRUPTED else CallEnd.FAILED
    else -> CallEnd.OPEN
  }
}

/** The calls that wait for the user while requests about [asking] are open: those, and every subagent above them by [parentOf]. */
fun waitingCalls(asking: Collection<String>, parentOf: (String) -> String?): Set<String> {
  val waiting = HashSet<String>()
  for (key in asking) {
    var at: String? = key
    while (at != null && waiting.add(at)) at = parentOf(at)
  }
  return waiting
}

/**
 * Whether [tool] runs now. The one rule for it: the ring of a line of the work log, the commands of Running now, the
 * thread's row and Details go by it. It runs while it has no end, waits for no answer of the user ([asking]), was not
 * refused or left without an answer ([answered], its newest request that is over), and what it is part of runs
 * ([within]: the turn, or the background subagent above it).
 *
 * The status that the agent gives is not asked for more than an end: Claude Code announces a call as pending and says
 * nothing more until it is completed (live-work-wire.jsonl). Codex says in progress.
 */
fun callRuns(tool: TranscriptItem.ToolCall, answered: TranscriptItem.Permission?, asking: Boolean, within: Boolean): Boolean =
  within && !asking && tool.endedAt == null && (answered == null || answered.chosenId != null) && callEnd(tool, answered) == CallEnd.OPEN
