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
private val tokenShape = Regex("""(?<![A-Za-z0-9])(?:(?:gh[pousr]_|github_pat_|sk-|xox[a-z]-)[A-Za-z0-9_-]{8,}|AKIA[A-Z0-9]{16})""")

/** An `Authorization:` header whose value starts on the next line. */
private val authorizationNextLine = Regex("""(?i)\b(authorization\b\s*[:=]?)[ \t]*\r?\n[ \t]*\S[^\n]*""")

/**
 * [text] with the secret patterns of the thread list on each line ([j3.git.maskedProse]), bearer tokens, and the token
 * shapes of [TOKEN_STARTS]. A bearer token on the next line also goes, so the number of lines can drop.
 */
internal fun maskSecrets(text: String): String =
  maskBearer(authorizationNextLine.replace(text) { "${it.groupValues[1]} …" }).split('\n').joinToString("\n") { line -> tokenShape.replace(j3.git.maskedProse(line), "…") }
