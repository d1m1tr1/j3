package j3.code.rust

import j3.code.Decl
import j3.code.FileSymbols
import j3.code.Import
import j3.code.Lang
import j3.code.LanguageParser
import j3.code.Lines
import j3.code.SymbolKind
import j3.code.Tok
import j3.code.TokKind
import j3.code.Use

/**
 * Rust's declarations, uses and imports from one file's text, by a tolerant parser of j3's own (ruling 2): it follows
 * the tokens and their brackets, never fails on a file that is half-written, and takes time in proportion to the
 * text. It knows no types beyond the names a file states (`let o: Order`, `let o = Order { … }`, a parameter
 * `o: &Order`, a field's type, `self` in an `impl`).
 *
 * What the rules need beyond [Decl]'s fields is written in [Decl.labels] (read by [rustMeta]): the inline module an
 * item stands in, the type or trait a member belongs to (by the offset of its name), an inline module's body, an
 * `impl`'s body and trait. A module (`mod x;`, `mod x { … }`) and an `impl` block are declarations of kind
 * [SymbolKind.IMPORT], told apart by their [Decl.type].
 */
object RustParser : LanguageParser {
  override fun parse(text: String, fileName: String): FileSymbols = try {
    rustParse(text)
  }
  catch (_: RuntimeException) {
    FileSymbols(Lang.RUST, null, emptyList(), emptyList(), emptyList(), true)
  }
}

internal fun rustParse(text: String): FileSymbols = RustFile(text).parse()

/** [Decl.type] of a module declared by `mod x;`, of one written in place, and of one whose file an attribute `#[path]` names. */
internal const val MOD_FILE = "mod"
internal const val MOD_INLINE = "mod{}"
internal const val MOD_MOVED = "mod#"

/** [Decl.type] of an `impl` block, before the type it is for; of a name a `use` brings into a block, before its path; of a macro. */
internal const val IMPL_OF = "impl:"
internal const val USE_OF = "use:"
internal const val MACRO = j3.code.RUST_MACRO

/** [Use.labels] of a macro's call (`name!(…)`). */
internal const val MACRO_CALL = j3.code.RUST_MACRO_CALL

/** [Decl.labels] of a name a block's `use` brings under `#[cfg]` or `#[cfg_attr]`. */
internal const val CONDITIONAL = "cfg"

/** Whether [decl] is a module: `mod x;` or `mod x { … }`. */
fun rustModuleDecl(decl: Decl): Boolean = decl.kind == SymbolKind.IMPORT && decl.type?.startsWith(MOD_FILE) == true

/**
 * What the parser writes into a declaration's labels: the inline module path it stands in ([mod], "" at the file's
 * level), the offset of the name of the type, trait or `impl` a member belongs to ([at], -1 for none), the body of an
 * inline module or `impl` ([body]), the trait an `impl` is of ([trait]).
 */
internal class RustMeta(val mod: String, val at: Int, val body: IntRange?, val trait: String?, val macroUse: Boolean = false, val deep: Boolean = false)

private val NO_META = RustMeta("", -1, null, null)

internal fun rustMeta(decl: Decl): RustMeta {
  val labels = decl.labels ?: return NO_META
  var mod = ""
  var at = -1
  var body: IntRange? = null
  var trait: String? = null
  var macroUse = false
  var deep = false
  for (part in labels.split(';')) {
    val eq = part.indexOf('=')
    if (eq < 0) continue
    val value = part.substring(eq + 1)
    when (part.substring(0, eq)) {
      "m" -> mod = value
      "at" -> at = value.toIntOrNull() ?: -1
      "b" -> body = value.split("..").takeIf { it.size == 2 }?.let { (a, b) -> val x = a.toIntOrNull(); val y = b.toIntOrNull(); if (x != null && y != null && x <= y) x..y else null }
      "tr" -> trait = value
      "mu" -> macroUse = true
      "dp" -> deep = true
    }
  }
  return RustMeta(mod, at, body, trait, macroUse, deep)
}

private fun labelsOf(mod: String, at: Int = -1, body: IntRange? = null, trait: String? = null, macroUse: Boolean = false, deep: Boolean = false): String? {
  val parts = ArrayList<String>(3)
  if (deep) parts += "dp=1"
  if (macroUse) parts += "mu=1"
  if (mod.isNotEmpty()) parts += "m=$mod"
  if (at >= 0) parts += "at=$at"
  if (body != null) parts += "b=${body.first}..${body.last}"
  if (trait != null) parts += "tr=$trait"
  return if (parts.isEmpty()) null else parts.joinToString(";")
}

private const val NONE = Int.MAX_VALUE

// Frames: what an open brace or bracket is.
private const val MOD = 0
private const val IMPL = 1
private const val TRAIT = 2
private const val BLOCK = 3
private const val GROUP = 4
private const val LITERAL = 5
private const val EXTERN = 6

private const val CHAIN_MAX = 8
private const val BAR_SEARCH = 200
private const val CONDITION_LETS = 16
private const val ANGLE_BACK = 64
private const val ANGLE_MAX = 2_048
private const val MOD_DEPTH_MAX = 16
private const val MOD_PATH_MAX = 256

/** The name of the one module that stands for every module past the limits. */
internal const val DEEP = "#"

private class Frame(val kind: Int, val close: Int, val scopeStart: Int, val scopeEnd: Int, val modPath: String, val owner: String?, val ownerAt: Int, val litPath: String?, val moved: Boolean = false) {
  val container: Boolean get() = kind == MOD || kind == IMPL || kind == TRAIT || kind == BLOCK || kind == EXTERN
}

private class Registered(val kind: Int, val modPath: String, val owner: String?, val ownerAt: Int, val moved: Boolean = false)

private class RustFile(private val text: String) {
  private val lexed = rustLex(text)
  private val t: List<Tok> = lexed.tokens.filter { it.kind != TokKind.COMMENT }
  private val n = t.size
  private val end = IntArray(n) { -1 }
  private val closed = BooleanArray(n)
  private var broken = lexed.open
  private val lines = Lines(text)
  private val decls = ArrayList<Decl>()
  private val imports = ArrayList<Import>()

  /** Tokens that declare a name or are otherwise no use of one. */
  private val declared = BooleanArray(n)

  /** Tokens a header or a pattern has read already: the walk pushes their brackets and nothing else. */
  private val consumed = BooleanArray(n)

  /** Where the walk goes on from a token it passes over whole (an attribute, a macro's definition). */
  private val skipTo = IntArray(n)

  /** Attributes by the index of their `]`: where they start, and whether they name a `path`. */
  private val attrStart = HashMap<Int, Int>()
  private val pathAttr = HashSet<Int>()
  private val macroUseAttr = HashSet<Int>()
  private val cfgAttr = HashSet<Int>()
  private val registered = HashMap<Int, Registered>()

