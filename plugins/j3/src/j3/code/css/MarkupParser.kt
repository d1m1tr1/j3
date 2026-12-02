package j3.code.css

import j3.code.FileSymbols
import j3.code.Lang
import j3.code.LanguageParser
import j3.code.SymbolKind
import j3.code.Use

/**
 * The classes and ids markup names (HTML, Vue and Svelte templates): each word of a `class="…"` and the `id="…"` of a
 * tag, and Svelte's `class:name`, as uses with [CSS_MARKUP] in [Use.labels]. It declares nothing. What `<script>`
 * and `<style>` hold, comments, and attributes bound to code (`:class`) are passed over.
 */
object MarkupParser : LanguageParser {
  override fun parse(text: String, fileName: String): FileSymbols = try {
    FileSymbols(Lang.HTML, null, emptyList(), markupUses(text), emptyList(), false)
  }
  catch (_: RuntimeException) {
    FileSymbols(Lang.HTML, null, emptyList(), emptyList(), emptyList(), true)
  }
}

private const val NAME_MAX = 200

/** The words of [value] that are names of a stylesheet, starting at [from] in the text, as uses of [role]. */
internal fun markupWords(text: String, from: Int, to: Int, role: SymbolKind, out: MutableList<Use>, templates: Boolean = true) {
  var k = from
  var braces = 0
  while (k < to) {
    if (!templates) {
      // JSX: a string's braces are letters, and a word that holds one is no class.
      while (k < to && text[k].isWhitespace()) k++
      val start = k
      while (k < to && !text[k].isWhitespace()) k++
      word(text, start, k, role, out)
      continue
    }
    // What a template writes in braces (`{ active }`, `{{ x }}`) is code whose value is not known: no word of it is a class.
    if (text[k] == '{') {
      braces++
      k++
      continue
    }
    if (text[k] == '}') {
      if (braces > 0) braces--
      k++
      continue
    }
    if (braces > 0 || text[k].isWhitespace()) {
      k++
      continue
    }
    val start = k
    while (k < to && !text[k].isWhitespace() && text[k] != '{' && text[k] != '}') k++
    // A word against a brace is a part of a class that code completes (`card{suffix}`): not known.
    val touches = (start > from && text[start - 1] == '}') || (k < to && (text[k] == '{' || text[k] == '}'))
    if (!touches) word(text, start, k, role, out)
  }
}

private fun word(text: String, start: Int, k: Int, role: SymbolKind, out: MutableList<Use>) {
  if (k > start && k - start <= NAME_MAX && (text[start].isLetter() || text[start] == '_' || text[start] == '-' || text[start].code >= 0x80) &&
      (start until k).all { cssNamePart(text[it]) }) {
    out += Use(text.substring(start, k), start, null, false, role, CSS_MARKUP)
  }
}

private fun markupUses(text: String): List<Use> {
  val n = text.length
  val out = ArrayList<Use>()
  var i = 0
  while (i < n) {
    if (text.startsWith("<!--", i)) {
      val e = text.indexOf("-->", i + 4)
      i = if (e < 0) n else e + 3
      continue
    }
    if (text[i] != '<' || i + 1 >= n || !text[i + 1].isLetter()) {
      i++
      continue
    }
    var k = i + 1
    while (k < n && (text[k].isLetterOrDigit() || text[k] == '-' || text[k] == ':' || text[k] == '.')) k++
    val tag = text.substring(i + 1, k).lowercase()
    // The attributes, up to the `>` that ends the tag.
    while (k < n && text[k] != '>') {
      if (text[k].isWhitespace() || text[k] == '/') {
        k++
        continue
      }
      val nameFrom = k
      while (k < n && !text[k].isWhitespace() && text[k] != '=' && text[k] != '>' && text[k] != '/' && text[k] != '"' && text[k] != '\'') k++
      if (k == nameFrom) {
        k++
        continue
      }
      val name = text.substring(nameFrom, k)
      var j = k
      while (j < n && text[j].isWhitespace()) j++
      var valueFrom = -1
      var valueTo = -1
      if (j < n && text[j] == '=') {
        j++
        while (j < n && text[j].isWhitespace()) j++
        if (j < n && (text[j] == '"' || text[j] == '\'')) {
          val quote = text[j]
          val end = text.indexOf(quote, j + 1).let { if (it < 0) n else it }
          valueFrom = j + 1
          valueTo = end
          j = minOf(n, end + 1)
        }
        else {
          valueFrom = j
          while (j < n && !text[j].isWhitespace() && text[j] != '>') j++
          valueTo = j
        }
        k = j
      }
      val lower = name.lowercase()
      when {
        valueFrom >= 0 && (lower == "class" || lower == "classname") -> markupWords(text, valueFrom, valueTo, SymbolKind.TYPE, out)
        valueFrom >= 0 && lower == "id" -> markupWords(text, valueFrom, valueTo, SymbolKind.CONSTANT, out)
        // Svelte: `class:active={on}`.
        lower.startsWith("class:") && name.length > 6 -> markupWords(text, nameFrom + 6, nameFrom + name.length, SymbolKind.TYPE, out)
      }
    }
    i = minOf(n, k + 1)
    if (tag == "script" || tag == "style") {
      val e = text.indexOf("</$tag", i, ignoreCase = true)
      i = if (e < 0) n else e
    }
  }
  return out
}
