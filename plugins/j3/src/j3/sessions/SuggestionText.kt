package j3.sessions

/** The most characters of a suggestion that is not j3's own. A longer one is dropped, never cut. */
const val SUGGESTION_MOST = 120

private val BLANKS = Regex("\\s+")
private val LINE_ENDS = Regex("[\\r\\n\\u000B\\u000C\\u0085\\u2028\\u2029]")
private val LABEL = Regex("""^(?:next |suggested )?(?:suggestion|message|reply|answer|user)\s*:""", RegexOption.IGNORE_CASE)
private val ASSISTANT = Regex("""^(?:i['’]ll|i will|i['’]ve|i have|i['’]m going to|i am going to|let me|here(?:['’]s| is| are)|sure\b|certainly\b|of course\b)""", RegexOption.IGNORE_CASE)
private const val QUOTES = "\"'“”„‘’«»`"

/**
 * [raw], a text from outside, as a suggestion for the box, or null when it is none. It is dropped and never repaired: only its
 * blanks become one space each. [user] is the last message of the user, [mask] hides what looks like a secret, and [asked]
 * says that a request of j3's answered with it: such a text is one line, and speaks as the user.
 */
fun suggestionText(raw: String, user: String?, mask: (String) -> String, asked: Boolean = false): String? {
  if (asked && LINE_ENDS.containsMatchIn(raw.trim())) return null
  val text = BLANKS.replace(raw, " ").trim()
  if (!j3.ui.chat.showsWhole(text)) return null
  if (text.isEmpty() || text.length > SUGGESTION_MOST || text.none { it.isLetterOrDigit() }) return null
  // The box or the agent could take it for a command or a file.
  if (text.first() in "/!$@") return null
  if (mask(text) != text) return null
  if (user != null && same(text) == same(user)) return null
  if (asked && (same(text) == "none" || LABEL.containsMatchIn(text) || ASSISTANT.containsMatchIn(text) || text.first() in QUOTES && text.last() in QUOTES)) return null
  return text
}

/** [text] without what does not make it another message: blanks, large letters, the sign at its end. */
private fun same(text: String): String = BLANKS.replace(text, " ").trim().trimEnd('.', '!', '…').trim().lowercase()