  /** Keys of struct literals and patterns: the token to the path of the struct, "" when that is not known. */
  private val keyOf = HashMap<Int, String>()
  private val overrides = HashMap<Int, Use>()

  private fun p(i: Int, c: Char): Boolean = i in 0 until n && t[i].kind == TokKind.PUNCT && t[i].end - t[i].start == 1 && text[t[i].start] == c
  private fun ps(i: Int, s: String): Boolean = i in 0 until n && t[i].kind == TokKind.PUNCT && t[i].end - t[i].start == s.length && text.startsWith(s, t[i].start)
  private fun w(i: Int): String = text.substring(t[i].start, t[i].end)
  private fun ident(i: Int): Boolean = i in 0 until n && t[i].kind == TokKind.IDENT
  private fun raw(i: Int): Boolean = t[i].start >= 2 && text[t[i].start - 1] == '#' && text[t[i].start - 2] == 'r'
  private fun kw(i: Int, s: String): Boolean = ident(i) && t[i].end - t[i].start == s.length && text.startsWith(s, t[i].start) && !raw(i)
  private fun name(i: Int): Boolean = ident(i) && (raw(i) || !rustKeyword(w(i)))

  /** A name of a path: a plain name, or `crate`, `self`, `super`, `Self`. */
  private fun segment(i: Int): Boolean = name(i) || kw(i, "crate") || kw(i, "self") || kw(i, "super") || kw(i, "Self")
  private fun semi(i: Int): Boolean = p(i, ';')
  private fun opener(i: Int): Boolean = p(i, '(') || p(i, '[') || p(i, '{')
  private fun closer(i: Int): Boolean = p(i, ')') || p(i, ']') || p(i, '}')
  private fun after(i: Int): Int = if (closed[i]) end[i] + 1 else maxOf(end[i], i + 1)
  private fun endOffset(i: Int): Int = when {
    closed[i] -> t[end[i]].end
    end[i] in 0 until n -> t[end[i]].start
    else -> text.length
  }
  private fun startOf(i: Int): Int = if (i < n) t[i].start else text.length

  fun parse(): FileSymbols {
    match()
    attributes()
    walk()
    return FileSymbols(Lang.RUST, null, decls, uses(), imports, broken)
  }

  /**
   * Pairs the brackets. Where they do not pair, as Go's parser does: a bracket left open ends at a declaration that
   * starts a line, or at the end. A file whose brackets pair is read as written, however it is indented.
   */
  private fun match() {
    if (pair(cut = false)) return
    end.fill(-1)
    closed.fill(false)
    pair(cut = true)
    broken = true
  }

  /** One pairing of the brackets; true when every bracket found its partner. */
  private fun pair(cut: Boolean): Boolean {
    var balanced = true
    val stack = IntArray(n)
    var top = 0
    val counts = IntArray(3)
    fun slot(c: Char): Int = when (c) { '(', ')' -> 0; '[', ']' -> 1; else -> 2 }
    for (i in 0 until n) {
      val tok = t[i]
      if (cut && tok.kind == TokKind.IDENT && top > 0 && (tok.start == 0 || text[tok.start - 1] == '\n') &&
          (kw(i, "fn") || kw(i, "pub") || kw(i, "struct") || kw(i, "enum") || kw(i, "impl") || kw(i, "trait") || kw(i, "mod") || kw(i, "use"))) {
        while (top > 0) end[stack[--top]] = i
        counts.fill(0)
        balanced = false
      }
      if (tok.kind != TokKind.PUNCT || tok.end - tok.start != 1) continue
      when (val c = text[tok.start]) {
        '(', '[', '{' -> {
          stack[top++] = i
          counts[slot(c)]++
        }
        ')', ']', '}' -> {
          val want = when (c) { ')' -> '('; ']' -> '['; else -> '{' }
          if (top > 0 && text[t[stack[top - 1]].start] == want) {
            val o = stack[--top]
            end[o] = i
            closed[o] = true
            counts[slot(c)]--
          }
          else {
            balanced = false
            if (counts[slot(c)] > 0) {
              while (top > 0 && text[t[stack[top - 1]].start] != want) {
                val cut = stack[--top]
                end[cut] = i
                counts[slot(text[t[cut].start])]--
              }
              val o = stack[--top]
              end[o] = i
              closed[o] = true
              counts[slot(c)]--
            }
          }
        }
      }
    }
    if (top > 0) balanced = false
    while (top > 0) end[stack[--top]] = n
    if (!balanced) broken = true
    return balanced
  }

  /** Attributes (`#[…]`, `#![…]`) are no code: passed over, and noted where one names a `path`. */
  private fun attributes() {
    var i = 0
    while (i < n) {
      val open = if (p(i, '#') && p(i + 1, '[')) i + 1 else if (p(i, '#') && p(i + 1, '!') && p(i + 2, '[')) i + 2 else -1
      if (open < 0) {
        i++
        continue
      }
      val stop = minOf(n, after(open))
      for (k in i until stop) {
        declared[k] = true
        consumed[k] = true
      }
      for (k in open + 1 until stop) {
        if (!ident(k)) continue
        val word = w(k)
        // `#[path = …]`, also inside `#[cfg_attr(…, path = …)]`: the file is not where the name says.
        if (word == "path" && p(k + 1, '=')) pathAttr += stop - 1
        if (word == "macro_use") macroUseAttr += stop - 1
      }
      if (ident(open + 1) && (w(open + 1) == "cfg" || w(open + 1) == "cfg_attr")) cfgAttr += stop - 1
      attrStart[stop - 1] = i
      skipTo[i] = stop
      i = stop
    }
  }

  // ---- the next token of a kind at the same depth: one pass backwards each, so every look ahead is a step.

  /** For each token: the first token from it on, at its own depth, that [wanted] takes; NONE when a `;` or a closer comes first (a closer is returned when [closers]). */
  private fun nextAt(skipBraces: Boolean, closers: Boolean = false, wanted: (Int) -> Boolean): IntArray {
    val a = IntArray(n + 1)
    a[n] = NONE
    for (i in n - 1 downTo 0) {
      a[i] = when {
        wanted(i) -> i
        closer(i) -> if (closers) i else NONE
        semi(i) -> NONE
        opener(i) && (skipBraces || !p(i, '{')) -> a[minOf(n, after(i))]
        else -> a[i + 1]
      }
    }
    return a
  }

