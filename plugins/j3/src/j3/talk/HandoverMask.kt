package j3.talk

import j3.git.OPTION_SECRET
import j3.git.ADDRESS_CREDENTIALS

/*
 * The mask of a conversation that goes to another agent. [maskSecrets] is for a list and an excerpt: it can take the
 * rest of a line with a secret. A conversation must keep its words, so here only the value of a secret goes.
 */

private const val NAMED = "[A-Za-z0-9_.-]{0,80}(?:token|secret|password|passwd|passphrase|[_-]pwd|api[_-]?key|credential)[A-Za-z0-9_.-]{0,80}"

/** A quoted value with its quotes, also with no closing one, or the characters up to the next space that no `\` stands before. */
private const val VALUE = "\"(?:\\\\.|[^\"\\\\\\r\\n])*+\"?|'[^'\\r\\n]*+'?|(?:[^\\s\"'\\\\]|\\\\.)(?:[^\\s\\\\]|\\\\.)*+"

/** `API_KEY=…` and `token := …`, not a comparison. The value alone. */
private val ASSIGNED = Regex("(?i)(?<![A-Za-z0-9_.-])($NAMED[\"']?\\]?[ \\t]*:?=(?![=>~])[ \\t]*)($VALUE)")

/** A line of a settings file with spaces around its `=`: the value is the rest of the line. */
private val SETTING = Regex("(?im)^([ \\t]*$NAMED[ \\t]+=[ \\t]+)(\\S.*)$")

/** A name with `:` at the start of a line, also in a list: `password: …`. The value is the rest of the line. */
private val LABELLED = Regex("(?im)^([ \\t]*(?:[-*+][ \\t]+)?(?:export[ \\t]+)?$NAMED[ \\t]*:[ \\t]*)(\\S.*)$")

/** `"api_key": "…"`, as in JSON. */
private val QUOTED_NAME = Regex("(?i)([\"']$NAMED[\"'][ \\t]*:[ \\t]*)(\"(?:\\\\.|[^\"\\\\\\r\\n])*+\"?|'[^'\\r\\n]*+'?)")

/** `"X-Api-Key: …"`: a header in quotes. */
private val QUOTED_HEADER = Regex("(?i)([\"']$NAMED[ \\t]*:[ \\t]*)([^\"'\\s][^\"'\\r\\n]*+)")

private val BEARER_VALUE = Regex("(?i)\\b(bearer(?:[ \\t]++|[ \\t]*+\\r?\\n[ \\t]*+)[\"']?)([A-Za-z0-9._~+/=-]+)")

/** The schemes of a header that have one value after them. */
private const val SCHEMES = "bearer|basic|token|apikey|negotiate|ntlm"

/** The name of the header, and what stands between it and its value. The value can start on the next line. */
private val AUTHORIZATION = Regex("(?i)\\b(authorization[\"']?[ \\t]*+[:=,][ \\t]*+(?:\\r?\\n[ \\t]*+)?[\"']?)((?:$SCHEMES)[ \\t]++[\"'][^\"'\\r\\n]++|[^\"'\\r\\n]*[^\"'\\s])")

/** The schemes whose credential is a list of parts, with quotes in it: all of the line goes. */
private val AUTHORIZATION_PARTS = Regex("(?i)\\b(authorization[\"']?[ \\t]*+[:=,][ \\t]*+[\"']?)(?:digest|hawk|oauth|signature|mac|aws4-[a-z0-9-]+|scram-[a-z0-9-]+)[ \\t]++[^\\r\\n]{0,400}?=[^\\r\\n]*+")

/** `authorization` and then a value with no sign between them. */
private val AUTHORIZATION_BARE = Regex("(?i)\\b(authorization[ \\t]+)(?=[A-Za-z._~+/=-]*[0-9])([A-Za-z0-9._~+/=-]{8,})")

/** A scheme with its value, which can stand in quotes. The closing quote is not here. */
private val ONE_VALUE = Regex("(?i)^((?:$SCHEMES)[ \\t]+)([\"'].+|\\S+)")

