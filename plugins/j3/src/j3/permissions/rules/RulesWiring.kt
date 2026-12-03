package j3.permissions.rules

import kotlinx.serialization.Serializable
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption

/** The kind of rule that spoke on a request. */
@Serializable
enum class RuleKind { NEVER, ASK, ALLOW }

/**
 * The rule that spoke on a request, kept with it: its [kind] and its [pattern] as written (empty for an ask of a
 * command j3 could not follow). [nth] is how many times this rule refused in the thread, this one too; 0 for a rule
 * that did not refuse.
 */
@Serializable
data class RuleMark(val kind: RuleKind, val pattern: String, val nth: Int = 0)

/** The rules that went in front of a message: the patterns only. */
@Serializable
data class SentRules(val never: List<String>, val ask: List<String>)

private const val RULES_FILE_BYTES_MAX = 1_000_000L

/** What a project's rules are when its `j3.json` is there and cannot be read as a plain file: every command is asked. */
private val UNREADABLE = ProjectRules(emptyList(), listOf("*"), J3_JSON_UNREADABLE)

/**
 * The rules of the project at [projectPath], read from its own `j3.json` each time: never from a worktree's copy
 * (ruling 4). No file: no rules. A file that is a link, is not a plain file, is over 1 MB, is no UTF-8 text, or
 * cannot be read gives rules under which every command is asked.
 */
fun readProjectRules(projectPath: String): ProjectRules {
  val file = try {
    Path.of(projectPath, "j3.json")
  }
  catch (_: InvalidPathException) {
    return UNREADABLE
  }
  try {
    if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) return projectRules(null)
    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return UNREADABLE
    // Read through one opening that does not follow a link: a link put there meanwhile is refused, not read.
    Files.newByteChannel(file, setOf(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)).use { channel ->
      val size = channel.size()
      if (size > RULES_FILE_BYTES_MAX) return UNREADABLE
      val bytes = ByteBuffer.allocate(size.toInt() + 1)
      while (bytes.hasRemaining() && channel.read(bytes) >= 0) Unit
      // A file that grew past what was seen is not read in part.
      if (bytes.position() > size) return UNREADABLE
      bytes.flip()
      val text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(bytes).toString()
      return projectRules(text)
    }
  }
  catch (_: CharacterCodingException) {
    return UNREADABLE
  }
  catch (_: IOException) {
    return UNREADABLE
  }
  catch (_: SecurityException) {
    return UNREADABLE
  }
}

/** The file of j3's own allow rules: in j3's home, never in a repository (ruling 5). */
fun allowRulesFile(): Path = j3.J3Paths.home().resolve("allow-rules.json")

/** How often each rule fired in each project since j3 started. */
val ruleCounters: RuleCounters = RuleCounters()

/** `1st`, `2nd`, `3rd`, `4th`, … `11th`, `12th`, `13th`, `21st`. */
fun ordinal(n: Int): String {
  val suffix = if (n % 100 in 11..13) "th" else when (n % 10) {
    1 -> "st"
    2 -> "nd"
    3 -> "rd"
    else -> "th"
  }
  return "$n$suffix"
}

/** What a work-log row says of a request a rule answered; null for a rule that only asked. */
fun ruleNote(mark: RuleMark): String? = when (mark.kind) {
  RuleKind.NEVER -> if (mark.nth > 1) "refused by a rule · ${ordinal(mark.nth)} time in this thread" else "refused by a rule"
  RuleKind.ALLOW -> "allowed by your rule ${mark.pattern}"
  RuleKind.ASK -> null
}

/** Why an approval card asks, when a rule made it ask: the line on the card. */
fun askedByRule(mark: RuleMark): String? = when {
  mark.kind != RuleKind.ASK -> null
  mark.pattern.isEmpty() -> "Asked whatever the mode: the command names j3.json, or j3 cannot follow it against this project's rules (j3.json)."
  else -> "Asked because of this project's rule `${mark.pattern.replace('`', '\'')}` (j3.json), whatever the mode."
}

/** The line under a message that the rules went with: `This project's rules were sent with it · 1 never, 1 always asked`. */
fun rulesSentLine(sent: SentRules): String {
  val parts = listOfNotNull(
    sent.never.size.takeIf { it > 0 }?.let { "$it never" },
    sent.ask.size.takeIf { it > 0 }?.let { "$it always asked" },
  )
  return "This project's rules were sent with it · " + parts.joinToString(", ")
}

/** The words of the button that keeps an allow rule, and its tooltip. */
fun alwaysButton(rule: AlwaysRule): Pair<String, String> =
  "Always for ${rule.label}" to "Approve, and stop asking for ${rule.label} in this project"

/**
 * The command a request is for: the one the request names, else the one its tool call was announced with. When both
 * name one and they differ, neither is taken: an empty command, which a project's rules ask about and no allow rule covers.
 */
fun requestCommand(asked: String?, announced: String?): String? = when {
  asked == null -> announced
  announced == null || announced == asked -> asked
  else -> ""
}

/** The text sent to the agent: the rules first, then a blank line, then [text]. */
fun withRules(preface: String?, text: String): String = if (preface == null) text else "$preface\n\n$text"

/** Whether `Always for <command>` keeps its rule: only when the press's own answer [choiceId] is what the request [answered] took. */
fun keepsAlwaysRule(answered: j3.threads.TranscriptItem.Permission?, choiceId: String, seenRevision: Int? = null): Boolean =
  answered != null && answered.resolved && answered.chosenId == choiceId && (seenRevision == null || answered.revision == seenRevision)

/**
 * The command as it is kept with a request in the thread: line by line through [j3.git.shownLine], so a token, a
 * password or a signed address in it is masked. The rules are matched on the command as the agent gave it.
 */
fun keptCommand(command: String?): String? = command?.let { text -> text.take(8_000).lines().joinToString("\n") { j3.git.shownLine(it) } }

/**
 * Whether [command] names the rules file: such a command is never approved by a mode (ruling 4). A word with `*`, `?`
 * or a closed `[…]` counts when the shell may make `j3.json` of it.
 */
fun namesRulesFile(command: String?): Boolean {
  if (command == null) return false
  val bare = command.filterNot { it == '\'' || it == '"' || it == '\\' }
  if (bare.contains("j3.json", ignoreCase = true) || bare.contains("j3.js*", ignoreCase = true) || bare.contains("j3?json", ignoreCase = true)) return true
  return WORD_BREAK.split(bare).any { it.any { c -> c == '*' || c == '?' || c == '[' } && mayNameRulesFile(wildcardsMarked(it)) }
}

private val WORD_BREAK = Regex("[\\s;|&<>()]+")

private val CLOSED_LIST = Regex("\\[[^\\[\\]]+]")

/** [word] with its `*` as [ANY_RUN], and its `?` and closed `[…]` as [ANY_ONE]. A `[` with no `]` stays as it is. */
private fun wildcardsMarked(word: String): String = word.replace(CLOSED_LIST, ANY_ONE.toString()).replace('*', ANY_RUN).replace('?', ANY_ONE)
