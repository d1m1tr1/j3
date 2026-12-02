package j3.code.css

import j3.code.Decl
import j3.code.FileSymbols
import j3.code.Import
import j3.code.Lang
import j3.code.LanguageParser
import j3.code.Lines
import j3.code.MARKUP_USE
import j3.code.SymbolKind
import j3.code.Use

/** [Decl.labels] of a class selector, an id selector, a `@keyframes` name, a SCSS `@mixin` and a `@font-face` family. */
internal const val CSS_CLASS = "."
internal const val CSS_ID = "#"
internal const val CSS_KEYFRAMES = "keyframes"
internal const val CSS_MIXIN = "mixin"
internal const val CSS_FONT = "font-face"

/** [Use.labels] of a class or id that markup names (`class="card"`), and of the path of an `@import`, `@use` or `@forward`. */
internal const val CSS_MARKUP = MARKUP_USE
internal const val CSS_IMPORT = "import"

/**
 * The declarations and uses of a stylesheet (CSS, SCSS, Less), by a tolerant reader of j3's own. Every selector that
 * names a class or an id declares it there: a class has as many declarations as rule sets that style it. Kinds:
 * a class TYPE (labels [CSS_CLASS]), an id CONSTANT ([CSS_ID]), a `@font-face` family CONSTANT ([CSS_FONT]), a
 * custom property `--x`, a SCSS `$x` and a Less `@x` VARIABLE (a SCSS or Less one inside a block is the block's), a
 * `@keyframes` name FUNCTION ([CSS_KEYFRAMES]), a SCSS `@mixin` METHOD ([CSS_MIXIN]), a SCSS `%placeholder`
 * INTERFACE. A name made with `&` (`&__icon` inside `.button`) is the class it makes. Uses carry the kind they ask
 * for in [Use.role]. The structure is in [FileSymbols.headings]: rule sets, at-rules and variables, each with its
 * depth in [Decl.labels].
 */
object CssParser : LanguageParser {
  override fun parse(text: String, fileName: String): FileSymbols = try {
    CssFile(text, fileName).parse()
  }
  catch (_: RuntimeException) {
    FileSymbols(Lang.CSS, null, emptyList(), emptyList(), emptyList(), true)
  }
}

private const val DEPTH_MAX = 64
private const val HEADING_MAX = 120
private const val NAME_MAX = 200

private const val RULE = 0
private const val AT = 1
private const val KEYFRAMES = 2
private const val FONT = 3

private class Frame(val close: Int, val prefix: String?, val kind: Int)

private class Opened(val prefix: String?, val kind: Int)

private val GENERIC_FONTS = setOf("serif", "sans-serif", "monospace", "cursive", "fantasy", "system-ui", "ui-sans-serif", "ui-serif", "ui-monospace", "inherit", "initial", "unset", "emoji", "math")

internal fun cssNamePart(c: Char): Boolean = c.isLetterOrDigit() || c == '-' || c == '_' || c.code >= 0x80

private class CssFile(private val text: String, fileName: String) {
  private val n = text.length
  private val scss = fileName.lowercase().endsWith(".scss")
  private val less = fileName.lowercase().endsWith(".less")
  private val lineComments = scss || less
  private val lines = Lines(text)
  private val decls = ArrayList<Decl>()
  private val uses = ArrayList<Use>()
  private val imports = ArrayList<Import>()
  private val headings = ArrayList<Decl>()
  private var broken = false

  /** For an opening brace: the offset of its closer, or the text's length when it has none. */
  private val close = HashMap<Int, Int>()

  fun parse(): FileSymbols {
    match()
    walk()
    uses.sortBy { it.start }
    return FileSymbols(Lang.CSS, null, decls, uses, imports, broken, headings)
  }

  /** The end of a comment that starts at [i], or -1 when none does. `//` is one in SCSS and Less only, and not after a colon (`http://`). */
  private fun commentEnd(i: Int): Int {
    if (i + 1 >= n || text[i] != '/') return -1
    if (text[i + 1] == '*') {
      val e = text.indexOf("*/", i + 2)
      if (e < 0) {
        broken = true
        return n
      }
      return e + 2
    }
    if (text[i + 1] == '/' && lineComments && !(i > 0 && text[i - 1] == ':')) {
      val e = text.indexOf('\n', i)
      return if (e < 0) n else e
    }
    return -1
  }

