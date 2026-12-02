package j3.code.css

import j3.code.Decl
import j3.code.FileSymbols
import j3.code.Lang
import j3.code.LanguageParser
import j3.code.SymbolKind
import j3.code.Use

/**
 * The classes and ids markup names (HTML, Vue and Svelte templates): each word of a `class="…"` and the `id="…"` of a
 * tag, Svelte's `class:name`, and the plain names a Vue `:class` / `v-bind:class` expression writes (its strings, its
 * objects' keys), as uses with [CSS_MARKUP] in [Use.labels]. A `<style>` block is a stylesheet ([CssParser], by its
 * `lang`): what it declares is the file's; in a Vue `<style scoped>` and in any Svelte `<style>` it is the
 * component's own ([CSS_SCOPED] in [Decl.type], seen in this file only). What `<script>` holds and comments are passed over.
 */
object MarkupParser : LanguageParser {
  override fun parse(text: String, fileName: String): FileSymbols = try {
    val styles = ArrayList<IntArray>()
    val uses = markupUses(text, styles)
    val decls = ArrayList<Decl>()
    val headings = ArrayList<Decl>()
    var broken = false
    val svelte = fileName.lowercase().endsWith(".svelte")
    for ((from, to, flags) in styles.take(STYLES_MAX).map { Triple(it[0], it[1], it[2]) }) {
      // The block alone, at its own offsets: everything around it blanked out, its lines kept.
      val masked = CharArray(text.length) { if (it in from until to || text[it] == '\n') text[it] else ' ' }
      val dialect = when (flags and LANG_MASK) { LANG_SCSS -> "style.scss"; LANG_LESS -> "style.less"; else -> "style.css" }
      val sheet = CssParser.parse(String(masked), dialect)
      broken = broken || sheet.broken
      val scoped = svelte || flags and SCOPED != 0
      for (decl in sheet.decls) decls += if (scoped && decl.scope == null) decl.copy(scope = 0..text.length, exported = false, type = CSS_SCOPED) else decl
      uses += sheet.uses
      headings += sheet.headings
    }
    uses.sortBy { it.start }
    FileSymbols(Lang.HTML, null, decls, uses, emptyList(), broken, headings)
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

private const val STYLES_MAX = 16
private const val SCOPED = 4
private const val LANG_MASK = 3
private const val LANG_SCSS = 1
private const val LANG_LESS = 2

/** [Decl.type] of what a component's own `<style>` declares: that component's, not the document's. */
internal const val CSS_SCOPED = "scoped"

/** The helpers that make a class string of their arguments (`cx('a', { b: on })`): what other functions are given is not a class. */
private val CLASS_HELPERS = setOf("cx", "clsx", "classnames", "classNames", "cn", "twMerge", "twJoin")

private const val EXPRESSION_STEPS = 20_000

private fun stringClose(text: String, at: Int, to: Int): Int {
  val quote = text[at]
  var k = at + 1
  while (k < to && text[k] != quote) k += if (text[k] == '\\') 2 else 1
  return minOf(k, to)
}

/** Where the bracket at [at] closes, strings and template literals passed over; [to] when it does not before it. */
internal fun codeClose(text: String, at: Int, to: Int): Int {
  var depth = 0
  var k = at
  while (k < to) {
    val c = text[k]
    when (c) {
      '\'', '"', '`' -> {
        k = stringClose(text, k, to) + 1
        continue
      }
      '{', '[', '(' -> depth++
      '}', ']', ')' -> if (--depth == 0) return k
    }
    k++
  }
  return to
}

/**
 * The class names an expression of code between [from] and [to] writes in plain letters, as markup uses: the words of
 * its strings and of its template literals' plain parts (a word against `${…}` is completed by code, so none), and
 * the keys of its objects (`{ active: on }`). What a call of anything but a class helper is given is passed over.
 */
internal fun expressionClasses(text: String, from: Int, to: Int, out: MutableList<Use>) {
  var k = from
  var last = ' '
  var steps = 0
  val objects = ArrayList<Boolean>()
  while (k < to && steps++ < EXPRESSION_STEPS) {
    val c = text[k]
    when {
      c.isWhitespace() -> {
        k++
        continue
      }
      c == '\'' || c == '"' -> {
        val end = stringClose(text, k, to)
        markupWords(text, k + 1, end, SymbolKind.TYPE, out, templates = false)
        k = end + 1
      }
      c == '`' -> {
        var j = k + 1
        var part = j
        while (j < to && text[j] != '`') {
          if (text[j] == '\\') {
            j += 2
            continue
          }
          if (text[j] == '$' && j + 1 < to && text[j + 1] == '{') {
            val close = codeClose(text, j + 1, to)
            plainPart(text, part, j, out, before = part > k + 1, after = true)
            expressionClasses(text, j + 2, close, out)
            j = close + 1
            part = j
            continue
          }
          j++
        }
        plainPart(text, part, minOf(j, to), out, before = part > k + 1, after = false)
        k = j + 1
      }
      c.isLetter() || c == '_' || c == '$' -> {
        var j = k
        while (j < to && (text[j].isLetterOrDigit() || text[j] == '_' || text[j] == '$')) j++
        val word = text.substring(k, j)
        var next = j
        while (next < to && text[next].isWhitespace()) next++
        when {
          next < to && text[next] == '(' -> {
            // A class helper's arguments are read on; any other call's are not.
            if (word in CLASS_HELPERS && (k == from || text[k - 1] != '.')) {
              objects += false
              k = next + 1
              last = '('
              continue
            }
            k = codeClose(text, next, to) + 1
            last = ')'
            continue
          }
          next < to && text[next] == ':' && objects.lastOrNull() == true && (last == '{' || last == ',') ->
            markupWords(text, k, j, SymbolKind.TYPE, out, templates = false)
        }
        k = j
        last = 'a'
        continue
      }
      c == '{' -> {
        objects += true
        k++
      }
      c == '[' || c == '(' -> {
        objects += false
        k++
      }
      c == '}' || c == ']' || c == ')' -> {
        if (objects.isNotEmpty()) objects.removeAt(objects.size - 1)
        k++
      }
      else -> k++
    }
    last = c
  }
}

/** The words of a template literal's plain part between [from] and [to]; the one against code on either side is not whole. */
private fun plainPart(text: String, from: Int, to: Int, out: MutableList<Use>, before: Boolean, after: Boolean) {
  val found = ArrayList<Use>()
  markupWords(text, from, to, SymbolKind.TYPE, found, templates = false)
  for (use in found) {
    val touchesBefore = before && use.start == from
    val touchesAfter = after && use.start + use.name.length == to
    if (!touchesBefore && !touchesAfter) out += use
  }
}

private fun markupUses(text: String, styles: MutableList<IntArray>): ArrayList<Use> {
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
    var styleFlags = 0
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
      if (tag == "style") {
        if (lower == "scoped") styleFlags = styleFlags or SCOPED
        if (lower == "lang" && valueFrom >= 0) {
          when (text.substring(valueFrom, valueTo).trim().lowercase()) {
            "scss" -> styleFlags = styleFlags or LANG_SCSS
            "less" -> styleFlags = styleFlags or LANG_LESS
            "css", "postcss" -> Unit
            // A dialect not read (`sass`, `stylus`): the block is not a stylesheet here.
            else -> styleFlags = styleFlags or LANG_MASK
          }
        }
      }
      when {
        // Vue: `:class="{ active: on }"`, `v-bind:class="['a', b]"`.
        valueFrom >= 0 && (lower == ":class" || lower == "v-bind:class") -> expressionClasses(text, valueFrom, valueTo, out)
        valueFrom >= 0 && (lower == "class" || lower == "classname") -> markupWords(text, valueFrom, valueTo, SymbolKind.TYPE, out)
        valueFrom >= 0 && lower == "id" -> markupWords(text, valueFrom, valueTo, SymbolKind.CONSTANT, out)
        // Svelte: `class:active={on}`.
        lower.startsWith("class:") && name.length > 6 -> markupWords(text, nameFrom + 6, nameFrom + name.length, SymbolKind.TYPE, out)
      }
    }
    i = minOf(n, k + 1)
    if (tag == "script" || tag == "style") {
      val e = text.indexOf("</$tag", i, ignoreCase = true)
      val end = if (e < 0) n else e
      if (tag == "style" && styleFlags and LANG_MASK != LANG_MASK) styles += intArrayOf(i, end, styleFlags)
      i = end
    }
  }
  return out
}