/** Words that follow a name of a secret in a sentence. None of them is a secret. */
private val PROSE = (
  "a an and are argument as at auth authentication authorization be because but by can check checks credential credentials does flag for from has header headers " +
  "if in instead is it its key keys must not of on option options or parameter scheme schemes should so string switch that the then this to token tokens " +
  "type types value values was we were when which will with you"
  ).split(' ').toSet()

private fun prose(word: String): Boolean = word.trim('.', ',', ';', ':', '!', '?', ')', '(', '"', '\'', '`').lowercase() in PROSE

/** The value [text] is no secret: nothing, a name for one (`$TOKEN`, `<token>`), or a word of a language (`null`). */
private fun noSecret(text: String): Boolean {
  val bare = text.trim().trim('"', '\'', '`').trimEnd(';', ',', '.', ')')
  return bare.isEmpty() || bare.lowercase() in setOf("null", "nil", "none", "undefined", "true", "false", "…") ||
         PLACEHOLDER.matches(bare)
}

private val PLACEHOLDER = Regex("\\$[A-Za-z_][A-Za-z0-9_]*|\\$\\{[A-Za-z_][A-Za-z0-9_]*\\}|<[A-Za-z][A-Za-z0-9 _-]*>|\\*+|\\.{3}|process\\.env\\.[A-Za-z0-9_]+")

private val COUNTED = Regex("(?i)tokens|token_?(?:count|limit)|(?:max|min|num|n)_?tokens?")

/** Whether [value] after [name] is the number of its tokens: `max_tokens = 4096`. */
private fun counts(name: String, value: String): Boolean = COUNTED.containsMatchIn(name) && value.trimEnd(';', ',', '.', ')').let { it.length <= 7 && it.isNotEmpty() && it.all { c -> c.isDigit() || c == ',' } }

/** How many backticks opened the code that [before] ends in, on its last line; 0 when it ends in no code. */
private fun openTicks(before: String): Int {
  var open = 0
  for (run in TICKS.findAll(before, before.lastIndexOf('\n') + 1)) open = if (open == 0) run.value.length else if (run.value.length == open) 0 else open
  return open
}

private val TICKS = Regex("`+")

/** What may follow the end of code that stands in a sentence: only signs that end a part of it, as they stay with the backtick. */
private const val AFTER_CODE = "[.,;:!?)]*"
private val TO_THE_END = Regex(AFTER_CODE)
private val TO_A_SPACE = Regex("$AFTER_CODE(?:\\s|$)")

/**
 * The end of [value], which goes: the backticks that close the code which [before] opened, with the signs after them.
 * Nothing else of a value ever stays: what stands behind a backtick in the middle of it can be a part of the secret.
 * With [line], [value] is the rest of a line, and code that closes in it is closed after the sign too. Empty for none.
 */
private fun afterCode(before: String, value: String, line: Boolean = false): String {
  val open = openTicks(before)
  // The end of a value in quotes is its quote.
  if (open == 0 || value.firstOrNull().let { it == '"' || it == '\'' }) return ""
  val run = TICKS.findAll(value).firstOrNull { it.value.length == open && TO_A_SPACE.matchesAt(value, it.range.last + 1) } ?: return ""
  val rest = value.substring(run.range.last + 1)
  return if (TO_THE_END.matches(rest)) run.value + rest else if (line) run.value else ""
}

/** `…` in the place of [value], with the quotes that the value has, and with the end of the code that it stands in ([before]). */
private fun masked(value: String, before: String): String {
  val quote = value.firstOrNull()?.takeIf { it == '"' || it == '\'' }?.toString().orEmpty()
  return "$quote…$quote" + afterCode(before, value)
}

/** Whether a quote closes what [found] matched in [text]: the quote is then the end of the value, and no backtick in it closes code. */
private fun endsAtQuote(text: String, found: MatchResult): Boolean = text.getOrNull(found.range.last + 1).let { it == '"' || it == '\'' }

private fun Regex.valueMasked(text: String, keeps: (name: String, value: String) -> Boolean): String = replace(text) {
  val (name, value) = it.destructured
  if (keeps(name, value)) it.value else name + masked(value, if (endsAtQuote(text, it)) "" else text.take(it.range.first))
}

/** `const token = await login()` */
private val DECLARES = Regex("\\b(?:const|let|var|val|final|auto|String)[ \\t]+$")