  /** The offset after the string whose quote is at [i]; a string left open ends at its line. */
  private fun stringEnd(i: Int): Int {
    val quote = text[i]
    var k = i + 1
    while (k < n) {
      val c = text[k]
      if (c == '\\') {
        k += 2
        continue
      }
      if (c == quote) return k + 1
      if (c == '\n') {
        broken = true
        return k
      }
      k++
    }
    broken = true
    return n
  }

  private fun match() {
    val stack = ArrayList<Int>()
    var i = 0
    while (i < n) {
      val ce = commentEnd(i)
      if (ce >= 0) {
        i = ce
        continue
      }
      when (text[i]) {
        '"', '\'' -> {
          i = stringEnd(i)
          continue
        }
        '\\' -> {
          i += 2
          continue
        }
        '{' -> stack += i
        '}' -> if (stack.isNotEmpty()) close[stack.removeAt(stack.size - 1)] = i else broken = true
      }
      i++
    }
    if (stack.isNotEmpty()) {
      broken = true
      for (open in stack) close[open] = n
    }
  }

  private fun skipSpace(from: Int): Int {
    var i = from
    while (i < n) {
      if (text[i].isWhitespace()) i++
      else {
        val ce = commentEnd(i)
        if (ce < 0) break
        i = ce
      }
    }
    return i
  }

  /** Where the statement or prelude that starts at [from] ends: at its `{`, `;` or `}` (a `;` inside brackets does not end it). */
  private fun statementEnd(from: Int): Int {
    var k = from
    var depth = 0
    while (k < n) {
      val ce = commentEnd(k)
      if (ce >= 0) {
        k = ce
        continue
      }
      val c = text[k]
      when {
        c == '"' || c == '\'' -> {
          k = stringEnd(k)
          continue
        }
        c == '\\' -> {
          k += 2
          continue
        }
        // Interpolation, `#{…}` and Less's `@{…}`: its braces are no block.
        (c == '#' || (c == '@' && less)) && k + 1 < n && text[k + 1] == '{' -> {
          k = (close[k + 1] ?: n) + 1
          continue
        }
        c == '(' || c == '[' -> depth++
        c == ')' || c == ']' -> if (depth > 0) depth--
        c == '{' || c == '}' -> return k
        c == ';' && depth == 0 -> return k
      }
      k++
    }
    return n
  }

  private fun walk() {
    val frames = ArrayList<Frame>()
    var i = 0
    while (i < n) {
      i = skipSpace(i)
      if (i >= n) break
      while (frames.isNotEmpty() && frames.last().close < i) frames.removeAt(frames.size - 1)
      if (text[i] == '}') {
        if (frames.isNotEmpty() && frames.last().close == i) frames.removeAt(frames.size - 1)
        i++
        continue
      }
      val e = statementEnd(i)
      val term = if (e < n) text[e] else ';'
      if (term == '{') {
        val end = close[e] ?: n
        if (frames.size >= DEPTH_MAX) {
          // Nested past any stylesheet's depth: the block is passed over whole.
          i = minOf(n, end + 1)
          continue
        }
        val opened = prelude(i, e, frames.lastOrNull(), frames.size, end)
        frames += Frame(end, opened.prefix, opened.kind)
        i = e + 1
      }
      else {
        statement(i, e, frames.lastOrNull(), frames.size)
        i = if (term == ';') e + 1 else e
      }
    }
  }

  // ---- names

  private fun nameStart(k: Int, stop: Int): Boolean {
    if (k >= stop) return false
    val c = text[k]
    if (c.isLetter() || c == '_' || c == '\\' || c.code >= 0x80) return true
    return c == '-' && k + 1 < stop && (text[k + 1].isLetter() || text[k + 1] == '_' || text[k + 1] == '-' || text[k + 1].code >= 0x80)
  }

  private fun nameEnd(from: Int, stop: Int): Int {
    var k = from
    while (k < stop && k - from < NAME_MAX) {
      if (text[k] == '\\' && k + 1 < stop) k += 2
      else if (cssNamePart(text[k])) k++
      else break
    }
    return k
  }

