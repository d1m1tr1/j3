package j3.code

private class NotJson : RuntimeException() {
  override fun fillInStackTrace(): Throwable = this
}

private const val JSON_DEPTH = 64

/**
 * The object a JSON text holds, as maps, lists, strings, numbers (Double), booleans and null; null when the text is
 * not one object of JSON, or nests deeper than a configuration file does. Reads a `composer.json`, a `package.json`,
 * a `tsconfig.json`; never throws, and takes time in proportion to the text.
 */
internal fun jsonObject(text: String): Map<String, Any?>? = try {
  val reader = JsonReader(text)
  val value = reader.value(0)
  reader.blanks()
  @Suppress("UNCHECKED_CAST")
  if (reader.at == text.length) value as? Map<String, Any?> else null
}
catch (_: NotJson) {
  null
}

/** As [jsonObject], but a text in which an object names one key twice is no JSON here: of two values one would be lost without a word. */
internal fun jsonObjectOnce(text: String): Map<String, Any?>? = try {
  val reader = JsonReader(text, once = true)
  val value = reader.value(0)
  reader.blanks()
  @Suppress("UNCHECKED_CAST")
  if (reader.at == text.length) value as? Map<String, Any?> else null
}
catch (_: NotJson) {
  null
}

private class JsonReader(private val text: String, private val once: Boolean = false) {
  var at = 0

  fun blanks() {
    while (at < text.length && (text[at] == ' ' || text[at] == '\n' || text[at] == '\t' || text[at] == '\r' || text[at] == '\uFEFF')) at++
  }

  private fun fail(): Nothing = throw NotJson()

  private fun expect(c: Char) {
    if (at >= text.length || text[at] != c) fail()
    at++
  }

  fun value(depth: Int): Any? {
    if (depth > JSON_DEPTH) fail()
    blanks()
    if (at >= text.length) fail()
    return when (val c = text[at]) {
      '{' -> {
        at++
        val out = LinkedHashMap<String, Any?>()
        blanks()
        if (at < text.length && text[at] == '}') {
          at++
          return out
        }
        while (true) {
          blanks()
          val key = string()
          blanks()
          expect(':')
          if (once && out.containsKey(key)) fail()
          out[key] = value(depth + 1)
          blanks()
          if (at < text.length && text[at] == ',') at++
          else {
            expect('}')
            return out
          }
        }
        @Suppress("UNREACHABLE_CODE")
        out
      }
      '[' -> {
        at++
        val out = ArrayList<Any?>()
        blanks()
        if (at < text.length && text[at] == ']') {
          at++
          return out
        }
        while (true) {
          out += value(depth + 1)
          blanks()
          if (at < text.length && text[at] == ',') at++
          else {
            expect(']')
            return out
          }
        }
        @Suppress("UNREACHABLE_CODE")
        out
      }
      '"' -> string()
      't' -> word("true", true)
      'f' -> word("false", false)
      'n' -> word("null", null)
      else -> {
        if (c != '-' && c !in '0'..'9') fail()
        val start = at
        at++
        while (at < text.length && (text[at] in '0'..'9' || text[at] == '.' || text[at] == 'e' || text[at] == 'E' || text[at] == '+' || text[at] == '-')) at++
        if (at - start > 40) fail()
        text.substring(start, at).toDoubleOrNull() ?: fail()
      }
    }
  }

  private fun word(word: String, value: Any?): Any? {
    if (!text.startsWith(word, at)) fail()
    at += word.length
    return value
  }

  private fun string(): String {
    expect('"')
    val out = StringBuilder()
    while (true) {
      if (at >= text.length) fail()
      val c = text[at++]
      when {
        c == '"' -> return out.toString()
        c == '\\' -> {
          if (at >= text.length) fail()
          when (val e = text[at++]) {
            'n' -> out.append('\n')
            't' -> out.append('\t')
            'r' -> out.append('\r')
            'b' -> out.append('\b')
            'f' -> out.append('\u000C')
            'u' -> {
              if (at + 4 > text.length) fail()
              out.append((text.substring(at, at + 4).toIntOrNull(16) ?: fail()).toChar())
              at += 4
            }
            '"', '\\', '/' -> out.append(e)
            else -> fail()
          }
        }
        c < ' ' -> fail()
        else -> out.append(c)
      }
    }
  }
}

/** The members of [map] under [key] when that is an object; else an empty map. */
internal fun jsonMap(map: Map<String, Any?>?, key: String): Map<String, Any?> {
  @Suppress("UNCHECKED_CAST")
  return (map?.get(key) as? Map<String, Any?>) ?: emptyMap()
}

/** The strings a JSON value stands for where one or several are allowed: a string, or a list whose strings are taken. */
internal fun jsonStrings(value: Any?): List<String> = when (value) {
  is String -> listOf(value)
  is List<*> -> value.filterIsInstance<String>()
  else -> emptyList()
}