/** The bearer of a sentence: a word in small letters after `bearer` in small letters, or any plain word on the next line. */
private fun plainAfterBearer(name: String, value: String): Boolean {
  val word = value.trimEnd('.', ',')
  if (word.length > 14 || !word.all { it.isLetter() || it == '-' }) return false
  return word.drop(1).none { it.isUpperCase() } && ('\n' in name || (name[0] == 'b' && !word[0].isUpperCase()))
}

/** The names whose value can be a sentence: what stands behind one goes, whatever it reads like. */
private val PASSPHRASE = Regex("(?i)pass|pwd|secret|credential")

/** A sentence and no value of [name]: it starts with a word of [PROSE], and four or more words follow. Never for a password, which can be one. */
private fun sentence(name: String, value: String): Boolean = !PASSPHRASE.containsMatchIn(name) && value.trim().split(Regex("\\s+")).let { it.size >= 5 && prose(it.first()) }

/** [credentials], what follows `Authorization:`, with the secret taken out. [before] is the text in front of the header. */
private fun authorizationMasked(credentials: String, before: String): String {
  ONE_VALUE.find(credentials)?.let { one ->
    val (scheme, value) = one.destructured
    if (value[0] == '"' || value[0] == '\'') return if (noSecret(value)) credentials else "$scheme${value[0]}…"
    return if (noSecret(value) || prose(value)) credentials else scheme + "…" + afterCode(before, value) + credentials.substring(one.range.last + 1)
  }
  val words = credentials.trim().split(Regex("\\s+"))
  // `Authorization: fix the role checks` is a heading. A credential has no three plain words.
  val plain = words.size >= 3 && words.take(3).all { word -> word.trimEnd('.', ',', ';', ':').all { it.isLetter() || it == '-' } } && '=' !in credentials
  return if (noSecret(credentials) || plain || (words.size > 1 && prose(words.first()))) credentials else "…" + afterCode(before, credentials, line = true)
}

/** [text] with the value of each secret that j3 knows by its shape as `…`, and each other word as it was. */
internal fun maskValues(text: String): String {
  var out = ADDRESS_CREDENTIALS.replace(text, "://…@")
  out = out.let { all -> AUTHORIZATION_PARTS.replace(all) { "${it.groupValues[1]}…" + afterCode(all.take(it.range.first), it.value.substring(it.groupValues[1].length), line = true).takeUnless { _ -> endsAtQuote(all, it) }.orEmpty() } }
  out = out.let { all -> AUTHORIZATION.replace(all) { it.groupValues[1] + authorizationMasked(it.groupValues[2], if (endsAtQuote(all, it)) "" else all.take(it.range.first)) } }
  out = AUTHORIZATION_BARE.replace(out) { "${it.groupValues[1]}…" }
  out = BEARER_VALUE.valueMasked(out) { name, value -> prose(value) || noSecret(value) || plainAfterBearer(name, value) }
  out = OPTION_SECRET.replace(out) { option ->
    val name = option.groupValues[1]
    val value = option.value.substring(name.length).trimStart()
    if (noSecret(value) || (prose(value) && value[0].isLetter())) option.value else option.value.dropLast(value.length) + masked(value, out.take(option.range.first))
  }
  val keeps = { name: String, value: String -> noSecret(value) || counts(name, value) }
  out = QUOTED_NAME.valueMasked(out, keeps)
  out = QUOTED_HEADER.valueMasked(out) { name, value -> keeps(name, value) || sentence(name, value) }
  out = SETTING.valueMasked(out) { name, value -> keeps(name, value) || sentence(name, value) }
  out = LABELLED.valueMasked(out) { name, value -> keeps(name, value) || sentence(name, value) }
  out = ASSIGNED.replace(out) { found ->
    val (name, value) = found.destructured
    // A declaration in code: what stands there without quotes is a name or a call, and no text.
    val code = value[0].isLetter() && DECLARES.containsMatchIn(out.substring(maxOf(0, found.range.first - 12), found.range.first))
    if (code || keeps(name, value)) found.value else name + masked(value, out.take(found.range.first))
  }
  return TOKEN_SHAPE.replace(out, "…")
}