  private val nextBraceOrLet by lazy { nextAt(false) { p(it, '{') || kw(it, "let") } }
  private val nextBrace by lazy { nextAt(false) { p(it, '{') } }
  private val nextBraceOrSemi by lazy { nextAt(false) { p(it, '{') || semi(it) } }
  private val nextEquals by lazy { nextAt(true) { p(it, '=') } }
  private val nextAndOrBrace by lazy { nextAt(false) { ps(it, "&&") || p(it, '{') } }
  private val nextIn by lazy { nextAt(true) { kw(it, "in") } }
  private val nextArrow by lazy { nextAt(true) { ps(it, "=>") } }
  private val nextIfOrArrow by lazy { nextAt(true) { kw(it, "if") || ps(it, "=>") } }
  private val nextExprEnd by lazy { nextAt(true, closers = true) { p(it, ',') || semi(it) } }
  private val nextStmtEnd by lazy { nextAt(true, closers = true) { semi(it) } }

  private fun at(a: IntArray, i: Int): Int = if (i < 0) NONE else if (i >= n) NONE else a[i]

  // ---- declarations

  private fun add(name: String, start: Int, kind: SymbolKind, owner: String?, scope: IntRange?, type: String?, labels: String?, exported: Boolean = false) {
    decls += Decl(name, kind, owner, start, lines.lineOf(start), scope, exported && scope == null, lines.head(start), type, labels)
  }

  private fun declare(i: Int, kind: SymbolKind, owner: String?, scope: IntRange?, type: String?, labels: String?, exported: Boolean = false) {
    declared[i] = true
    add(w(i), t[i].start, kind, owner, scope, type, labels, exported)
  }

  private fun consume(from: Int, to: Int) {
    for (k in maxOf(0, from) until minOf(n, to)) consumed[k] = true
  }

  /** Whether `pub` stands before the item whose keyword is at [k] (past `unsafe`, `async`, `const`, `extern "C"`, `default`, attributes). */
  private fun exportedBefore(k: Int): Boolean {
    var j = k - 1
    var guard = 0
    while (j >= 0 && guard++ < 8) {
      when {
        kw(j, "unsafe") || kw(j, "async") || kw(j, "const") || kw(j, "extern") || (ident(j) && w(j) == "default") || t[j].kind == TokKind.STRING -> j--
        p(j, ')') -> {
          var o = j - 1
          var steps = 0
          while (o >= 0 && steps++ < 16 && !(p(o, '(') && end[o] == j)) o--
          if (o < 0 || !kw(o - 1, "pub")) return false
          return true
        }
        kw(j, "pub") -> return true
        else -> return false
      }
    }
    return false
  }

  /** Whether a module declared at [k] carries `#[path = …]`: then its file is not where its name says. */
  private fun movedBefore(k: Int): Boolean = attributeBefore(k, pathAttr)

  /** Whether an item at [k] carries one of the attributes whose ends are [ends]. */
  private fun attributeBefore(k: Int, ends: Set<Int>): Boolean {
    var j = k - 1
    var guard = 0
    while (j >= 0 && guard++ < 32) {
      if (kw(j, "pub")) j--
      else if (p(j, ')') && j > 0) {
        var o = j - 1
        var steps = 0
        while (o >= 0 && steps++ < 16 && !(p(o, '(') && end[o] == j)) o--
        j = o - 1
      }
      else if (j in attrStart) {
        if (j in ends) return true
        j = attrStart.getValue(j) - 1
      }
      else return false
    }
    return false
  }

  /** Whether the token at [k] starts an item: nothing, `;`, a brace or an attribute stands before it, past `pub(…)`, `unsafe`, `default`. */
  private fun itemStart(k: Int): Boolean {
    var j = k - 1
    var guard = 0
    while (j >= 0 && guard++ < 8) {
      when {
        kw(j, "unsafe") || kw(j, "pub") || (ident(j) && w(j) == "default") -> j--
        p(j, ')') && j > 0 -> {
          var o = j - 1
          var steps = 0
          while (o >= 0 && steps++ < 16 && !(p(o, '(') && end[o] == j)) o--
          if (o < 1 || !kw(o - 1, "pub")) return false
          j = o - 2
        }
        else -> return semi(j) || p(j, '{') || p(j, '}') || j in attrStart
      }
    }
    return j < 0
  }

  /** The end of the angle brackets that open at [i]; `->` and `=>` are single tokens and never close one. */
  private fun angleEnd(i: Int): Int {
    var depth = 0
    var j = i
    var steps = 0
    while (j < n && steps++ < ANGLE_MAX) {
      when {
        p(j, '<') -> depth++
        p(j, '>') -> if (--depth == 0) return j + 1
        p(j, '{') || semi(j) -> return j
        opener(j) -> {
          j = after(j)
          continue
        }
        closer(j) -> return j
      }
      j++
    }
    return minOf(n, j)
  }

  /** The generic parameters between [open] (a `<`) and [stop]: types and constants, seen in [scope]. */
  private fun genericParameters(open: Int, stop: Int, scope: IntRange) {
    var j = open + 1
    var depth = 1
    var expect = true
    while (j < stop) {
      when {
        p(j, '<') -> depth++
        p(j, '>') -> depth--
        p(j, ',') && depth == 1 -> {
          expect = true
          j++
          continue
        }
        opener(j) -> {
          j = after(j)
          expect = false
          continue
        }
      }
      if (expect && depth == 1) {
        if (kw(j, "const") && name(j + 1)) declare(j + 1, SymbolKind.CONSTANT, null, scope, null, null)
        else if (name(j)) declare(j, SymbolKind.TYPE, null, scope, null, null)
        expect = false
      }
      j++
    }
  }

  /** A type as a path (`Order`, `crate::model::Order`, `Self`) where it is one: what a value of it is. References and `mut` are passed over; type arguments dropped. */
  private fun typePath(from: Int): Pair<String?, Int> {
    var j = from
    var guard = 0
    while (guard++ < 8 && (p(j, '&') || ps(j, "&&") || kw(j, "mut") || (j in 0 until n && t[j].kind == TokKind.TEXT))) j++
    val leading = ps(j, "::")
    if (leading) j++
    if (!segment(j)) return null to -1
    val parts = ArrayList<String>(2)
    var last = j
    parts += w(j)
    j++
    while (ps(j, "::") && segment(j + 1) && parts.size < CHAIN_MAX) {
      parts += w(j + 1)
      last = j + 1
      j += 2
    }
    if (ps(j, "::") && p(j + 1, '<')) return null to -1
    return (if (leading) "::" else "") + parts.joinToString("::") to last
  }

  /** The type of a value as its initializer states it: a struct written in braces (`Order { … }`), `&` and `mut` aside. */
  private fun valueType(from: Int): String? {
    var j = from
    if (p(j, '&')) j++
    if (kw(j, "mut")) j++
    val (path, last) = typePath(j)
    if (path == null || last < 0) return null
    return if (p(last + 1, '{')) path else null
  }

