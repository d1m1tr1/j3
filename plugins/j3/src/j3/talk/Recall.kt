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

/** The end of a name whose value is a secret: `db_password`, `apiKey`, `client_secret`, `AWS_SECRET_ACCESS_KEY`. `token_type` and `passwordPolicy` are none. */
private const val SECRET_NAME =
  "[A-Za-z0-9_.-]{0,40}(?:tokens?|secrets?|passwords?|passwd|passphrase|(?:api|private|access|secret)[_-]?key(?:[_-]?base)?|credentials?|[_-]pass|[_-]pwd)(?:[_-]?(?:value|\\d{1,3}))?"

/** A string in quotes, or what is left of one that has no end on its line. */
private const val STRING = """(?:"(?:\\.|[^"\\\n])*+"?|'(?:\\.|[^'\\\n])*+'?)"""

/** `"password": "…"` in JSON, YAML and code, also with the value on the next line; `'password' => '…'`. */
private val QUOTED_NAME = Regex("""(?i)((["'])$SECRET_NAME\2\s{0,200}(?::|=>?)\s{0,200})($STRING|[^\s,}\]"'{\[][^,}\]\n]*)""")

/** The same inside a string of JSON: `\"password\":\"…\"`. */
private val ESCAPED_NAME = Regex("""(?i)(\\+"$SECRET_NAME\\+"\s{0,20}:\s{0,20}\\+")[^"\\\n]*""")

/** `{ password: '…' }` in code and YAML. With no quotes the value has to look like one: `{ password: string }` is a type. */
private val NAME_IN_BRACES = Regex("""(?i)([{,(]\s{0,20}$SECRET_NAME\s{0,20}:\s{0,20})($STRING|(?=[^\s,}\]]*\d)[^\s,}\]"'{\[.(]+)""")

/** A list or a diff before the name: `- password: …`, `+  api_key: …`. */
private val LISTED_NAME = Regex("""(?im)^([ \t]*(?:[-+][ \t]*){1,3}$SECRET_NAME[ \t]*:[ \t]*)([^\s{\[|>].*)$""")

/** `password: |` with the value on the lines under it, which stand further in. */
private val BLOCK_VALUE = Regex("""(?im)^([ \t]*)((?:- +)?["']?$SECRET_NAME["']?[ \t]*:[ \t]*[|>][-+0-9]{0,3}[ \t]*)\n((?:\1[ \t]+\S.*(?:\n|$))+)""")

/** The names of an env file that say `pass` or a key and are not known elsewhere: `DB_PASS=…`. */
private val ENV_NAME = Regex("""(?m)^([ \t]*(?:export[ \t]+)?[A-Za-z0-9_]{0,40}(?:_PASS|_PWD|PASSPHRASE|PRIVATE_KEY|ACCESS_KEY)[ \t]*=[ \t]*)(\S.*)$""")

/** What stands for no value, or for a number of tokens. */
private val NO_SECRET = Regex("""(?i)["']{2}|null|nil|none|true|false|undefined""")
private val COUNT_OF_TOKENS = Regex("""(?i)tokens["']?\s*(?::|=>?)\s*$""")

private fun masked(name: String, value: String): String {
  val bare = value.trim()
  if (NO_SECRET.matches(bare) || (bare.all { it in '0'..'9' } && COUNT_OF_TOKENS.containsMatchIn(name))) return name + value
  val quote = value.first().takeIf { it == '"' || it == '\'' } ?: return "$name…"
  return "$name$quote…$quote"
}

/** [text] without the values of what is named like a secret in JSON, YAML, env files and code. The number of lines stays. */
private fun maskNamed(text: String): String {
  var out = BLOCK_VALUE.replace(text) { found ->
    val (indent, name, lines) = found.destructured
    "$indent$name\n" + lines.removeSuffix("\n").split('\n').joinToString("\n") { "$indent  …" } + if (lines.endsWith("\n")) "\n" else ""
  }
  for (known in listOf(QUOTED_NAME, NAME_IN_BRACES)) out = known.replace(out) { masked(it.groupValues[1], it.groupValues.last()) }
  out = ESCAPED_NAME.replace(out) { it.groupValues[1] + "…" }
  for (known in listOf(LISTED_NAME, ENV_NAME)) out = known.replace(out) { masked(it.groupValues[1], it.groupValues[2]) }
  return out
}

/**
 * [text] with its private key blocks ([maskKeyBlocks]), the values of names of secrets in settings and code ([maskNamed]) and the secret patterns of the thread list on each line ([j3.git.maskedProse]), bearer tokens, and the token
 * shapes of [TOKEN_STARTS]. A bearer token on the next line also goes, so the number of lines can drop.
 */
internal fun maskSecrets(text: String): String =
  maskBearer(authorizationNextLine.replace(maskNamed(maskKeyBlocks(text))) { "${it.groupValues[1]} …" }).split('\n').joinToString("\n") { line -> TOKEN_SHAPE.replace(j3.git.maskedProse(line), "…") }
