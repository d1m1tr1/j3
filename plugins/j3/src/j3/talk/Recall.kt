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

private val bearer = Regex("""(?i)\b(bearer)\s+(\S+)""")

internal fun maskBearer(text: String): String = bearer.replace(text) { match ->
  if (j3.git.looksLikeBearerToken(match.groupValues[2])) "${match.groupValues[1]} …" else match.value
}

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

/** The end of a name whose value is a secret: `db_password`, `apiKey`, `client_secret`, `AWS_SECRET_ACCESS_KEY`. `token_type`, `passwordPolicy` and `designTokens` are none. */
private const val SECRET_NAME =
  "[A-Za-z0-9_.-]{0,40}(?:token|(?:access|refresh|auth|api)[_-]?tokens|secrets?|passwords?|passwd|passphrase|(?:api|private|access|secret)[_-]?key(?:[_-]?base)?|credentials?|[_-]pass|[_-]pwd)(?:[_-]?(?:value|\\d{1,3}))?"

/** `"password":` in JSON, YAML and code; `'password' =>`. The value can stand on the next line. */
private val QUOTED_NAME = Regex("""(?i)(["'])(?:$SECRET_NAME|pass|pwd)\1\s{0,200}(?::|=>?)\s{0,200}""")

/** The same inside a string of JSON: `\"password\":`. The backslashes before each quote are as many. */
private val ESCAPED_NAME = Regex("""(?i)(?<!\\)(\\{1,8})"(?:$SECRET_NAME|pass|pwd)\1"\s{0,20}:\s{0,20}\1"""")

/** `{ password:` in code and YAML. */
private val NAME_IN_BRACES = Regex("""(?i)[{,(]\s{0,20}$SECRET_NAME\s{0,20}:\s{0,20}""")

/** `const privateKey =` in code: with a string or template literal after it. */
private val NAME_IN_CODE = Regex("""(?i)(?<![A-Za-z0-9_.-])$SECRET_NAME[ \t]{0,20}:?=[ \t]{0,20}(?=["'`])""")

/** At the start of a line, also in a list or a diff: `private_key:`, `- password:`, `+  api_key:`. */
private val NAME_ON_LINE = Regex("""(?im)^[ \t]{0,200}(?:[-+][ \t]{0,20}){0,3}$SECRET_NAME[ \t]{0,20}:[ \t]{1,20}(?=[^\s{\[|>])""")

/** The names of an env file that are not known elsewhere: `DB_PASS=` anywhere on a line. */
private val ENV_NAME = Regex("""(?i)(?<![A-Za-z0-9_])(?:export[ \t]{1,20})?[A-Za-z0-9_]{0,40}(?:_PASS|_PWD|PASSPHRASE|PRIVATE_KEY|ACCESS_KEY)[ \t]{0,20}=[ \t]{0,20}(?=\S)""")

/** `password: |` or `password:` at end of line: the value is on the lines under it, which stand further in. */
private val BLOCK_NAME = Regex("""(?i)^([ \t]{0,200})(?:- {1,20})?["']?$SECRET_NAME["']?[ \t]{0,20}:(?:[ \t]{0,20}[|>][-+0-9]{0,3})?[ \t]{0,200}\r?$""")

/** What stands for no value. */
private val NO_SECRET = Regex("""(?i)["']{2}|null|nil|none|true|false|undefined""")

/** The names whose value is a path as a rule: `pwd` for the folder, `credentials` for the file with them. Under any other name a value that begins as a path is a secret. */
private val NAME_OF_PATH = Regex("""(?i)(?<![A-Za-z0-9_.-])(?:pwd|[A-Za-z0-9_.-]{0,40}credentials?)["']?\s{0,200}(?::|=>?)\s{0,200}$""")
private val PATH = Regex("""["']?~?/[^"'\n]{0,400}["']?""")

/** Names with `token` in them that say by themselves that it is a secret one. In `designToken` and `token_type` it can be another thing. */
private val SECRET_TOKEN = Regex(
  "(?i)(?:^|[^A-Za-z0-9_.-])tokens?(?:[_-]?(?:value|\\d{1,3}))?$|(?:access|refresh|auth|api|bearer|session|secret|bot|deploy|personal|security|csrf|xsrf|jwt|npm|github|gitlab|slack)[_.-]?tokens?(?:[_-]?(?:value|\\d{1,3}))?$",
)
private val OTHER_SECRET = Regex("""(?i)secret|password|passwd|passphrase|credential|(?:api|private|access)[_-]?key|[_-]pass|[_-]pwd|\b(?:pass|pwd)[ \t]{0,20}=""")
private val NAME_WORDS = Regex("[A-Za-z0-9_.-]+(?=[^A-Za-z0-9_.-]*$)")

/** Whether the name at the end of [name] only has `token` in it, so that its value decides. */
private fun onlyToken(name: String): Boolean {
  val said = NAME_WORDS.find(name.takeLast(300))?.value ?: return false
  return "token" in said.lowercase() && !SECRET_TOKEN.containsMatchIn(said) && !OTHER_SECRET.containsMatchIn(said)
}

/** Whether [value] is no word that somebody would write there: long enough, and letters and digits mixed. `primaryBlue500` and `blue-500-dark` are words. */
private fun looksSecret(value: String): Boolean {
  val bare = value.take(4_000).trim().trim('"', '\'', ',', ';')
  if (bare.length < 8 || bare.any { it.isWhitespace() }) return false
  if (bare.length >= 20 && bare.count { it in '0'..'9' } >= 4 && bare.any { it.isLetter() }) return true
  return bare.split('-', '_', '.').any { part -> part.length >= 4 && part.any { it in '0'..'9' } && part.any { it.isLetter() } && !WORD_AND_NUMBER.matches(part) }
}
/** Whether something in the [rest] of a line may be a secret. A rest that is too long to be looked at may be. */
private fun hasSecret(rest: String): Boolean =
  rest.length > 4_000 || OTHER_SECRET.containsMatchIn(rest) || rest.split(' ', '\t', ',', ';', '=', ':').any { looksSecret(it) || SECRET_TOKEN.containsMatchIn(it) }

private val WORD_AND_NUMBER = Regex("[A-Za-z]+[0-9]{1,4}")
private val COUNT_OF_TOKENS = Regex("""(?i)tokens["']?\s{0,20}(?::|=>?)\s{0,20}$""")

/** The end of the string in quotes that begins at [from], behind its last quote; without one, the end of its line. */
private fun stringEnd(text: String, from: Int): Int {
  var i = from + 1
  while (i < text.length && text[i] != '\n') {
    if (text[i] == '\\' && i + 1 < text.length && text[i + 1] != '\n') i += 2
    else if (text[i] == text[from]) return i + 1
    else i++
  }
  return i
}

/** Where a value with no quotes ends besides its line: anywhere on it, at the end of its place between commas and brackets, or behind its first word. */
private enum class Ends(val at: String) { LINE(""), PLACE(",}])"), WORD(",}])({ \t") }

private fun bareEnd(text: String, from: Int, ends: Ends): Int {
  var i = from
  while (i < text.length && text[i] != '\n' && text[i] != '\r' && text[i] !in ends.at) i++
  return i
}

private fun isNoSecret(name: String, value: String): Boolean =
  NO_SECRET.matches(value) || (PATH.matches(value) && NAME_OF_PATH.containsMatchIn(name)) || (onlyToken(name) && !looksSecret(value))

/** What stands in [text] in place of the value at [from], and where the value ends; null when none is there or it is no secret. */
private fun maskedValue(text: String, name: String, from: Int, ends: Ends, bare: (String) -> Boolean): Pair<String, Int>? {
  val first = text.getOrNull(from) ?: return null
  if (first == '"' || first == '\'' || first == '`') {
    val end = stringEnd(text, from)
    return if (isNoSecret(name, text.substring(from, end))) null else "$first…$first" to end
  }
  if (first == '[') {
    // Each string of the list. A list of anything else is no value.
    val out = StringBuilder("[")
    var i = from + 1
    while (i < text.length && text[i] != ']') {
      if (text[i] == '"' || text[i] == '\'') {
        out.append(text[i]).append('…').append(text[i])
        i = stringEnd(text, i)
      }
      else if (text[i].isWhitespace() || text[i] == ',') out.append(text[i++])
      else return null
    }
    return if ('…' in out) out.toString() to i else null
  }
  if (first == '{') return null
  val end = bareEnd(text, from, ends)
  val value = text.substring(from, end).trim()
  return if (value.isEmpty() || value == "…" || isNoSecret(name, value) || !bare(value) || (value.all { it in '0'..'9' } && COUNT_OF_TOKENS.containsMatchIn(name))) null
         else "…" + text.substring(from, end).takeLastWhile { it.isWhitespace() } to end
}

/** [text] with the value behind each [name] taken out. */
private fun maskBehind(text: String, name: Regex, ends: Ends, bare: (String) -> Boolean = { true }): String {
  var found = name.find(text) ?: return text
  val out = StringBuilder(text.length)
  var at = 0
  while (true) {
    val from = found.range.last + 1
    val value = maskedValue(text, found.value, from, ends, bare)
    out.append(text, at, from)
    at = from
    if (value != null) {
      out.append(value.first)
      at = value.second
    }
    // A name can stand behind the comma that ended the value before.
    found = name.find(text, at) ?: break
  }
  return out.append(text, at, text.length).toString()
}

private fun maskEscaped(text: String): String {
  var found = ESCAPED_NAME.find(text) ?: return text
  val out = StringBuilder(text.length)
  var at = 0
  while (true) {
    val from = found.range.last + 1
    val depth = found.groupValues[1].length
    var i = from
    var slashes = 0
    // To the quote with as many backslashes before it as the name has: one with more stands in the value.
    while (i < text.length && text[i] != '\n' && !(text[i] == '"' && slashes == depth)) {
      slashes = if (text[i] == '\\') slashes + 1 else 0
      i++
    }
    val end = if (i < text.length && text[i] == '"') i - depth else i
    out.append(text, at, from)
    if (end > from) out.append('…')
    at = maxOf(end, from)
    found = ESCAPED_NAME.find(text, at) ?: break
  }
  return out.append(text, at, text.length).toString()
}

/** The lines under a `password: |` or `password:`, each as `…`. */
private fun maskBlocks(text: String): String {
  if ('|' !in text && '>' !in text && ':' !in text) return text
  var indent: Int? = null
  return text.split('\n').joinToString("\n") { line ->
    val deep = line.length - line.trimStart(' ', '\t').length
    val open = indent
    if (open != null && line.isNotBlank() && deep > open) return@joinToString line.take(deep) + "…" + if (line.endsWith('\r')) "\r" else ""
    if (open == null || line.isNotBlank()) indent = BLOCK_NAME.find(line)?.let { it.groupValues[1].length }
    line
  }
}

/** [text] without the values of what is named like a secret in JSON, YAML, env files and code. The number of lines stays. */
private fun maskNamed(text: String): String {
  var out = maskEscaped(maskBlocks(text))
  out = maskBehind(out, QUOTED_NAME, Ends.PLACE)
  // With no quotes the value has to look like one: `{ password: string }` is a type, and `options.token` is code.
  out = maskBehind(out, NAME_IN_BRACES, Ends.WORD) { value -> value.any { it in '0'..'9' } && '.' !in value }
  out = maskBehind(out, NAME_IN_CODE, Ends.PLACE)
  out = maskBehind(out, NAME_ON_LINE, Ends.LINE)
  return maskBehind(out, ENV_NAME, Ends.LINE)
}

/**
 * [text] with its private key blocks ([maskKeyBlocks]), the values of names of secrets in settings and code ([maskNamed]) and the secret patterns of the thread list on each line ([j3.git.maskedProse]), bearer tokens, and the token
 * shapes of [TOKEN_STARTS]. A bearer token on the next line also goes, so the number of lines can drop.
 */
internal fun maskSecrets(text: String): String =
  maskBearer(authorizationNextLine.replace(maskNamed(maskKeyBlocks(text))) { "${it.groupValues[1]} …" }).split('\n').joinToString("\n") { line -> TOKEN_SHAPE.replace(j3.git.maskedProse(line) { name, rest -> !onlyToken(name) || hasSecret(rest) }, "…") }