  private fun context(containers: List<Frame>): Frame? = containers.lastOrNull()

  private fun itemScope(ctx: Frame?): IntRange? = if (ctx != null && ctx.kind == BLOCK) ctx.scopeStart..maxOf(ctx.scopeStart, ctx.scopeEnd) else null
  private fun modOf(ctx: Frame?): String = ctx?.modPath ?: ""

  /** The names of a pattern between [from] and [stop]: what it binds, each seen in [scope]. Paths, constants and the fields of a struct in it are uses. */
  private fun pattern(from: Int, stop: Int, kind: SymbolKind, scope: IntRange, type: String?) {
    val single = name(from) && from + 1 == stop || (kw(from, "mut") || kw(from, "ref")) && name(from + 1) && from + 2 == stop
    var j = from
    val braces = ArrayList<Int>()
    while (j < stop) {
      consumed[j] = true
      while (braces.isNotEmpty() && (end[braces.last()] <= j)) braces.removeAt(braces.size - 1)
      if (p(j, '{')) {
        braces += j
        j++
        continue
      }
      if (name(j)) {
        val key = braces.isNotEmpty() && (p(j - 1, '{') || p(j - 1, ',')) && p(j + 1, ':')
        val path = ps(j + 1, "::") || ps(j - 1, "::") || p(j + 1, '(') || p(j + 1, '{') || p(j + 1, '!') || p(j + 1, '.')
        val word = w(j)
        val binds = !key && !path && word != "_" && (word[0].isLowerCase() || word[0] == '_' || p(j + 1, '@')) && !p(j - 1, '.')
        if (key) keyOf[j] = pathBefore(braces.last()) ?: ""
        if (binds) declare(j, kind, null, scope, if (single) type else null, null)
      }
      j++
    }
  }

  /** The path before the brace at [brace] (`Order`, `model::Order`, `Self`); "" when generic arguments stand before it after `::`; null when it is no path. */
  private fun pathBefore(brace: Int): String? {
    var j = brace - 1
    if (p(j, '>')) {
      var depth = 0
      var k = j
      var steps = 0
      while (k >= 0 && steps++ < ANGLE_BACK) {
        if (p(k, '>')) depth++
        else if (p(k, '<') && --depth == 0) break
        k--
      }
      return if (k > 0 && depth == 0 && ps(k - 1, "::")) "" else null
    }
    if (!(name(j) || kw(j, "Self"))) return null
    val parts = ArrayList<String>(2)
    parts += w(j)
    while (ps(j - 1, "::") && segment(j - 2) && parts.size < CHAIN_MAX) {
      j -= 2
      parts += w(j)
    }
    return parts.asReversed().joinToString("::")
  }

  /** Splits the list between [open] and its closer at its commas, angle brackets counted: each part as [from, to). */
  private fun parts(open: Int): List<IntArray> {
    val stop = minOf(n, if (closed[open]) end[open] else maxOf(end[open], open + 1))
    val out = ArrayList<IntArray>()
    var a = open + 1
    var j = a
    var angle = 0
    while (j < stop) {
      when {
        opener(j) -> {
          j = after(j)
          continue
        }
        p(j, '<') -> angle++
        p(j, '>') -> if (angle > 0) angle--
        p(j, ',') && angle == 0 -> {
          if (j > a) out += intArrayOf(a, j)
          a = j + 1
        }
      }
      j++
    }
    if (a < stop) out += intArrayOf(a, stop)
    return out
  }

  /** The first `:` alone at the depth of [from], before [stop]; -1 when none. */
  private fun colonIn(from: Int, stop: Int): Int {
    var j = from
    while (j < stop) {
      if (p(j, ':')) return j
      j = if (opener(j)) after(j) else j + 1
    }
    return -1
  }

  private fun skipAttributes(from: Int): Int {
    var j = from
    var guard = 0
    while (j < n && skipTo[j] > j && guard++ < 64) j = skipTo[j]
    return j
  }

  /** Parameters of a function or closure: `self` in its forms, else a pattern and its type. */
  private fun parameters(list: List<IntArray>, scope: IntRange) {
    for (part in list) {
      val a = skipAttributes(part[0])
      val b = part[1]
      if (a >= b) continue
      var s = a
      while (s < b && (p(s, '&') || ps(s, "&&") || kw(s, "mut") || t[s].kind == TokKind.TEXT)) s++
      if (kw(s, "self")) {
        val type = if (p(s + 1, ':')) typePath(s + 2).first else null
        declare(s, SymbolKind.PARAMETER, null, scope, type ?: "Self", null)
        continue
      }
      val colon = colonIn(a, b)
      val type = if (colon >= 0) typePath(colon + 1).first else null
      pattern(a, if (colon >= 0) colon else b, SymbolKind.PARAMETER, scope, type)
    }
  }

  // ---- items

  private fun fnItem(k: Int, ctx: Frame?) {
    val nameAt = k + 1
    var j = k + 2
    var generics = -1
    if (p(j, '<')) {
      generics = j
      j = angleEnd(j)
    }
    val params = if (p(j, '(')) j else -1
    if (params >= 0) j = after(params)
    val result = if (ps(j, "->")) typePath(j + 1).first else null
    val body = at(nextBraceOrSemi, j)
    val bodyIsBlock = body != NONE && p(body, '{')
    val stop = if (body == NONE) minOf(n, j) else body
    consume(k, stop)
    val endAt = if (bodyIsBlock) endOffset(body) else if (body != NONE) t[body].end else startOf(stop)
    val range = t[k].start..maxOf(t[k].start, endAt)
    when (ctx?.kind) {
      IMPL, TRAIT -> declare(nameAt, SymbolKind.METHOD, ctx.owner, null, result, labelsOf("", ctx.ownerAt), exportedBefore(k) || ctx.kind == TRAIT)
      BLOCK -> declare(nameAt, SymbolKind.FUNCTION, null, itemScope(ctx), result, null)
      else -> declare(nameAt, SymbolKind.FUNCTION, null, null, result, labelsOf(modOf(ctx)), exportedBefore(k))
    }
    if (generics >= 0) genericParameters(generics, params.takeIf { it >= 0 } ?: stop, range)
    if (params >= 0) parameters(parts(params), range)
    if (bodyIsBlock) registered[body] = Registered(BLOCK, modOf(ctx), null, -1)
  }

  private fun fields(open: Int, owner: String, ownerAt: Int) {
    for (part in parts(open)) {
      var a = skipAttributes(part[0])
      if (kw(a, "pub")) {
        a++
        if (p(a, '(')) a = after(a)
      }
      if (name(a) && p(a + 1, ':')) declare(a, SymbolKind.FIELD, owner, null, typePath(a + 2).first, labelsOf("", ownerAt), true)
    }
  }

