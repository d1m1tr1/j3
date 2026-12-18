package j3.ui.chat

import java.util.ResourceBundle

private val messages by lazy { ResourceBundle.getBundle("messages.J3Suggestions") }

private const val MAX_REPLY = 16_384
private val question = Regex(
  """\b(?:which|what|where|when|how|who|should|would|can|could|do|may|will)\b[^.?!\n]{0,240}\?""", RegexOption.IGNORE_CASE,
)
private val decision = Regex(
  """\b(?:(?:please (?:confirm|choose|approve|decide|specify|select)|tell me|confirm whether)\b|""" +
  """(?:need|waiting for|awaiting) your (?:approval|permission|confirmation|input|decision)\b|""" +
  """let me know (?:if|which|whether)\b|(?:should i|would you like|do you want|may i|can i|could you|can you|will you)\b)""",
  RegexOption.IGNORE_CASE,
)

internal fun needsAnswer(reply: String): Boolean =
  reply.length > MAX_REPLY || '？' in reply || ('?' in reply && question.containsMatchIn(reply)) || decision.containsMatchIn(reply)

private val nonCode = Regex("""\b(?:docs?|documentation|readme|notes|wording|typo|comments?|my mind|nothing)\b""")
private val changed = Regex("""(?:i |we )?(?:changed|updated|implemented|fixed|patched|refactored|added|modified|edited|wrote) .+""")
private val skipped = Regex(
  """(?:(?:i |we )?(?:skipped|didn't run|did not run|haven't run|have not run) (?:the )?tests|""" +
  """tests:? (?:were |have been )?(?:not run|skipped|not executed|weren't run|haven't been run))(?: yet)?""",
)
private val ready = Regex("""(?:(?:the |these )?(?:changes|patch|fix|code|implementation|pr) (?:are |is )?)?ready for review""")
private val passed = Regex("""(?:all |the )?(?:\d+ )?tests (?:passed|pass|are passing|succeeded)""")
private val finished = Regex("""\b(?:reviewed|review complete|merged|reverted|tests failed|tests are failing|not ready|no changes)\b""")
private val ranTests = Regex("""\b(?:ran|reran|executed) (?:the |all )?tests\b""")
private val boundary = Regex("""[.!;]\s+|,? (?:but|and) """)
private val code = Regex("`[^`]*`")

/** Only a report of work in the latest reply or a completed tool call can supply the next step. */
internal fun nextMessages(state: SuggestionInput): List<String> {
  val reply = state.lastMessage ?: return emptyList()
  if (state.planWaits || state.testsFailed || state.failed || state.stopped || state.limited || '?' in reply) return emptyList()

  var edited = state.edited
  var needsTests = false
  var readyForReview = false
  var tested = state.tested
  var ran = false
  for (line in reply.lineSequence()) {
    if (line.contains("```") || line.contains("~~~")) return emptyList()
    if (line.startsWith("    ") || line.startsWith('\t') || line.trimStart().startsWith('>')) return emptyList()
    val text = code.replace(line, "file").trim().removePrefix("- ").replace("**", "").replace('’', '\'').lowercase()
    if (text.any { it in "`\"“”‘" } || text.startsWith('\'')) return emptyList()
    if (ranTests.containsMatchIn(text)) ran = true
    if (text.startsWith("example:") || finished.containsMatchIn(text)) return emptyList()
    for (part in text.split(boundary)) {
      val clause = part.trim().trimEnd('.', '!')
      if (changed.matches(clause) && !nonCode.containsMatchIn(clause)) edited = true
      if (skipped.matches(clause)) needsTests = true
      if (ready.matches(clause)) readyForReview = true
      if (passed.matches(clause)) tested = true
    }
  }
  if ((tested || ran) && needsTests) return emptyList()
  return buildList {
    if (edited && needsTests) add(messages.getString("run.tests"))
    if (readyForReview || (state.edited && tested)) add(messages.getString("review.changes"))
  }
}