  private fun name(from: Int, to: Int): String = text.substring(from, to).replace("\\", "")

  private fun shown(from: Int, to: Int): String = text.substring(from, minOf(to, from + HEADING_MAX * 4)).trim().replace(WHITE, " ").take(HEADING_MAX)

  private fun declare(name: String, kind: SymbolKind, at: Int, labels: String?, scope: IntRange? = null) {
    if (name.isEmpty()) return
    decls += Decl(name, kind, null, at, lines.lineOf(at), scope, scope == null, lines.head(at), null, labels)
  }

  private fun heading(name: String, at: Int, word: String, depth: Int) {
    if (name.isEmpty()) return
    headings += Decl(name, SymbolKind.IMPORT, null, at, lines.lineOf(at), null, false, lines.head(at), word, depth.toString())
  }

  private fun use(name: String, at: Int, role: SymbolKind, labels: String? = null) {
    if (name.isNotEmpty()) uses += Use(name, at, null, false, role, labels)
  }

  /** The variables a mixin's parameters between [from] and [to] declare (`$r`, Less's `@a`), seen to [blockEnd]. */
  private fun parameters(from: Int, to: Int, blockEnd: Int) {
    var k = from
    while (k < to) {
      val c = text[k]
      if ((c == '$' && scss || c == '@' && less) && nameStart(k + 1, to)) {
        val end = nameEnd(k + 1, to)
        declare(c + name(k + 1, end), SymbolKind.VARIABLE, k, null, k..maxOf(k, blockEnd))
        k = end
      }
      else k++
    }
  }

  // ---- preludes: what stands before a block

  private fun prelude(s: Int, e: Int, top: Frame?, depth: Int, blockEnd: Int): Opened {
    if (text[s] == '@') return atPrelude(s, e, top, depth, blockEnd)
    // The steps of a `@keyframes` (`from`, `50%`) declare nothing.
    if (top != null && top.kind == KEYFRAMES) return Opened(null, AT)
    return selector(s, e, top, depth, blockEnd)
  }

  private fun selector(s: Int, e: Int, top: Frame?, depth: Int, blockEnd: Int): Opened {
    heading(shown(s, e), s, "rule", depth)
    val parent = top?.prefix
    val made = ArrayList<String>()
    var commas = 0
    var k = s
    while (k < e) {
      val ce = commentEnd(k)
      if (ce >= 0) {
        k = ce
        continue
      }
      val c = text[k]
      when {
        c == '"' || c == '\'' -> {
          k = stringEnd(k)
          continue
        }
        // An attribute selector: up to its `]` within the selector, its quoted value passed over whole.
        c == '[' -> {
          var j = k + 1
          while (j < e && text[j] != ']') j = if (text[j] == '"' || text[j] == '\'') minOf(e, stringEnd(j)) else j + 1
          k = minOf(e, j + 1)
          continue
        }
        // What a pseudo-class takes (`:not(.x)`) and a Less mixin's parameters: no declarations of the rule.
        c == '(' -> {
          var depthHere = 0
          var j = k
          while (j < e) {
            if (text[j] == '(') depthHere++ else if (text[j] == ')' && --depthHere == 0) break
            j++
          }
          if (less) parameters(k, j, blockEnd)
          k = minOf(e, j + 1)
          continue
        }
        c == ',' -> commas++
        c == '#' && k + 1 < e && text[k + 1] == '{' -> {
          k = minOf(e, (close[k + 1] ?: e) + 1)
          continue
        }
        (c == '.' || c == '#') && nameStart(k + 1, e) -> {
          val end = nameEnd(k + 1, e)
          val named = name(k + 1, end)
          if (c == '.') {
            declare(named, SymbolKind.TYPE, k + 1, CSS_CLASS)
            made += named
          }
          else declare(named, SymbolKind.CONSTANT, k + 1, CSS_ID)
          k = end
          continue
        }
        c == '%' && scss && nameStart(k + 1, e) -> {
          val end = nameEnd(k + 1, e)
          declare("%" + name(k + 1, end), SymbolKind.INTERFACE, k, null)
          k = end
          continue
        }
        // `&__icon` inside `.button`: the class `button__icon`; under a parent that is not one class it is not known.
        c == '&' && k + 1 < e && cssNamePart(text[k + 1]) -> {
          val end = nameEnd(k + 1, e)
          if (parent != null) {
            val named = parent + name(k + 1, end)
            declare(named, SymbolKind.TYPE, k, CSS_CLASS)
            made += named
          }
          k = end
          continue
        }
      }
      k++
    }
    val trimmed = text.substring(s, e).trim()
    // What `&` stands for inside: only a selector that is one class as a whole (`.button`, `&__icon`), where `&-x` makes one class.
    val prefix = when {
      commas == 0 && made.size == 1 && WHOLE_CLASS.matches(trimmed) -> made[0]
      else -> null
    }
    return Opened(prefix, RULE)
  }