  private fun structItem(k: Int, ctx: Frame?) {
    val nameAt = k + 1
    var j = k + 2
    var generics = -1
    if (p(j, '<')) {
      generics = j
      j = angleEnd(j)
    }
    val stop: Int
    var body = -1
    if (p(j, '(')) stop = at(nextStmtEnd, j).let { if (it == NONE) after(j) else it + 1 }
    else {
      val found = at(nextBraceOrSemi, j)
      if (found != NONE && p(found, '{')) {
        body = found
        stop = after(found)
      }
      else stop = if (found == NONE) minOf(n, j) else found + 1
    }
    consume(k, stop)
    val range = t[k].start..maxOf(t[k].start, startOf(minOf(stop, n) - 1).let { if (stop - 1 in 0 until n) t[stop - 1].end else it })
    declare(nameAt, SymbolKind.TYPE, null, itemScope(ctx), null, labelsOf(modOf(ctx)), exportedBefore(k))
    if (generics >= 0) genericParameters(generics, j, range)
    if (body >= 0 && ctx?.kind != BLOCK) fields(body, w(nameAt), t[nameAt].start)
  }

  private fun enumItem(k: Int, ctx: Frame?) {
    val nameAt = k + 1
    var j = k + 2
    var generics = -1
    if (p(j, '<')) {
      generics = j
      j = angleEnd(j)
    }
    val found = at(nextBraceOrSemi, j)
    val body = if (found != NONE && p(found, '{')) found else -1
    val stop = if (body >= 0) after(body) else if (found == NONE) minOf(n, j) else found + 1
    consume(k, stop)
    val range = t[k].start..maxOf(t[k].start, if (stop - 1 in 0 until n) t[stop - 1].end else text.length)
    declare(nameAt, SymbolKind.TYPE, null, itemScope(ctx), null, labelsOf(modOf(ctx)), exportedBefore(k))
    if (generics >= 0) genericParameters(generics, j, range)
    if (body < 0 || ctx?.kind == BLOCK) return
    val owner = w(nameAt)
    for (part in parts(body)) {
      val a = skipAttributes(part[0])
      if (!name(a)) continue
      declare(a, SymbolKind.CONSTANT, owner, null, null, labelsOf("", t[nameAt].start), true)
      if (p(a + 1, '{')) fields(a + 1, w(a), t[a].start)
    }
  }

  private fun traitItem(k: Int, ctx: Frame?) {
    val nameAt = k + 1
    var j = k + 2
    var generics = -1
    if (p(j, '<')) {
      generics = j
      j = angleEnd(j)
    }
    val found = at(nextBraceOrSemi, j)
    val body = if (found != NONE && p(found, '{')) found else -1
    val stop = if (found == NONE) minOf(n, j) else found
    consume(k, stop)
    val range = t[k].start..maxOf(t[k].start, if (body >= 0) endOffset(body) else startOf(stop))
    declare(nameAt, SymbolKind.INTERFACE, null, itemScope(ctx), null, labelsOf(modOf(ctx)), exportedBefore(k))
    if (generics >= 0) genericParameters(generics, j, range)
    if (body >= 0) registered[body] = Registered(TRAIT, modOf(ctx), w(nameAt), t[nameAt].start)
  }

  private fun implItem(k: Int, ctx: Frame?) {
    var j = k + 1
    var generics = -1
    if (p(j, '<')) {
      generics = j
      j = angleEnd(j)
    }
    if (kw(j, "const")) j++
    if (p(j, '!')) j++
    var (path, last) = typePath(j)
    var trait: String? = null
    var next = if (last >= 0) (if (p(last + 1, '<')) angleEnd(last + 1) else last + 1) else j
    if (kw(next, "for")) {
      trait = path
      val (other, otherLast) = typePath(next + 1)
      path = other
      last = otherLast
    }
    val found = at(nextBraceOrSemi, next)
    val body = if (found != NONE && p(found, '{')) found else -1
    val stop = if (found == NONE) minOf(n, next + 1) else found
    consume(k, stop)
    val range = t[k].start..maxOf(t[k].start, if (body >= 0) endOffset(body) else startOf(stop))
    val owner = path?.substringAfterLast("::") ?: "_"
    val start = if (last >= 0 && path != null) t[last].start else t[k].start
    // Declared also inside a function: `Self` in its body is its own type, not that of an `impl` around it.
    val bodyRange = if (body >= 0) t[body].start..maxOf(t[body].start, endOffset(body)) else null
    add(owner, start, SymbolKind.IMPORT, null, itemScope(ctx), IMPL_OF + (path ?: ""), labelsOf(modOf(ctx), -1, bodyRange, trait))
    if (generics >= 0) genericParameters(generics, next, range)
    if (body >= 0) registered[body] = Registered(IMPL, modOf(ctx), owner, start)
  }

  private fun typeItem(k: Int, ctx: Frame?) {
    val nameAt = k + 1
    var j = k + 2
    var generics = -1
    if (p(j, '<')) {
      generics = j
      j = angleEnd(j)
    }
    val endAt = at(nextStmtEnd, j).let { if (it == NONE) minOf(n, j) else it }
    val eq = at(nextEquals, j).takeIf { it != NONE && it < endAt }
    val aliased = if (eq != null) typePath(eq + 1).first else null
    consume(k, endAt)
    val range = t[k].start..maxOf(t[k].start, startOf(endAt))
    when (ctx?.kind) {
      IMPL, TRAIT -> declare(nameAt, SymbolKind.TYPE, ctx.owner, null, aliased, labelsOf("", ctx.ownerAt), true)
      else -> declare(nameAt, SymbolKind.TYPE, null, itemScope(ctx), aliased, labelsOf(modOf(ctx)), exportedBefore(k))
    }
    if (generics >= 0) genericParameters(generics, j, range)
  }

  private fun valueItem(k: Int, nameAt: Int, kind: SymbolKind, ctx: Frame?) {
    val type = if (p(nameAt + 1, ':')) typePath(nameAt + 2).first else null
    val endAt = at(nextStmtEnd, nameAt).let { if (it == NONE) minOf(n, nameAt + 1) else it }
    val eq = at(nextEquals, nameAt).takeIf { it != NONE && it < endAt }
    consume(k, eq?.plus(1) ?: endAt)
    if (w(nameAt) == "_") {
      declared[nameAt] = true
      return
    }
    when (ctx?.kind) {
      IMPL, TRAIT -> declare(nameAt, kind, ctx.owner, null, type, labelsOf("", ctx.ownerAt), true)
      BLOCK -> declare(nameAt, kind, null, itemScope(ctx), type, if (kind == SymbolKind.VARIABLE) j3.code.RUST_STATIC else null)
      else -> declare(nameAt, kind, null, itemScope(ctx), type, labelsOf(modOf(ctx)), exportedBefore(k))
    }
  }

