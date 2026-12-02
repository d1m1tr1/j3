package j3.code.css

import j3.code.COMPONENT_SCOPED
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
    // The blocks of one dialect and one scope together, at their own offsets: everything around them blanked out, lines kept.
    for ((flags, blocks) in styles.groupBy { it[2] }) {
      val masked = CharArray(text.length) { if (text[it] == '\n') '\n' else ' ' }
      for (block in blocks) {
        for (at in block[0] until block[1]) masked[at] = text[at]
        // Each block ends a line on either side: a `//` comment of one block never runs into the next.
        if (block[0] > 0) masked[block[0] - 1] = '\n'
        if (block[1] < text.length) masked[block[1]] = '\n'
      }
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

private const val SCOPED = 4
private const val LANG_MASK = 3
private const val LANG_SCSS = 1
private const val LANG_LESS = 2

/** [Decl.type] of what a component's own `<style>` declares: that component's, not the document's. */
internal const val CSS_SCOPED = COMPONENT_SCOPED

/** The helpers that make a class string of their arguments (`cx('a', { b: on })`): what other functions are given is not a class. */
private val CLASS_HELPERS = setOf("cx", "clsx", "classnames", "classNames", "cn", "twMerge", "twJoin")

private const val EXPRESSION_STEPS = 20_000

/** Where the string or template literal whose quote is at [at] closes; -1 when it does not before [to]. */
private fun stringClose(text: String, at: Int, to: Int): Int {
  val quote = text[at]
  var k = at + 1
  while (k < to && text[k] != quote) k += if (text[k] == '\\') 2 else 1
  return if (k < to) k else -1
}

/** Where a comment that starts at [at] ends, or -1 when none starts there; one not closed before [to] ends there. */
private fun commentEnd(text: String, at: Int, to: Int): Int {
  if (at + 1 >= to || text[at] != '/') return -1
  return when (text[at + 1]) {
    '/' -> {
      var k = at + 2
      while (k < to && text[k] != '\n') k++
      k
    }
    '*' -> {
      var k = at + 2
      while (k + 1 < to && !(text[k] == '*' && text[k + 1] == '/')) k++
      if (k + 1 < to) k + 2 else to
    }
    else -> -1
  }
}

/** The first offset from [at] that is neither blank nor a comment. */
private fun ahead(text: String, at: Int, to: Int): Int {
  var k = at
  while (k < to) {
    if (text[k].isWhitespace()) k++
    else {
      val end = commentEnd(text, k, to)
      if (end < 0) break
      k = end
    }
  }
  return k
}

/** The last offset before [at] that is neither blank nor in a block comment, or -1 when none is after [from]. */
private fun behind(text: String, at: Int, from: Int): Int {
  var k = at - 1
  while (k >= from) {
    if (text[k].isWhitespace()) k--
    else if (k > from && text[k] == '/' && text[k - 1] == '*') {
      var j = k - 2
      while (j > from && !(text[j - 1] == '/' && text[j] == '*')) j--
      k = j - 2
    }
    else break
  }
  return if (k >= from) k else -1
}

/** Where the bracket at [at] closes, strings, template literals and comments passed over; -1 when it does not before [to]. */
internal fun codeClose(text: String, at: Int, to: Int): Int {
  var depth = 0
  var k = at
  while (k < to) {
    val comment = commentEnd(text, k, to)
    if (comment >= 0) {
      k = comment
      continue
    }
    when (text[k]) {
      '\'', '"', '`' -> {
        val end = stringClose(text, k, to)
        if (end < 0) return -1
        k = end + 1
        continue
      }
      '{', '[', '(' -> depth++
      '}', ']', ')' -> if (--depth == 0) return k
    }
    k++
  }
  return -1
}

private const val NESTING_MAX = 8

/** What may stand before a class name that is a whole value: the start, a bracket, a comma, a ternary's `?` or `:`, `&&` or `||`. */
private fun opensValue(text: String, before: Int, from: Int): Boolean {
  if (before < 0) return true
  val c = text[before]
  if (c == '(' || c == '[' || c == ',' || c == '?' || c == ':' || c == '{') return true
  return (c == '&' || c == '|') && before > from && text[before - 1] == c
}

/** What may stand after one: the end, a closing bracket, a comma, a ternary's or a key's `:`. */
private fun closesValue(text: String, after: Int, to: Int): Boolean =
  after >= to || text[after] == ')' || text[after] == ']' || text[after] == ',' || text[after] == '}' || text[after] == ':'

/**
 * The class names an expression of code between [from] and [to] writes in plain letters, as markup uses: the words of
 * its strings and of its template literals' plain parts (a word against `${…}` is completed by code, so none), and
 * the keys of a class map (`{ active: on }`). A string is a class only where it is a whole value (after a bracket, a
 * comma, `?`, `:`, `&&`, `||`, before a closing one or a comma): one added to (`'a' + x`) or compared (`x === 'a'`)
 * is not. Not class names either: what a call of anything but a class helper is given, an object's values and what
 * an object inside a class map holds. Code cut off or never closed names nothing at all.
 */
internal fun expressionClasses(text: String, from: Int, to: Int, out: MutableList<Use>, nesting: Int = 0): Boolean {
  val mark = out.size
  fun fail(): Boolean {
    while (out.size > mark) out.removeAt(out.size - 1)
    return false
  }
  if (nesting > NESTING_MAX) return fail()
  // What each open bracket is: an object, and whether a class map ('{' of the expression, an array or a helper's call), and whether after its colon.
  class Open(val object_: Boolean, val classes: Boolean) { var value = false }
  val open = ArrayList<Open>()
  fun classesHere(): Boolean = open.isEmpty() || (open.last().classes && !open.last().value)
  var k = from
  var steps = 0
  while (k < to) {
    if (steps++ >= EXPRESSION_STEPS) return fail()
    val comment = commentEnd(text, k, to)
    if (comment >= 0) {
      k = comment
      continue
    }
    val c = text[k]
    when {
      c.isWhitespace() -> k++
      c == '\'' || c == '"' || c == '`' -> {
        val whole = classesHere() && opensValue(text, behind(text, k, from), from)
        val found = ArrayList<Use>()
        val end: Int
        if (c == '`') {
          var j = k + 1
          var part = j
          while (j < to && text[j] != '`') {
            if (text[j] == '\\') {
              j += 2
              continue
            }
            if (text[j] == '$' && j + 1 < to && text[j + 1] == '{') {
              val close = codeClose(text, j + 1, to)
              if (close < 0) return fail()
              plainPart(text, part, j, found, before = part > k + 1, after = true)
              // What the code inside writes is a class only where the literal is a whole value.
              if (whole && !expressionClasses(text, j + 2, close, found, nesting + 1)) return fail()
              j = close + 1
              part = j
              continue
            }
            j++
          }
          if (j >= to) return fail()
          plainPart(text, part, j, found, before = part > k + 1, after = false)
          end = j
        }
        else {
          end = stringClose(text, k, to)
          if (end < 0) return fail()
          markupWords(text, k + 1, end, SymbolKind.TYPE, found, templates = false)
        }
        if (whole && closesValue(text, ahead(text, end + 1, to), to)) out += found
        k = end + 1
      }
      c.isLetter() || c == '_' || c == '$' -> {
        var j = k
        while (j < to && (text[j].isLetterOrDigit() || text[j] == '_' || text[j] == '$')) j++
        val word = text.substring(k, j)
        val next = ahead(text, j, to)
        if (next < to && text[next] == '(') {
          // A class helper's arguments are read on; any other call's are not.
          if (word in CLASS_HELPERS && (k == from || text[k - 1] != '.')) {
            open += Open(object_ = false, classes = classesHere())
            k = next + 1
            continue
          }
          val close = codeClose(text, next, to)
          if (close < 0) return fail()
          k = close + 1
          continue
        }
        val top = open.lastOrNull()
        val before = behind(text, k, from)
        if (next < to && text[next] == ':' && top != null && top.object_ && top.classes && !top.value && before >= 0 && (text[before] == '{' || text[before] == ',')) {
          markupWords(text, k, j, SymbolKind.TYPE, out, templates = false)
        }
        k = j
      }
      c == '{' -> {
        // An object inside a class map's value, or inside another object, is no class map.
        open += Open(object_ = true, classes = classesHere())
        k++
      }
      c == '[' -> {
        open += Open(object_ = false, classes = classesHere())
        k++
      }
      // A bracket that groups (`x === ('a')`) holds a class only where it stands as a whole value itself.
      c == '(' -> {
        open += Open(object_ = false, classes = classesHere() && opensValue(text, behind(text, k, from), from))
        k++
      }
      c == '}' || c == ']' || c == ')' -> {
        if (open.isNotEmpty()) open.removeAt(open.size - 1)
        k++
      }
      c == ':' -> {
        open.lastOrNull()?.let { if (it.object_) it.value = true }
        k++
      }
      c == ',' -> {
        open.lastOrNull()?.let { it.value = false }
        k++
      }
      else -> k++
    }
  }
  // Brackets left open: the code is not whole.
  return if (open.isNotEmpty()) fail() else true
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