  private fun word(from: Int): Int {
    var k = from
    while (k < n && (text[k].isLetterOrDigit() || text[k] == '-' || text[k] == '_') && k - from < NAME_MAX) k++
    return k
  }

  private fun atPrelude(s: Int, e: Int, top: Frame?, depth: Int, blockEnd: Int): Opened {
    val wordEnd = word(s + 1)
    val word = text.substring(s + 1, wordEnd).lowercase()
    val at = minOf(e, skipSpace(wordEnd))
    when {
      word.endsWith("keyframes") -> {
        if (nameStart(at, e)) {
          val end = nameEnd(at, e)
          declare(name(at, end), SymbolKind.FUNCTION, at, CSS_KEYFRAMES)
          heading(name(at, end), at, "keyframes", depth)
        }
        return Opened(null, KEYFRAMES)
      }
      word == "mixin" && scss -> {
        if (nameStart(at, e)) {
          val end = nameEnd(at, e)
          declare(name(at, end), SymbolKind.METHOD, at, CSS_MIXIN)
          heading(name(at, end), at, "mixin", depth)
          parameters(end, e, blockEnd)
        }
        return Opened(null, RULE)
      }
      word == "function" && scss -> {
        parameters(at, e, blockEnd)
        return Opened(null, RULE)
      }
      word == "font-face" -> return Opened(null, FONT)
      word == "media" || word == "supports" || word == "container" || word == "layer" || word == "document" -> {
        heading(shown(at, e).ifEmpty { word }, s, word, depth)
        return Opened(top?.prefix, AT)
      }
      word == "include" -> {
        include(at, e)
        return Opened(top?.prefix, AT)
      }
      // `@each $x in …`, `@for $i from …`: the names are the block's.
      word == "each" || word == "for" -> {
        var k = at
        while (k < e && text[k] == '$' && nameStart(k + 1, e)) {
          val end = nameEnd(k + 1, e)
          declare("$" + name(k + 1, end), SymbolKind.VARIABLE, k, null, k..maxOf(k, blockEnd))
          k = skipSpace(end)
          if (k < e && text[k] == ',') k = skipSpace(k + 1) else break
        }
        values(minOf(k, e), e, "")
        return Opened(top?.prefix, AT)
      }
      else -> {
        values(at, e, "")
        return Opened(top?.prefix, AT)
      }
    }
  }

  private fun include(at: Int, e: Int) {
    if (!nameStart(at, e)) return
    val end = nameEnd(at, e)
    use(name(at, end), at, SymbolKind.METHOD)
    values(end, e, "")
  }

  // ---- statements: what ends in `;` or `}`

  private fun colonAt(from: Int, to: Int): Int {
    var k = from
    var depth = 0
    while (k < to) {
      val c = text[k]
      when {
        c == '"' || c == '\'' -> {
          k = stringEnd(k)
          continue
        }
        c == '(' || c == '[' -> depth++
        c == ')' || c == ']' -> if (depth > 0) depth--
        c == ':' && depth == 0 -> return k
      }
      k++
    }
    return -1
  }