  private fun modItem(k: Int, ctx: Frame?) {
    val nameAt = k + 1
    consume(k, k + 2)
    val parent = modOf(ctx)
    val moved = movedBefore(k) || ctx?.moved == true
    val macroUse = attributeBefore(k, macroUseAttr)
    if (p(k + 2, '{')) {
      val brace = k + 2
      val inner = if (parent.isEmpty()) w(nameAt) else parent + "::" + w(nameAt)
      val body = t[brace].start..maxOf(t[brace].start, endOffset(brace))
      if (ctx?.kind == BLOCK) {
        // A module inside a function is not followed: what it holds is seen inside it only.
        declare(nameAt, SymbolKind.IMPORT, null, itemScope(ctx), MOD_INLINE, labelsOf("", macroUse = macroUse))
        registered[brace] = Registered(BLOCK, parent, null, -1)
        return
      }
      else if (inner.length > MOD_PATH_MAX || parent.count { it == ':' } >= 2 * MOD_DEPTH_MAX || parent.endsWith(DEEP)) {
        // Deeper or longer than any real module: one module stands for all of them, never followed from outside, and
        // nothing in it is certain (the rules see the mark).
        val deep = if (parent.endsWith(DEEP)) parent else if (parent.isEmpty()) DEEP else "$parent::$DEEP"
        declare(nameAt, SymbolKind.IMPORT, null, null, MOD_INLINE, labelsOf(parent, -1, body, deep = true), exportedBefore(k))
        registered[brace] = Registered(MOD, deep, null, -1, moved)
        return
      }
      else declare(nameAt, SymbolKind.IMPORT, null, null, MOD_INLINE, labelsOf(parent, -1, body, macroUse = macroUse), exportedBefore(k))
      registered[brace] = Registered(MOD, inner, null, -1, moved)
    }
    else {
      val type = if (moved) MOD_MOVED else MOD_FILE
      declare(nameAt, SymbolKind.IMPORT, null, itemScope(ctx), type, labelsOf(if (ctx?.kind == BLOCK) "" else parent, macroUse = macroUse), exportedBefore(k))
    }
  }

  private fun macroItem(k: Int, ctx: Frame?) {
    val nameAt = k + 2
    declared[k] = true
    declared[k + 1] = true
    declare(nameAt, SymbolKind.FUNCTION, null, itemScope(ctx), MACRO, if (ctx?.kind == BLOCK) null else labelsOf(modOf(ctx)), true)
    val body = k + 3
    val stop = if (opener(body)) after(body) else body
    for (j in k until minOf(n, stop)) {
      if (j != nameAt) declared[j] = true
      consumed[j] = true
    }
    skipTo[k] = minOf(n, maxOf(stop, k + 3))
  }

  /** A `use` declaration: each name it brings, and every name of its paths as a use of the path before it. */
  private fun useItem(k: Int, ctx: Frame?) {
    val endAt = at(nextStmtEnd, k + 1).let { if (it == NONE) n else it }
    consume(k, endAt)
    declared[k] = true
    val inBlock = ctx?.kind == BLOCK
    val scope = itemScope(ctx)
    val conditional = if (attributeBefore(k, cfgAttr)) CONDITIONAL else null
    val grouped = LinkedHashMap<String, LinkedHashMap<String, String>>()
    val globs = ArrayList<String>()
    fun bring(target: String, local: String, imported: String, at: Int) {
      if (inBlock) {
        if (scope != null) add(local, at, SymbolKind.IMPORT, null, scope, USE_OF + if (target.isEmpty()) imported else "$target::$imported", conditional)
      }
      else grouped.getOrPut(target) { LinkedHashMap() }[local] = imported
    }
    fun glob(target: String, at: Int) {
      if (inBlock) {
        // Marked when under a build condition: a macro call it could reach is then a list (R.1).
        if (scope != null) add("*", at, SymbolKind.IMPORT, null, scope, USE_OF + target, conditional)
      }
      else globs += target
    }
    // The prefixes of the groups that are open, the innermost last; each as its written parts.
    val prefixes = ArrayList<List<String>>()
    prefixes.add(emptyList())
    var j = k + 1
    var guard = 0
    while (j < endAt && guard++ < 10_000) {
      if (p(j, '}')) {
        if (prefixes.size > 1) prefixes.removeAt(prefixes.size - 1)
        j++
        continue
      }
      if (p(j, ',')) {
        j++
        continue
      }
      val prefix = prefixes.last()
      val parts = ArrayList<String>(prefix)
      if (ps(j, "::")) {
        if (parts.isEmpty()) parts += "::"
        j++
      }
      if (p(j, '{')) {
        prefixes.add(parts)
        j++
        continue
      }
      if (p(j, '*')) {
        glob(joinPath(parts), j)
        j++
        continue
      }
      // A path: its names, then `::{`, `::*`, `as x` or nothing.
      var lastAt = -1
      while (j < endAt && segment(j)) {
        val word = w(j)
        val qualifier = joinPath(parts)
        if (!segment(j) || rustKeyword(word) && !raw(j)) declared[j] = true
        else if (parts.isNotEmpty()) overrides[j] = Use(word, t[j].start, if (parts.size == 1 && parts[0] == "::") "::" else "$qualifier::", true)
        parts += word
        lastAt = j
        j++
        if (ps(j, "::") && (segment(j + 1) || p(j + 1, '{') || p(j + 1, '*'))) j++ else break
      }
      if (p(j, '{')) {
        prefixes.add(ArrayList(parts))
        j++
        continue
      }
      if (p(j, '*')) {
        glob(joinPath(parts), j)
        j++
        continue
      }
      if (lastAt < 0) {
        j++
        continue
      }
      var local = parts.last()
      var localAt = lastAt
      if (kw(j, "as") && (name(j + 1) || p(j + 1, '_'))) {
        declared[j] = true
        declared[j + 1] = true
        local = w(j + 1)
        localAt = j + 1
        j += 2
      }
      if (local == "_") continue
      val written = parts.last()
      if (written == "self") {
        // `a::b::{self}` brings `b`.
        val inner = parts.dropLast(1)
        if (inner.isEmpty() || inner.last() == "::") continue
        val imported = inner.last()
        bring(joinPath(inner.dropLast(1)), if (localAt == lastAt) imported else local, imported, t[localAt].start)
        continue
      }
      if (rustKeyword(written) && !raw(lastAt)) continue
      bring(joinPath(parts.dropLast(1)), local, written, t[localAt].start)
    }
    if (inBlock) return
    val start = t[k].start
    for ((target, names) in grouped) imports += Import(null, target, names, start)
    for (target in globs) imports += Import("*", target, emptyMap(), start)
  }

