package j3.talk

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal data class HistoryRequest(val id: String, val query: String, val limit: Int, val before: String?)

internal fun historyRequest(args: JsonObject, self: String): HistoryRequest? {
  if (args.keys.any { it !in historyKeys }) return null
  fun string(name: String) = (args[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
  val id = if ("id" in args) string("id") ?: return null else self
  if (!LISTED_ID.matches(id)) return null
  val query = string("query")?.takeIf { it.length in 1..120 && it.isNotBlank() } ?: return null
  val before = if ("before" in args) string("before")?.takeIf { it.length in 1..256 } ?: return null else null
  val limit = if ("limit" in args) {
    val number = (args["limit"] as? JsonPrimitive)?.takeUnless { it.isString } ?: return null
    number.content.toIntOrNull()?.takeIf { it in 1..20 } ?: return null
  }
  else 5
  return HistoryRequest(id, query.trim(), limit, before)
}

private val historyKeys = setOf("id", "query", "limit", "before")

private val bearer = Regex("""(?i)\bbearer\s+\S+""")

internal fun maskBearer(text: String): String = bearer.replace(text, "Bearer …")

/** The starts of tokens that known services give out. [RunSummary] refuses a name with one of them. */
internal const val TOKEN_STARTS = "gh[pousr]_|github_pat_|sk-|AKIA[A-Z0-9]{16}|xox[a-z]-"

/** A token can follow `_` or `-` in a longer name. Eight characters after the start keep words such as `sk-1` out. */
internal val TOKEN_SHAPE = Regex("""(?<![A-Za-z0-9])(?:(?:gh[pousr]_|github_pat_|sk-|xox[a-z]-)[A-Za-z0-9_-]{8,}|AKIA[A-Z0-9]{16})""")

private val KEY_BEGIN = Regex("-----BEGIN [A-Z0-9 ]*PRIVATE KEY(?: BLOCK)?-----")
private val KEY_END = Regex("-----END [A-Z0-9 ]*PRIVATE KEY(?: BLOCK)?-----")

/** What a key is written with: a long run of letters and digits. */
private val KEY_DATA = Regex("[A-Za-z0-9+/=]{16}")

/**
 * [text] with each private key block as one `…`. A block with no end line goes to the end of [text] when a key
 * follows its first line. The first line alone, as a sentence can quote it, stays.
 */
internal fun maskKeyBlocks(text: String): String {
  var begin = KEY_BEGIN.find(text) ?: return text
  val out = StringBuilder()
  var at = 0
  while (true) {
    val after = begin.range.last + 1
    val end = KEY_END.find(text, after)
    if (end == null && !KEY_DATA.containsMatchIn(text.substring(after))) break
    out.append(text, at, begin.range.first).append('…')
    if (end == null) return out.toString()
    at = end.range.last + 1
    begin = KEY_BEGIN.find(text, at) ?: break
  }
  return out.append(text, at, text.length).toString()
}

/** An `Authorization:` header whose value starts on the next line. */
private val authorizationNextLine = Regex("""(?i)\b(authorization\b\s*[:=]?)[ \t]*\r?\n[ \t]*\S[^\n]*""")

/**
 * [text] with its private key blocks ([maskKeyBlocks]) and the secret patterns of the thread list on each line ([j3.git.maskedProse]), bearer tokens, and the token
 * shapes of [TOKEN_STARTS]. A bearer token on the next line also goes, so the number of lines can drop.
 */
internal fun maskSecrets(text: String): String =
  maskBearer(authorizationNextLine.replace(maskKeyBlocks(text)) { "${it.groupValues[1]} …" }).split('\n').joinToString("\n") { line -> TOKEN_SHAPE.replace(j3.git.maskedProse(line), "…") }