  private fun statement(s: Int, e: Int, top: Frame?, depth: Int) {
    val c = text[s]
    when {
      c == '@' -> atStatement(s, e, top, depth)
      c == '$' && scss && nameStart(s + 1, e) -> {
        val end = nameEnd(s + 1, e)
        val named = "$" + name(s + 1, end)
        val colon = minOf(e, skipSpace(end))
        if (colon < e && text[colon] == ':') {
          val global = top == null || text.substring(colon, e).contains("!global")
          declare(named, SymbolKind.VARIABLE, s, null, if (global) null else s..maxOf(s, top!!.close))
          if (top == null) heading(named, s, "var", depth)
          values(colon + 1, e, "")
        }
        else values(s, e, "")
      }
      text.startsWith("--", s) && nameStart(s, e) -> {
        val end = nameEnd(s, e)
        val colon = minOf(e, skipSpace(end))
        if (colon < e && text[colon] == ':') {
          // A custom property cascades: it is the document's wherever it is set.
          declare(name(s, end), SymbolKind.VARIABLE, s, null)
          heading(name(s, end), s, "var", depth)
          values(colon + 1, e, "")
        }
      }
      // A Less mixin called: `.bordered();`, `#ns.m();`.
      (c == '.' || c == '#') && less && nameStart(s + 1, e) && colonAt(s, e) < 0 -> {
        val end = nameEnd(s + 1, e)
        use(name(s + 1, end), s + 1, if (c == '.') SymbolKind.TYPE else SymbolKind.CONSTANT)
        values(end, e, "")
      }
      else -> {
        val colon = colonAt(s, e)
        if (colon < 0) return
        val property = text.substring(s, colon).trim().lowercase()
        if (top != null && top.kind == FONT && property == "font-family") {
          fontFace(colon + 1, e, depth)
          return
        }
        values(colon + 1, e, property)
      }
    }
  }

  /** The unquoted family that starts at [from]: its words to the comma, one blank between them, and where it ends. */
  private fun family(from: Int, to: Int): Pair<String, Int> {
    val out = StringBuilder()
    var k = from
    while (k < to && nameStart(k, to)) {
      val end = nameEnd(k, to)
      if (out.isNotEmpty()) out.append(' ')
      out.append(name(k, end))
      k = end
      var j = k
      while (j < to && text[j].isWhitespace()) j++
      if (j < to && nameStart(j, to) && j > k) k = j else break
    }
    return out.toString() to k
  }

  private fun fontFace(from: Int, to: Int, depth: Int) {
    val k = minOf(to, skipSpace(from))
    if (k >= to) return
    val named: String
    val at: Int
    if (text[k] == '"' || text[k] == '\'') {
      val end = stringEnd(k)
      named = text.substring(k + 1, maxOf(k + 1, end - 1))
      at = k + 1
    }
    else if (nameStart(k, to)) {
      named = family(k, to).first
      at = k
    }
    else return
    if (named.isEmpty() || '\n' in named || named.length > NAME_MAX) return
    declare(named, SymbolKind.CONSTANT, at, CSS_FONT)
    heading(named, at, "font-face", maxOf(0, depth - 1))
  }

  private fun atStatement(s: Int, e: Int, top: Frame?, depth: Int) {
    val wordEnd = word(s + 1)
    val word = text.substring(s + 1, wordEnd)
    val after = minOf(e, skipSpace(wordEnd))
    // Less: `@accent: #f60;`.
    if (less && word.isNotEmpty() && after < e && text[after] == ':') {
      val named = "@$word"
      declare(named, SymbolKind.VARIABLE, s, null, if (top == null) null else s..maxOf(s, top.close))
      if (top == null) heading(named, s, "var", depth)
      values(after + 1, e, "")
      return
    }
    when (word.lowercase()) {
      "import", "use", "forward" -> {
        var k = after
        while (k < e) {
          val c = text[k]
          if (c == '"' || c == '\'') {
            val end = stringEnd(k)
            val spec = text.substring(k + 1, maxOf(k + 1, end - 1))
            if (spec.isNotBlank() && '\n' !in spec && spec.length <= NAME_MAX) {
              imports += Import(null, spec, emptyMap(), s)
              use(spec, k + 1, SymbolKind.IMPORT, CSS_IMPORT)
            }
            // `@use "x" as y`: one path, what follows is no other.
            if (!word.equals("import", ignoreCase = true)) break
            k = end
            continue
          }
          k++
        }
      }
      "include" -> include(after, e)
      "extend" -> {
        val k = after
        if (k < e && text[k] == '.' && nameStart(k + 1, e)) use(name(k + 1, nameEnd(k + 1, e)), k + 1, SymbolKind.TYPE)
        else if (k < e && text[k] == '%' && nameStart(k + 1, e)) use("%" + name(k + 1, nameEnd(k + 1, e)), k, SymbolKind.INTERFACE)
      }
      else -> values(after, e, "")
    }
  }