  private fun joinPath(parts: List<String>): String =
    if (parts.firstOrNull() == "::") "::" + parts.drop(1).joinToString("::") else parts.joinToString("::")

  // ---- statements and expressions

  private fun letStatement(k: Int, block: Frame) {
    val stmt = at(nextStmtEnd, k + 1).let { if (it == NONE) n else it }
    var j = k + 1
    var stop = -1
    while (j < stmt) {
      if (p(j, ':') || p(j, '=')) {
        stop = j
        break
      }
      j = if (opener(j)) after(j) else j + 1
    }
    if (stop < 0) stop = stmt
    val type = when {
      p(stop, ':') -> typePath(stop + 1).first
      p(stop, '=') -> valueType(stop + 1)
      else -> null
    }
    val seenFrom = if (stmt < n && semi(stmt)) t[stmt].end else startOf(stmt)
    val first = minOf(seenFrom, block.scopeEnd)
    consumed[k] = true
    pattern(k + 1, stop, SymbolKind.VARIABLE, first..maxOf(first, block.scopeEnd), type)
  }

  /** `if` and `while`: the names their `let`s bind are seen from the end of what they match on to the end of the body. */
  private fun condition(k: Int) {
    var j = k + 1
    val pending = ArrayList<IntArray>()
    var body = -1
    var steps = 0
    while (steps++ < CONDITION_LETS) {
      val x = at(nextBraceOrLet, j)
      if (x == NONE) return
      if (p(x, '{')) {
        body = x
        break
      }
      val eq = at(nextEquals, x + 1)
      if (eq == NONE) return
      val stop = at(nextAndOrBrace, eq + 1)
      if (stop == NONE) return
      consumed[x] = true
      pending += intArrayOf(x + 1, eq, stop)
      if (p(stop, '{')) {
        body = stop
        break
      }
      j = stop + 1
    }
    if (body < 0) return
    registered[body] = Registered(BLOCK, "", null, -1)
    val bodyEnd = endOffset(body)
    for (let in pending) {
      val first = t[let[2]].start
      pattern(let[0], let[1], SymbolKind.VARIABLE, first..maxOf(first, bodyEnd), null)
    }
  }

  private fun forLoop(k: Int) {
    if (p(k + 1, '<')) return
    val inAt = at(nextIn, k + 1)
    if (inAt == NONE) return
    val body = at(nextBrace, inAt + 1)
    if (body == NONE) return
    registered[body] = Registered(BLOCK, "", null, -1)
    consumed[inAt] = true
    val first = t[body].start
    pattern(k + 1, inAt, SymbolKind.VARIABLE, first..maxOf(first, endOffset(body)), null)
  }

  private fun matchArms(k: Int) {
    val body = at(nextBrace, k + 1)
    if (body == NONE) return
    registered[body] = Registered(BLOCK, "", null, -1)
    val stop = minOf(n, if (closed[body]) end[body] else maxOf(end[body], body + 1))
    var j = body + 1
    var guard = 0
    while (j < stop && guard++ < 100_000) {
      j = skipAttributes(j)
      val arrow = at(nextArrow, j)
      if (arrow == NONE || arrow >= stop) return
      val patternEnd = at(nextIfOrArrow, j).let { if (it == NONE || it > arrow) arrow else it }
      val armEnd: Int
      val next: Int
      if (p(arrow + 1, '{')) {
        armEnd = endOffset(arrow + 1)
        val past = after(arrow + 1)
        next = if (p(past, ',')) past + 1 else past
      }
      else {
        val e = at(nextExprEnd, arrow + 1)
        armEnd = if (e == NONE) startOf(stop) else startOf(e)
        next = if (e != NONE && p(e, ',')) e + 1 else stop
      }
      // A guard's `if` is no condition with a body of its own.
      if (patternEnd < arrow) consumed[patternEnd] = true
      val first = t[patternEnd].start
      pattern(j, patternEnd, SymbolKind.VARIABLE, first..maxOf(first, armEnd), null)
      if (next <= j) return
      j = next
    }
  }

  private fun closure(i: Int) {
    if (ps(i, "||")) return
    var j = i + 1
    var steps = 0
    while (j < n && steps++ < BAR_SEARCH && !p(j, '|')) {
      if (semi(j) || closer(j) || p(j, '{')) return
      j = if (opener(j)) after(j) else j + 1
    }
    if (!p(j, '|')) return
    val bar = j
    var k = bar + 1
    if (ps(k, "->")) k = at(nextBrace, k).let { if (it == NONE) k else it }
    val bodyEnd = if (p(k, '{')) endOffset(k) else at(nextExprEnd, k).let { if (it == NONE) text.length else startOf(it) }
    val first = t[bar].end
    val scope = first..maxOf(first, bodyEnd)
    consume(i, bar + 1)
    // The parameters between the bars, as a function's.
    val list = ArrayList<IntArray>()
    var a = i + 1
    var x = a
    var angle = 0
    while (x < bar) {
      when {
        opener(x) -> {
          x = after(x)
          continue
        }
        p(x, '<') -> angle++
        p(x, '>') -> if (angle > 0) angle--
        p(x, ',') && angle == 0 -> {
          if (x > a) list += intArrayOf(a, x)
          a = x + 1
        }
      }
      x++
    }
    if (a < bar) list += intArrayOf(a, bar)
    parameters(list, scope)
  }

  /** Whether a `|` at [i] opens a closure: nothing that could be an operand stands before it. */
  private fun closureAt(i: Int): Boolean {
    val j = i - 1
    if (j < 0) return true
    val tok = t[j]
    return when (tok.kind) {
      TokKind.IDENT -> !name(j) && !kw(j, "self") && !kw(j, "Self")
      TokKind.NUMBER, TokKind.STRING -> false
      else -> !(p(j, ')') || p(j, ']') || p(j, '}') || p(j, '?'))
    }
  }