  // ---- values

  private fun values(from: Int, to: Int, property: String) {
    val animation = property == "animation" || property == "animation-name"
    val font = property == "font-family"
    var k = from
    while (k < to) {
      val ce = commentEnd(k)
      if (ce >= 0) {
        k = ce
        continue
      }
      val c = text[k]
      when {
        c == '"' || c == '\'' -> {
          val end = stringEnd(k)
          if (font) {
            val named = text.substring(k + 1, maxOf(k + 1, end - 1))
            if (named.isNotBlank() && '\n' !in named && named.length <= NAME_MAX) use(named, k + 1, SymbolKind.CONSTANT, CSS_FONT)
          }
          k = end
          continue
        }
        text.startsWith("var(", k) -> {
          val j = skipSpace(k + 4)
          if (j < to && text.startsWith("--", j) && nameStart(j, to)) {
            val end = nameEnd(j, to)
            use(name(j, end), j, SymbolKind.VARIABLE)
            k = end
          }
          else k += 4
          continue
        }
        c == '$' && scss && nameStart(k + 1, to) -> {
          val end = nameEnd(k + 1, to)
          use("$" + name(k + 1, end), k, SymbolKind.VARIABLE)
          k = end
          continue
        }
        c == '@' && less && nameStart(k + 1, to) -> {
          val end = nameEnd(k + 1, to)
          use("@" + name(k + 1, end), k, SymbolKind.VARIABLE)
          k = end
          continue
        }
        (animation || font) && nameStart(k, to) &&
          (k == from || !(cssNamePart(text[k - 1]) || text[k - 1] == '$' || text[k - 1] == '@' || text[k - 1] == '#' || text[k - 1] == '.')) -> {
          val end = nameEnd(k, to)
          val next = skipSpace(end)
          val named = name(k, end)
          // A function (`cubic-bezier(…)`) names nothing of the stylesheet.
          // A function (`steps(2, jump-start)`) names nothing of the stylesheet, its arguments neither.
          if (next < to && text[next] == '(') {
            var depthHere = 0
            var j = next
            while (j < to) {
              if (text[j] == '(') depthHere++ else if (text[j] == ')' && --depthHere == 0) break
              j++
            }
            k = minOf(to, j + 1)
            continue
          }
          if (animation) {
            // The shorthand's other parts are read first; `animation-name` names a keyframes whatever its word.
            val keywords = if (property == "animation") ANIMATION_KEYWORDS else NAME_KEYWORDS
            if (named.lowercase() !in keywords) use(named, k, SymbolKind.FUNCTION)
            k = end
            continue
          }
          // A family of several words unquoted (`Open Sans`) is one name, to the comma.
          val (family, familyEnd) = family(k, to)
          if (family.lowercase() !in GENERIC_FONTS) use(family, k, SymbolKind.CONSTANT, CSS_FONT)
          k = familyEnd
          continue
        }
      }
      k++
    }
  }
}

private val WHITE = Regex("\\s+")

/** What `animation-name` takes that is no name. */
private val NAME_KEYWORDS = setOf("none", "initial", "inherit", "unset", "revert")

/** A selector that is one class and nothing else: `.name` or `&suffix`. */
private val WHOLE_CLASS = Regex("""(?:\.|&)[\p{L}\p{N}_\-\\]+""")

/** The words of an `animation` shorthand that are its other parts, never a keyframes name (CSS reads them so first). */
private val ANIMATION_KEYWORDS = setOf(
  "none", "linear", "ease", "ease-in", "ease-out", "ease-in-out", "step-start", "step-end", "infinite", "normal", "reverse", "alternate",
  "alternate-reverse", "forwards", "backwards", "both", "running", "paused", "initial", "inherit", "unset", "revert",
)