  private fun walk() {
    val stack = ArrayList<Frame>()
    val containers = ArrayList<Frame>()
    var i = 0
    while (i < n) {
      while (stack.isNotEmpty() && stack.last().close <= i) {
        val gone = stack.removeAt(stack.size - 1)
        if (gone.container) containers.removeAt(containers.size - 1)
      }
      if (skipTo[i] > i) {
        i = skipTo[i]
        continue
      }
      val ctx = context(containers)
      if (consumed[i]) {
        if (opener(i)) stack += Frame(GROUP, end[i], 0, 0, modOf(ctx), null, -1, null)
        i++
        continue
      }
      val top = stack.lastOrNull()
      val tok = t[i]
      if (tok.kind == TokKind.IDENT) {
        if (top != null && top.kind == LITERAL && (p(i - 1, '{') || p(i - 1, ',')) && p(i + 1, ':') && name(i)) keyOf[i] = top.litPath ?: ""
        if (!raw(i)) when (w(i)) {
          "fn" -> if (name(i + 1)) fnItem(i, ctx)
          "struct" -> if (name(i + 1)) structItem(i, ctx)
          "union" -> if (name(i + 1) && (p(i + 2, '{') || p(i + 2, '<'))) structItem(i, ctx)
          "enum" -> if (name(i + 1)) enumItem(i, ctx)
          "trait" -> if (name(i + 1)) traitItem(i, ctx)
          "impl" -> if (itemStart(i)) implItem(i, ctx)
          "type" -> if (name(i + 1)) typeItem(i, ctx)
          "const" -> if ((name(i + 1) || p(i + 1, '_')) && p(i + 2, ':')) valueItem(i, i + 1, SymbolKind.CONSTANT, ctx)
          "static" -> {
            val at = if (kw(i + 1, "mut")) i + 2 else i + 1
            if (name(at) && p(at + 1, ':')) valueItem(i, at, SymbolKind.VARIABLE, ctx)
          }
          "mod" -> if (name(i + 1) && (p(i + 2, ';') || p(i + 2, '{'))) modItem(i, ctx)
          "use" -> if (itemStart(i)) useItem(i, ctx)
          "macro_rules" -> if (p(i + 1, '!') && name(i + 2)) {
            macroItem(i, ctx)
            continue
          }
          "extern" -> if (kw(i + 1, "crate")) {
            val stop = at(nextStmtEnd, i).let { if (it == NONE) n else it }
            for (k in i until stop) {
              declared[k] = true
              consumed[k] = true
            }
          }
          else if (p(i + 1, '{') || (t.getOrNull(i + 1)?.kind == TokKind.STRING && p(i + 2, '{'))) {
            val brace = if (p(i + 1, '{')) i + 1 else i + 2
            registered[brace] = Registered(EXTERN, modOf(ctx), null, -1)
          }
          "let" -> if (ctx != null && ctx.kind == BLOCK) letStatement(i, ctx)
          "if", "while" -> condition(i)
          "for" -> forLoop(i)
          "match" -> matchArms(i)
        }
      }
      else if (tok.kind == TokKind.PUNCT) {
        if ((p(i, '|') || ps(i, "||")) && closureAt(i)) closure(i)
        else if (p(i, '(') || p(i, '[')) stack += Frame(GROUP, end[i], 0, 0, modOf(ctx), null, -1, null)
        else if (p(i, '{')) {
          val reg = registered[i]
          val start = tok.start
          val frame = when {
            reg != null -> Frame(reg.kind, end[i], start, endOffset(i), if (reg.kind == BLOCK) modOf(ctx) else reg.modPath, reg.owner, reg.ownerAt, null, reg.moved || (reg.kind != MOD && ctx?.moved == true))
            else -> {
              val path = if (p(i - 1, '!')) null else pathBefore(i)
              if (path != null) Frame(LITERAL, end[i], start, endOffset(i), modOf(ctx), null, -1, path.ifEmpty { null })
              else Frame(BLOCK, end[i], start, endOffset(i), modOf(ctx), null, -1, null)
            }
          }
          stack += frame
          if (frame.container) containers += frame
        }
      }
      i++
    }
  }

  // ---- uses

  private fun uses(): List<Use> {
    val out = ArrayList<Use>()
    for (i in 0 until n) {
      if (t[i].kind != TokKind.IDENT || declared[i]) continue
      overrides[i]?.let {
        out += it
        continue
      }
      val word = w(i)
      if (!raw(i) && rustKeyword(word) && word != "self" && word != "Self") continue
      if (word == "_") continue
      val start = t[i].start
      val macro = p(i + 1, '!') && (p(i + 2, '(') || p(i + 2, '[') || p(i + 2, '{'))
      val labels = if (macro) MACRO_CALL else null
      val key = keyOf[i]
      out += when {
        key != null -> Use(word, start, key.ifEmpty { null }?.plus("{}"), true, SymbolKind.FIELD)
        p(i - 1, '.') -> Use(word, start, dotChain(i), true, if (p(i + 1, '(') || (ps(i + 1, "::") && p(i + 2, '<'))) SymbolKind.METHOD else SymbolKind.FIELD)
        ps(i - 1, "::") -> Use(word, start, pathChain(i), true, null, labels)
        else -> Use(word, start, null, false, null, labels)
      }
    }
    return out
  }

  /** The plain names before the dot before [i], joined by dots (`self.repo`); null when anything else stands there. */
  private fun dotChain(i: Int): String? {
    var j = i - 2
    if (!(name(j) || kw(j, "self"))) return null
    val parts = ArrayList<String>(2)
    parts += w(j)
    while (p(j - 1, '.')) {
      if (!name(j - 2) && !kw(j - 2, "self") || parts.size >= CHAIN_MAX) return null
      j -= 2
      parts += w(j)
    }
    if (ps(j - 1, "::") || (j > 0 && t[j - 1].kind == TokKind.NUMBER)) return null
    return parts.asReversed().joinToString(".")
  }

  /** The path before the `::` before [i], with its `::` (`a::b::`, `::a::`, `Self::`); generic arguments (`::<u8>`) passed over; null when it is no path. */
  private fun pathChain(i: Int): String? {
    var j = i - 2
    val parts = ArrayList<String>(2)
    while (true) {
      if (p(j, '>')) {
        var depth = 0
        var k = j
        var steps = 0
        while (k >= 0 && steps++ < ANGLE_BACK) {
          if (p(k, '>')) depth++
          else if (p(k, '<') && --depth == 0) break
          k--
        }
        if (k < 0 || depth != 0) return null
        j = if (ps(k - 1, "::")) k - 2 else k - 1
      }
      if (!segment(j)) return null
      parts += w(j)
      if (parts.size > CHAIN_MAX) return null
      if (!ps(j - 1, "::")) break
      if (!segment(j - 2) && !p(j - 2, '>')) {
        if (j - 2 >= 0 && t[j - 2].kind == TokKind.PUNCT && !p(j - 2, '>')) {
          return "::" + parts.asReversed().joinToString("::") + "::"
        }
        if (j - 2 < 0) return "::" + parts.asReversed().joinToString("::") + "::"
        return null
      }
      j -= 2
    }
    return parts.asReversed().joinToString("::") + "::"
  }
}
