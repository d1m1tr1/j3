package j3.code.swift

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
 * Swift's declarations, uses and imports from one file's text, by a tolerant parser of j3's own (ruling 2): it follows
 * the tokens and their brackets, never fails on a file that is half-written, and takes time in proportion to the
 * text (times the logarithm of its local names). What it writes down beyond the shared shape:
 * - a member's [Decl.owner] is the whole path of its type (`Outer.Inner`); the members of an `extension` are owned
 *   by the type it extends, as written;
 * - what a type inherits from or conforms to are declarations of kind IMPORT owned by it;
 * - where a type's body begins stands a PARAMETER `self` whose type is the type's path and whose scope is the body
 *   (named [SWIFT_EXTENDED] for an extension's body);
 * - a value's [Decl.type] is the type's name as stated (`Note`, `Note?` where it is optional), or `=` and the chain
 *   of names its value is made by (`=Store()`, `=self.repo?.find()`, with `!` at its end where the value is
 *   unwrapped by an `if let`) for the rules to follow;
 * - [Decl.labels] are a function's argument labels, each with `:` (asked for), `=` (has a default) or `*` (any
 *   number), a blank between them; a `#` before them says the declaration stands under `#if`;
 * - a plain name inside a type's body that no local name answers to is a member use with the qualifier
 *   [SWIFT_IMPLICIT]: it may be a member of `self`. A name after a leading dot (`.paid`) has as its qualifier a dot
 *   and the chain of what it is compared with, given to or switched over, where the file writes that;
 * - a use's [Use.labels] are the labels a call is written with (`_` for none), a `+` after them where a closure follows.
 */
object SwiftParser : LanguageParser {
  override fun parse(text: String, fileName: String): FileSymbols = try {
    swiftParse(text)
  }
  catch (_: RuntimeException) {
    // No input is known to get here; if one does, the file is given as broken rather than the click as failed.
    FileSymbols(Lang.SWIFT, null, emptyList(), emptyList(), emptyList(), true)
  }
}

internal fun swiftParse(text: String): FileSymbols = SwiftFile(text).parse()

/** The qualifier of a plain name that may be a member of the type it stands in. */
internal const val SWIFT_IMPLICIT = "?"

/** The name of the mark that stands where an extension's body begins, in place of `self`: no name of a file can be it. */
internal const val SWIFT_EXTENDED = "self@extension"

/** The alias of an import written `@testable import`. */
internal const val SWIFT_TESTABLE = "testable"

/** The start of a value's type that is the element of the sequence a chain of names gives (`for x in notes`): `in:notes`. */
internal const val SWIFT_ELEMENT = "in:"

/** The marks before the labels of a declaration: it stands under a build condition; it overrides what its type inherits; it stands in an extension that holds under a condition only (`where`); it stands in a protocol's own body. */
internal const val SWIFT_CONDITIONAL = '#'
internal const val SWIFT_OVERRIDE = '^'
internal const val SWIFT_CONSTRAINED = '~'
internal const val SWIFT_REQUIREMENT = '!'
internal const val SWIFT_MARKS = "#^~!"

private val RESERVED = setOf(
  "associatedtype", "class", "deinit", "enum", "extension", "func", "import", "init", "inout", "let", "operator", "precedencegroup", "protocol", "struct", "subscript",
  "typealias", "var", "break", "case", "catch", "continue", "default", "defer", "do", "else", "fallthrough", "for", "guard", "if", "in", "repeat", "return", "throw",
  "switch", "where", "while", "as", "await", "false", "is", "nil", "self", "Self", "super", "throws", "rethrows", "true", "try", "Any", "_", "public", "private",
  "fileprivate", "internal", "static",
)
private val MODIFIERS = setOf(
  "open", "final", "override", "mutating", "nonmutating", "lazy", "weak", "unowned", "required", "convenience", "dynamic", "optional", "indirect", "nonisolated",
  "isolated", "consuming", "borrowing", "prefix", "postfix", "infix", "distributed", "public", "private", "fileprivate", "internal", "static", "class",
)
private val DECL_WORDS = setOf(
  "class", "struct", "enum", "protocol", "extension", "func", "var", "let", "init", "subscript", "typealias", "associatedtype", "actor", "import", "case", "deinit",
)
private val TYPE_PREFIXES = setOf("inout", "some", "any", "borrowing", "consuming", "__owned", "__shared", "isolated", "sending", "unowned", "weak", "each", "repeat")
private val ACCESSORS = setOf("get", "set", "willSet", "didSet", "_modify", "_read")
private val LABELED = setOf("for", "while", "repeat", "switch", "if", "do")
private val BUILTIN_ATTRIBUTES = setOf(
  "objc", "objcMembers", "nonobjc", "escaping", "autoclosure", "discardableResult", "available", "inlinable", "inline", "usableFromInline", "frozen", "unknown",
  "testable", "main", "IBOutlet", "IBAction", "IBInspectable", "IBDesignable", "IBSegueAction", "NSManaged", "NSCopying", "UIApplicationMain", "NSApplicationMain",
  "dynamicMemberLookup", "dynamicCallable", "propertyWrapper", "resultBuilder", "Sendable", "unchecked", "preconcurrency", "convention", "retroactive", "attached",
  "freestanding", "warn_unqualified_access", "_exported", "_implementationOnly", "_spi", "backDeployed", "globalActor", "requires_stored_property_inits",
  "GKInspectable", "noreturn", "rethrows", "concurrent", "isolated", "inout", "noescape", "_disfavoredOverload", "_documentation", "unsafe", "safe",
)

private const val GROUP = 0
private const val BLOCK = 1
private const val TYPE_BODY = 2
private const val SWITCH = 3
private const val CHAIN_MAX = 8
private const val ANGLE_MAX = 64
private const val HEAD_MAX = 400
private const val ARGS_MAX = 24
private const val CASE_VALUE_MAX = 400
private const val PATH_MAX = 400

/** One open bracket while walking: for a type's body its [owner] path, for a block where its locals end, for a switch what it switches over. */
private class Frame(
  val kind: Int,
  val open: Int,
  val close: Int,
  val scopeEnd: Int,
  val owner: String? = null,
  val enum: Boolean = false,
  val exported: Boolean = false,
  val inherit: Boolean = false,
  val subject: String? = null,
  val constrained: Boolean = false,
  val requirement: Boolean = false,
) {
  /** For a switch: where the case that is being walked ends. */
  var caseEnd = -1
}

private class SwiftFile(private val text: String) {
  private val lexed = swiftLex(text)
  private val t: List<Tok>

  /** For every token: whether it stands under a build condition. */
  private val conditional: BooleanArray

  /** For every token: whether it stands in a branch of a build condition itself, in no bracket that opened inside the condition. */
  private val conditionalHere: BooleanArray

  init {
    val kept = ArrayList<Tok>(lexed.tokens.size)
    val under = java.util.BitSet()
    val beside = java.util.BitSet()
    var depth = 0
    // How deep in brackets each open condition began: a statement that deep is one of the condition's own.
    var began = IntArray(8)
    var brackets = 0
    for (tok in lexed.tokens) {
      if (tok.kind == TokKind.COMMENT) continue
      if (tok.kind == TokKind.TEXT) {
        if (text.startsWith("#if", tok.start)) {
          if (depth == began.size) began = began.copyOf(depth * 2)
          began[depth++] = brackets
        }
        else if (text.startsWith("#endif", tok.start) && depth > 0) depth--
        continue
      }
      if (tok.kind == TokKind.PUNCT && tok.end - tok.start == 1) {
        when (text[tok.start]) {
          '(', '[', '{' -> brackets++
          ')', ']', '}' -> if (brackets > 0) brackets--
        }
      }
      if (depth > 0) under.set(kept.size)
      if (depth > 0 && began[depth - 1] == brackets) beside.set(kept.size)
      kept += tok
    }
    t = kept
    conditional = BooleanArray(kept.size) { under.get(it) }
    conditionalHere = BooleanArray(kept.size) { beside.get(it) }
  }

  private val n = t.size

  /** For an opening bracket: the index of its closer, or of the token at which it was cut off (then [closed] is false). */
  private val end = IntArray(n) { -1 }
  private val closed = BooleanArray(n)

  /** For a closing bracket that has one: the index of its opener. */
  private val openOf = IntArray(n) { -1 }

  /** For every token: the index of the end of statement or closing bracket that follows it at its own depth, or [n]. */
  private val stmtEnd = IntArray(n + 1)
  private var broken = lexed.open
  private val lines = Lines(text)
  private val headings = ArrayList<Decl>()

  /** The type parameters whose bound written in `<…>` is no one named type, by their offset. */
  private val unboundable = HashSet<Int>()
  private val decls = ArrayList<Decl>()
  private val imports = ArrayList<Import>()

  /** Tokens that declare a name, or are otherwise no use of one. */
  private val declared = BooleanArray(n)

  /** `let`, `var` and `case` tokens the head of a statement has already read. */
  private val handled = BooleanArray(n)

  /** Tokens that stand in a type's body. */
  private val inType = BooleanArray(n)

  /** For a name after a leading dot: the chain of what it is matched against. */
  private val implicitOf = HashMap<Int, String>()
  private val braces = HashMap<Int, Frame>()

  private fun p(i: Int, c: Char): Boolean = i in 0 until n && t[i].kind == TokKind.PUNCT && t[i].end - t[i].start == 1 && text[t[i].start] == c
  private fun ps(i: Int, s: String): Boolean = i in 0 until n && t[i].kind == TokKind.PUNCT && t[i].end - t[i].start == s.length && text.startsWith(s, t[i].start)
  private fun w(i: Int): String = text.substring(t[i].start, t[i].end)
  private fun ident(i: Int): Boolean = i in 0 until n && t[i].kind == TokKind.IDENT
  private fun escaped(i: Int): Boolean = t[i].start > 0 && text[t[i].start - 1] == '`'
  private fun kw(i: Int, s: String): Boolean = ident(i) && t[i].end - t[i].start == s.length && text.startsWith(s, t[i].start) && !escaped(i)
  private fun reserved(i: Int): Boolean = t[i].end - t[i].start <= 15 && !escaped(i) && w(i) in RESERVED
  private fun name(i: Int): Boolean = ident(i) && !reserved(i)
  private fun semi(i: Int): Boolean = i >= n || t[i].kind == TokKind.SEMI
  private fun opener(i: Int): Boolean = p(i, '(') || p(i, '[') || p(i, '{')
  private fun closer(i: Int): Boolean = p(i, ')') || p(i, ']') || p(i, '}')
  private fun adjacent(i: Int): Boolean = i in 1 until n && t[i].start == t[i - 1].end
  private fun wordIn(i: Int, words: Set<String>): Boolean = ident(i) && t[i].end - t[i].start <= 24 && !escaped(i) && w(i) in words

  /** The first token after the group that opens at [i]. Always beyond [i]. */
  private fun after(i: Int): Int = if (closed[i]) end[i] + 1 else maxOf(end[i], i + 1)

  /** The offset at which the group that opens at [i] ends. */
  private fun endOffset(i: Int): Int = when {
    closed[i] -> t[end[i]].end
    end[i] in 0 until n -> t[end[i]].start
    else -> text.length
  }

  private fun offsetAt(i: Int): Int = if (i in 0 until n) t[i].start else text.length

  fun parse(): FileSymbols {
    match()
    walk()
    return FileSymbols(Lang.SWIFT, null, decls, uses(), imports, broken, headings)
  }

  /**
   * Pairs the brackets. A closer that fits no open bracket is passed over; a bracket left open ends at the end of
   * the text, or at the next `import`, `extension` or `protocol` that starts a line, which stand in no body.
   */
  private fun match() {
    val stack = IntArray(n)
    var top = 0
    val counts = IntArray(3)
    fun slot(c: Char): Int = when (c) { '(', ')' -> 0; '[', ']' -> 1; else -> 2 }
    for (i in 0 until n) {
      val tok = t[i]
      if (tok.kind == TokKind.IDENT && top > 0 && (tok.start == 0 || text[tok.start - 1] == '\n') && (kw(i, "import") || kw(i, "extension") || kw(i, "protocol"))) {
        while (top > 0) end[stack[--top]] = i
        counts.fill(0)
        broken = true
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
            openOf[i] = o
            counts[slot(c)]--
          }
          else {
            broken = true
            if (counts[slot(c)] > 0) {
              // The brackets opened since its own opener are cut off here.
              while (top > 0 && text[t[stack[top - 1]].start] != want) {
                val cut = stack[--top]
                end[cut] = i
                counts[slot(text[t[cut].start])]--
              }
              val o = stack[--top]
              end[o] = i
              closed[o] = true
              openOf[i] = o
              counts[slot(c)]--
            }
          }
        }
      }
    }
    if (top > 0) broken = true
    while (top > 0) end[stack[--top]] = n
    stmtEnd[n] = n
    for (i in n - 1 downTo 0) stmtEnd[i] = if (semi(i) || closer(i)) i else if (opener(i)) stmtEnd[minOf(n, after(i))] else stmtEnd[i + 1]
  }

  private fun add(name: String, start: Int, at: Int, kind: SymbolKind, owner: String?, scope: IntRange?, type: String?, exported: Boolean = false, labels: String? = null, word: Int = -1) {
    if (name.isEmpty() || name == "_") return
    var marks = ""
    if (scope == null) {
      if (at in 0 until n && conditional[at]) marks += SWIFT_CONDITIONAL
      if (word >= 0 && overrides(word)) marks += SWIFT_OVERRIDE
      if (owner != null && types.lastOrNull()?.constrained == true) marks += SWIFT_CONSTRAINED
      if (owner != null && types.lastOrNull()?.requirement == true) marks += SWIFT_REQUIREMENT
    }
    // A local name declared in a branch of a condition itself may be declared again in another branch.
    else if (owner == null && kind != SymbolKind.PARAMETER && at in 0 until n && conditionalHere[at]) marks += SWIFT_CONDITIONAL
    val marked = if (marks.isEmpty()) labels else marks + (labels ?: "")
    decls += Decl(name, kind, owner, start, lines.lineOf(start), scope, exported, headOf(start), type, marked)
  }

  private var headLine = -1
  private var headText = ""

  /** The declaring line of [start]: one string for all the names a line declares. */
  private fun headOf(start: Int): String {
    val line = lines.lineOf(start)
    if (line != headLine) {
      headLine = line
      headText = lines.head(start)
    }
    return headText
  }

  private fun declare(i: Int, kind: SymbolKind, owner: String?, scope: IntRange?, type: String?, exported: Boolean = false, labels: String? = null, word: Int = -1) {
    declared[i] = true
    add(w(i), t[i].start, i, kind, owner, scope, type, exported, labels, word)
  }

  /** The index of the `>` that closes the `<` at [open] where the two hold types, or -1. */
  private fun angleClose(open: Int): Int {
    var depth = 0
    var k = open
    var steps = 0
    while (k < n && steps++ < ANGLE_MAX) {
      val tok = t[k]
      if (tok.kind == TokKind.PUNCT) {
        if (p(k, '<')) depth++
        else if (p(k, '>')) {
          if (--depth == 0) return k
        }
        else if (p(k, '(') || p(k, '[')) {
          if (!closed[k]) return -1
          k = end[k]
        }
        else if (!(p(k, '.') || p(k, ',') || p(k, ':') || p(k, '?') || p(k, '!') || p(k, '&') || ps(k, "->") || ps(k, "==") || p(k, '@') || p(k, ')') || p(k, ']'))) return -1
      }
      else if (tok.kind != TokKind.IDENT) return -1
      k++
    }
    return -1
  }

  /** The index after the attributes and the words that may stand before a type at [from]. */
  private fun typeStart(from: Int): Int {
    var j = from
    var steps = 0
    while (steps++ < 8) {
      if (p(j, '@')) {
        j++
        if (ident(j)) j++
        if (p(j, '(') && adjacent(j)) j = after(j)
      }
      else if (wordIn(j, TYPE_PREFIXES) && (ident(j + 1) || p(j + 1, '(') || p(j + 1, '[') || p(j + 1, '@'))) j++
      else break
    }
    return j
  }

  /** The named type that starts at [from], without what it is made generic by, with a `?` after it where it is stated optional: `Store`, `Outer.Inner`, `Note?`; null for any other type. */
  private fun typeName(from: Int): String? {
    val j = typeStart(from)
    // An array of a named type, `[Note]`: what a `for … in` over it gives each name (a dictionary `[K: V]` is none).
    if (p(j, '[') && closed[j]) {
      // One level only: an array of arrays is not followed, and brackets nested ever deeper are not walked.
      if (p(typeStart(j + 1), '[')) return null
      val element = typeName(j + 1)
      if (element == null || typeNameEnd != end[j]) return null
      var k = end[j] + 1
      val out = StringBuilder("[").append(element).append(']')
      if (p(k, '?') && adjacent(k)) {
        out.append('?')
        k++
      }
      typeNameEnd = k
      return out.toString()
    }
    if (!(name(j) || kw(j, "Self"))) return null
    val out = StringBuilder(w(j))
    var k = j + 1
    var parts = 1
    while (true) {
      if (p(k, '<')) {
        val close = angleClose(k)
        if (close < 0) break
        k = close + 1
      }
      if (p(k, '.') && ident(k + 1) && parts < 4 && !kw(k + 1, "Type") && !kw(k + 1, "Protocol") && !kw(k + 1, "self")) {
        out.append('.').append(w(k + 1))
        k += 2
        parts++
      }
      else break
    }
    // Optional as stated: what is asked of it without unwrapping it is asked of Optional.
    if (p(k, '?') && adjacent(k)) {
      out.append('?')
      k++
    }
    typeNameEnd = k
    return out.toString()
  }

  /** The index after the type [typeName] read last. */
  private var typeNameEnd = 0

  /** As [typeName], for the type of a value: a composition (`P & Q`) is no one named type, so null. */
  private fun statedType(from: Int): String? {
    val named = typeName(from) ?: return null
    return if (p(typeNameEnd, '&')) null else named
  }

  /** The index after the type that starts at [from]: at the `=`, comma, brace or end of statement that follows it. */
  private fun typeEnd(from: Int): Int {
    var j = from
    var steps = 0
    while (j < n && steps++ < HEAD_MAX) {
      if (semi(j) || closer(j) || p(j, '=') || p(j, ',') || p(j, '{') || kw(j, "in") || kw(j, "where") || kw(j, "else")) return j
      j = when {
        p(j, '<') -> angleClose(j).let { if (it >= 0) it + 1 else j + 1 }
        opener(j) -> after(j)
        else -> j + 1
      }
    }
    return j
  }

  /**
   * The chain of names that starts at [from] (`a`, `Store()`, `self.repo.find()`), and the index after it; null where
   * no name starts. A call is written `()`, whatever its arguments; a `?` or `!` after a part is kept after it.
   */
  private fun chainFrom(from: Int): Pair<String, Int>? {
    var j = from
    val out = StringBuilder()
    var parts = 0
    while (true) {
      val named = name(j) || kw(j, "self") || kw(j, "Self") || kw(j, "super") || (parts > 0 && ident(j))
      if (!named) return null
      if (parts > 0) out.append('.')
      out.append(w(j))
      j++
      if (p(j, '<') && adjacent(j)) {
        val close = angleClose(j)
        if (close >= 0 && p(close + 1, '(')) j = close + 1
      }
      if (p(j, '(') && adjacent(j)) {
        if (!closed[j]) return null
        out.append("()")
        j = after(j)
      }
      parts++
      if ((p(j, '?') || p(j, '!')) && adjacent(j)) out.append(text[t[j].start])
      while ((p(j, '?') || p(j, '!')) && adjacent(j)) j++
      if (p(j, '.') && ident(j + 1) && parts < CHAIN_MAX) j++ else break
    }
    return out.toString() to j
  }

  /** What the value that starts at [from] is of, where one chain of names makes it: `=` and the chain; a type's name after `as`. [stop] is where the value is known to end. */
  private fun valueType(from: Int, stop: Int = -1): String? {
    var k = from
    var steps = 0
    // `try?` gives an optional of what follows it.
    var tried = false
    while ((kw(k, "try") || kw(k, "await")) && steps++ < 4) {
      k++
      if ((p(k, '?') || p(k, '!')) && adjacent(k)) {
        if (p(k, '?')) tried = true
        k++
      }
    }
    val (chain, e) = chainFrom(k) ?: return null
    if (e == stop || semi(e) || p(e, ',') || closer(e) || kw(e, "else")) return if (tried) "=$chain?" else "=$chain"
    if (kw(e, "as")) {
      val asked = p(e + 1, '?')
      val maybe = asked || tried
      return statedType(if (asked || p(e + 1, '!')) e + 2 else e + 1)?.let { if (maybe && !it.endsWith("?")) "$it?" else it }
    }
    return null
  }

  /** The chain of names that ends at the token [last], or null when what stands there is not one. */
  private fun chainEndingAt(last: Int): String? {
    val parts = ArrayList<String>(3)
    var j = last
    while (true) {
      var steps = 0
      var mark = ""
      while ((p(j, '?') || p(j, '!')) && adjacent(j + 1) && steps++ < 4) {
        mark = text[t[j].start].toString()
        j--
      }
      if (p(j, ')') && openOf[j] >= 0) {
        var b = openOf[j] - 1
        if (!adjacent(b + 1)) return null
        if (p(b, '>')) {
          // The arguments of a generic call: looked for a few tokens back only.
          var back = b
          var depth = 0
          var found = -1
          var looked = 0
          while (back >= 0 && looked++ < ANGLE_MAX) {
            if (p(back, '>')) depth++
            else if (p(back, '<') && --depth == 0) {
              found = back
              break
            }
            back--
          }
          if (found < 0) return null
          b = found - 1
        }
        if (!ident(b) || (reserved(b) && !kw(b, "init") && !kw(b, "self") && !kw(b, "Self"))) return null
        parts += w(b) + "()" + mark
        j = b
      }
      else if (ident(j) && (!reserved(j) || kw(j, "self") || kw(j, "Self") || kw(j, "super") || p(j - 1, '.'))) parts += w(j) + mark
      else return null
      if (p(j - 1, '.')) {
        if (parts.size >= CHAIN_MAX) return null
        // A dot with nothing before it: the chain hangs on a type the place gives, which is not written.
        if (!valueEnds(j - 2)) return null
        j -= 2
      }
      else break
    }
    return if (parts.size == 1) parts[0] else parts.asReversed().joinToString(".")
  }

  /** Whether a value can end at the token [i]: then a dot after it goes on with it. */
  private fun valueEnds(i: Int): Boolean {
    if (i !in 0 until n) return false
    val tok = t[i]
    return when (tok.kind) {
      TokKind.IDENT -> !reserved(i) || kw(i, "self") || kw(i, "Self") || kw(i, "super") || kw(i, "init") || p(i - 1, '.')
      TokKind.NUMBER, TokKind.STRING -> true
      TokKind.PUNCT -> p(i, ')') || p(i, ']') || p(i, '}') || p(i, '>') || ((p(i, '?') || p(i, '!')) && adjacent(i))
      else -> false
    }
  }

  // ---- the walk: declarations are found and marked; uses are read off afterwards.

  private val stack = ArrayList<Frame>()
  private val types = ArrayList<Frame>()
  private val blocks = ArrayList<Frame>()

  private fun walk() {
    var i = 0
    while (i < n) {
      while (stack.isNotEmpty() && stack.last().close <= i) {
        val gone = stack.removeAt(stack.size - 1)
        if (gone.kind == TYPE_BODY) types.removeAt(types.size - 1)
        if (gone.kind == BLOCK || gone.kind == SWITCH) blocks.removeAt(blocks.size - 1)
      }
      inType[i] = types.isNotEmpty()
      val tok = t[i]
      if (tok.kind == TokKind.IDENT) {
        if (!declared[i] && !p(i - 1, '.') && !escaped(i)) word(i)
      }
      else if (tok.kind == TokKind.PUNCT) {
        if (p(i, '{')) brace(i)
        else if (p(i, '(') || p(i, '[')) stack += Frame(GROUP, i, end[i], 0)
        else if (p(i, '@')) attribute(i)
      }
      i++
    }
  }

  private fun brace(i: Int) {
    val known = braces[i]
    val frame = if (known != null) Frame(known.kind, i, end[i], endOffset(i), known.owner, known.enum, known.exported, known.inherit, known.subject, known.constrained, known.requirement)
    else {
      closure(i)
      Frame(BLOCK, i, end[i], endOffset(i))
    }
    stack += frame
    if (frame.kind == TYPE_BODY) types += frame
    if (frame.kind == BLOCK || frame.kind == SWITCH) blocks += frame
  }

  private fun attribute(i: Int) {
    if (!ident(i + 1) || !adjacent(i + 1)) return
    if (t[i + 1].end - t[i + 1].start > 32 || w(i + 1) !in BUILTIN_ATTRIBUTES) return
    declared[i + 1] = true
    if (p(i + 2, '(') && adjacent(i + 2)) {
      // What a built-in attribute is given are words of its own, not names.
      val stop = minOf(n, after(i + 2), i + 3 + ANGLE_MAX)
      for (k in i + 3 until stop) if (t[k].kind == TokKind.IDENT) declared[k] = true
    }
  }

  /** Whether the word at [i] is the label of an argument: then it is no word of the language there. */
  private fun labelAt(i: Int): Boolean = p(i + 1, ':') && (p(i - 1, '(') || p(i - 1, ',')) && stack.lastOrNull()?.let { it.kind == GROUP && p(it.open, '(') } == true

  private fun word(i: Int) {
    val length = t[i].end - t[i].start
    if (length > 14) return
    if (labelAt(i)) {
      declared[i] = true
      return
    }
    // `private(set)`, `unowned(safe)`: the word in the parentheses is the modifier's own.
    if (p(i + 1, '(') && adjacent(i + 1) && ident(i + 2) && p(i + 3, ')') && wordIn(i, MODIFIERS) && (kw(i + 2, "set") || kw(i + 2, "safe") || kw(i + 2, "unsafe"))) declared[i + 2] = true
    when (w(i)) {
      "import" -> importDecl(i)
      "class" -> if (!(wordIn(i + 1, DECL_WORDS) || wordIn(i + 1, MODIFIERS) || p(i - 1, ':') || p(i - 1, ','))) typeDecl(i)
      "struct", "enum", "protocol", "extension" -> typeDecl(i)
      "actor" -> if (ident(i + 1) && (p(i + 2, '{') || p(i + 2, ':') || p(i + 2, '<'))) {
        declared[i] = true
        typeDecl(i)
      }
      "func" -> funcDecl(i, i + 1)
      "init" -> if (stack.lastOrNull()?.kind == TYPE_BODY) funcDecl(i, i)
      "subscript" -> if (stack.lastOrNull()?.kind == TYPE_BODY) funcDecl(i, i)
      "typealias", "associatedtype" -> aliasDecl(i)
      "let", "var" -> if (!handled[i]) valueDecl(i)
      "if", "guard", "while" -> conditions(i)
      "for" -> forHead(i)
      "switch" -> switchHead(i)
      "case" -> if (!handled[i]) caseAt(i)
      "default" -> stack.lastOrNull()?.let { if (it.kind == SWITCH && p(i + 1, ':')) it.caseEnd = caseEnd(it, i + 2) }
      "catch" -> catchAt(i)
      "some", "any" -> if (ident(i + 1)) declared[i] = true
      "async" -> if (p(i - 1, ')') || kw(i + 1, "let") || kw(i + 1, "throws") || ps(i + 1, "->") || kw(i + 1, "in")) declared[i] = true
      "get", "set", "willSet", "didSet", "_modify", "_read" -> accessor(i)
      else -> {
        if (wordIn(i, MODIFIERS) && !reserved(i)) {
          if (modifierAt(i)) declared[i] = true
        }
        else if (name(i) && p(i + 1, ':') && wordIn(i + 2, LABELED) && stack.lastOrNull()?.kind != GROUP) declared[i] = true  // a statement's label
      }
    }
  }

  /** Whether the word at [i], which can also be a name, stands as a modifier: before a declaration, or before another modifier that does. */
  private fun modifierAt(i: Int): Boolean {
    var j = i + 1
    var steps = 0
    while (steps++ < 6) {
      if (p(j, '(') && closed[j] && end[j] - j == 2 && ident(j + 1)) j = end[j] + 1  // unowned(safe), private(set)
      if (wordIn(j, DECL_WORDS)) return true
      if (!wordIn(j, MODIFIERS)) return false
      j++
    }
    return false
  }

  /** What the modifiers before the declaration at [i] say: 1 for `public` or `open`, -1 for a narrower one, 0 for none. */
  private fun access(i: Int): Int {
    var j = i - 1
    var steps = 0
    var found = 0
    while (j >= 0 && steps++ < 10) {
      if (p(j, ')') && openOf[j] == j - 2 && ident(j - 1) && ident(j - 3)) {
        // `private(set)` narrows the writing only.
        j -= 4
        continue
      }
      if (!ident(j) || escaped(j)) break
      if (p(j - 1, '@')) {
        j -= 2
        continue
      }
      val word = w(j)
      if (word == "public" || word == "open") found = 1
      else if (word == "private" || word == "fileprivate" || word == "internal") {
        if (found == 0) found = -1
      }
      else if (word !in MODIFIERS) break
      j--
    }
    return found
  }

  /** Whether `override` stands among the modifiers before the declaration at [i]. */
  private fun overrides(i: Int): Boolean {
    var j = i - 1
    var steps = 0
    while (j >= 0 && steps++ < 10 && ident(j) && !escaped(j)) {
      if (kw(j, "override")) return true
      if (!wordIn(j, MODIFIERS)) return false
      j--
    }
    return false
  }

  private fun memberExported(top: Frame, at: Int): Boolean {
    val said = access(at)
    return said > 0 || (said == 0 && top.inherit && top.exported)
  }

  private fun importDecl(i: Int) {
    var j = i + 1
    if (wordIn(j, DECL_WORDS) && ident(j + 1)) j++
    if (!ident(j)) return
    val testable = p(i - 2, '@') && kw(i - 1, "testable")
    val start = t[j].start
    imports += Import(if (testable) SWIFT_TESTABLE else null, w(j), emptyMap(), start)
    declared[j] = true
    decls += Decl(w(j), SymbolKind.IMPORT, null, start, lines.lineOf(start), null, false, headOf(start), null)
    var k = j + 1
    var steps = 0
    while (p(k, '.') && ident(k + 1) && steps++ < 8) {
      declared[k + 1] = true
      k += 2
    }
  }

  /** The brace that opens the body of the declaration whose head goes on at [from], or -1 when the statement ends before one. */
  private fun bodyAfter(from: Int): Int {
    var m = from
    var steps = 0
    while (m < n && steps++ < HEAD_MAX && !semi(m) && !closer(m)) {
      if (p(m, '{')) return m
      m = if (opener(m)) after(m) else m + 1
    }
    return -1
  }

  /** The type parameters between the `<` at [open] and its `>`: each a type of its own inside [scope], bound by what stands after its colon. Gives the index after them. */
  private fun typeParameters(open: Int, scope: IntRange): Int {
    val close = angleClose(open)
    if (close < 0) return open + 1
    var k = open + 1
    var depth = 0
    var first = true
    while (k < close) {
      if (p(k, '<')) depth++
      else if (p(k, '>')) depth--
      else if (p(k, '(') || p(k, '[')) {
        k = after(k)
        continue
      }
      else if (p(k, ',') && depth == 0) first = true
      else if (first && depth == 0 && name(k) && !(kw(k, "each") && ident(k + 1))) {
        val bound = if (p(k + 1, ':')) statedType(k + 2) else null
        // A bound written but not one named type (`A & B`): no `where` may make it one.
        if (p(k + 1, ':') && bound == null) unboundable += t[k].start
        declare(k, SymbolKind.TYPE, null, scope, bound)
        first = false
      }
      k++
    }
    return close + 1
  }

  /**
   * The bounds a `where` between [from] and [stop] puts on the type parameters declared over [scope]
   * (`where T: Store, U == V`): `T: Store` gives T the type Store where its own `<…>` gave it none.
   */
  private fun whereBounds(from: Int, stop: Int, own: Int) {
    if (own >= decls.size) return
    // A parameter bound twice (`<T: A> where T: B`, `where T: A, T: B`) has no one bound that answers: none is kept.
    val twice = HashSet<Int>()
    val bound = HashSet<Int>()
    var m = from
    while (m < stop && !kw(m, "where")) m = if (opener(m)) after(m) else m + 1
    if (m >= stop) return
    var k = m + 1
    var first = true
    var steps = 0
    while (k < stop && steps++ < HEAD_MAX) {
      if (p(k, ',')) first = true
      else if (first && name(k) && p(k + 1, ':')) {
        val named = w(k)
        var index = -1
        for (d in own until decls.size) if (decls[d].name == named && decls[d].kind == SymbolKind.TYPE) index = d
        if (index >= 0 && index !in twice) {
          val stated = statedType(k + 2)
          if (decls[index].type != null || index in bound || stated == null || decls[index].start in unboundable) {
            twice += index
            decls[index] = decls[index].copy(type = null)
          }
          else {
            bound += index
            decls[index] = decls[index].copy(type = stated)
          }
        }
        first = false
      }
      else first = false
      k = if (p(k, '<')) angleClose(k).let { if (it > k) it + 1 else k + 1 } else if (opener(k)) after(k) else k + 1
    }
  }

  private fun typeDecl(i: Int) {
    val extension = kw(i, "extension")
    val j = i + 1
    if (!ident(j) || (reserved(j) && !escaped(j))) return
    val top = stack.lastOrNull()
    var k = j + 1
    var path = w(j)
    if (extension) {
      // The type an extension extends, as written: its names stay uses.
      var parts = 1
      while (true) {
        if (p(k, '<')) {
          val close = angleClose(k)
          if (close < 0) break
          k = close + 1
        }
        if (p(k, '.') && ident(k + 1) && parts++ < 6) {
          path += "." + w(k + 1)
          k += 2
        }
        else break
      }
    }
    // A path is not let grow without end: types nested deeper than any are written share the deepest path kept.
    else if (top != null && top.kind == TYPE_BODY) path = if ((top.owner?.length ?: 0) > PATH_MAX) top.owner!! else top.owner + "." + path
    val generics = if (!extension && p(k, '<')) k else -1
    val body = bodyAfter(k)
    val bodyEnd = if (body >= 0) endOffset(body) else offsetAt(stmtEnd[minOf(n, k)])
    val public = access(i) > 0
    val local = top != null && top.kind != TYPE_BODY
    val scope = if (local && top != null) t[j].start..maxOf(t[j].start, blockEnd() ?: bodyEnd) else null
    // An extension of the file's level heads the structure where it stands, as the type it extends is written (openidea's outline has it).
    if (extension && top == null) headings += Decl(path, SymbolKind.IMPORT, null, t[j].start, lines.lineOf(t[j].start), null, false, headOf(t[j].start), "extension")
    if (!extension) {
      val owner = if (top != null && top.kind == TYPE_BODY) top.owner else null
      declare(j, if (kw(i, "protocol")) SymbolKind.INTERFACE else SymbolKind.TYPE, owner, scope, null, public)
    }
    if (generics >= 0) k = typeParameters(generics, t[j].start..maxOf(t[j].start, bodyEnd))
    if (p(k, ':')) supers(k + 1, if (body >= 0) body else n, path)
    if (body >= 0) {
      var constrained = false
      if (extension) for (m in k until minOf(body, k + HEAD_MAX)) if (kw(m, "where")) constrained = true
      braces[body] = Frame(TYPE_BODY, body, 0, 0, path, kw(i, "enum"), public, kw(i, "protocol") || (extension && public), constrained = constrained, requirement = kw(i, "protocol"))
      val from = t[body].start
      // In an extension the mark is not called `self`: a click on `self` there is for the rules, which know where the type is declared.
      decls += Decl(if (extension) SWIFT_EXTENDED else "self", SymbolKind.PARAMETER, null, t[j].start, lines.lineOf(t[j].start), from..maxOf(from, bodyEnd), false, headOf(t[j].start), path)
    }
  }

  /** What a type inherits from and conforms to, written from [from] on: each a declaration of kind IMPORT owned by it. */
  private fun supers(from: Int, stop: Int, owner: String) {
    var k = from
    var count = 0
    while (k < stop && count++ < 32) {
      val start = typeStart(k)
      val named = typeName(k)
      if (named != null) {
        val at = t[start].start
        decls += Decl(named.substringAfterLast('.'), SymbolKind.IMPORT, owner, at, lines.lineOf(at), null, false, headOf(at), named)
      }
      // Past this type to the comma or the `&` that brings the next.
      var m = maxOf(start, k)
      var steps = 0
      while (m < stop && steps++ < ANGLE_MAX && !p(m, ',') && !p(m, '&') && !kw(m, "where") && !semi(m) && !p(m, '{')) {
        m = if (p(m, '<')) angleClose(m).let { if (it >= 0) it + 1 else m + 1 } else if (opener(m)) after(m) else m + 1
      }
      if (p(m, ',') || p(m, '&')) k = m + 1 else break
    }
  }

  private fun aliasDecl(i: Int) {
    val j = i + 1
    if (!name(j)) return
    val top = stack.lastOrNull()
    var k = j + 1
    val stop = stmtEnd[minOf(n, k)]
    val within = t[j].start..maxOf(t[j].start, offsetAt(stop))
    if (p(k, '<')) k = typeParameters(k, within)
    val type = if (p(k, '=') || p(k, ':')) statedType(k + 1) else null
    when {
      top == null -> declare(j, SymbolKind.TYPE, null, null, type, access(i) > 0)
      top.kind == TYPE_BODY -> declare(j, SymbolKind.TYPE, top.owner, null, type, memberExported(top, i))
      else -> declare(j, SymbolKind.TYPE, null, t[j].start..maxOf(t[j].start, blockEnd() ?: text.length), type)
    }
  }

  /**
   * The parameters between the parenthesis at [open] and its closer: each a PARAMETER under its inner name inside
   * [scope]; their labels are written to [labels] as the declaration's.
   */
  private fun parameters(open: Int, scope: IntRange, labels: StringBuilder?) {
    val stop = end[open]
    var a = open + 1
    var count = 0
    while (a < stop) {
      var k = a
      var colon = -1
      var default = false
      var variadic = false
      while (k < stop && !p(k, ',')) {
        if (p(k, ':') && colon < 0) colon = k
        else if (p(k, '=') && colon >= 0) default = true
        else if (ps(k, "...")) variadic = true
        k = when {
          opener(k) -> after(k)
          p(k, '<') && colon >= 0 -> angleClose(k).let { if (it >= 0) it + 1 else k + 1 }
          else -> k + 1
        }
      }
      var f = a
      var steps = 0
      while (p(f, '@') && steps++ < 4) {
        f++
        if (ident(f)) f++
        if (p(f, '(') && adjacent(f)) f = after(f)
      }
      if (colon > f && ident(f)) {
        val inner = if (ident(f + 1) && f + 1 < colon) f + 1 else f
        declared[f] = true
        declared[inner] = true
        add(w(inner), t[inner].start, inner, SymbolKind.PARAMETER, null, scope, statedType(colon + 1))
        if (count++ < ARGS_MAX) labels?.append(w(f))?.append(if (variadic) '*' else if (default) '=' else ':')?.append(' ')
      }
      else if (k > a && count++ < ARGS_MAX) labels?.append("_: ")
      a = k + 1
    }
  }

  /** A function, an initialiser or a subscript whose word stands at [i] and whose name at [nameAt] (its own word for the last two). */
  private fun funcDecl(i: Int, nameAt: Int) {
    val top = stack.lastOrNull()
    var named = nameAt
    var k = nameAt + 1
    if (nameAt != i && !ident(nameAt)) {
      // An operator: its parameters are read, the name is none that is clicked.
      named = -1
      k = nameAt
      var steps = 0
      while (k < n && steps++ < 4 && !p(k, '(') && !p(k, '<') && !semi(k) && !opener(k)) k++
    }
    if (nameAt == i && (p(k, '?') || p(k, '!'))) k++
    val generics = if (p(k, '<')) k else -1
    if (generics >= 0) {
      val close = angleClose(k)
      if (close < 0) return
      k = close + 1
    }
    if (!p(k, '(')) {
      if (named >= 0 && named != i) declared[named] = true
      return
    }
    val params = k
    k = after(k)
    var result: String? = null
    var m = k
    var steps = 0
    var body = -1
    while (m < n && steps++ < HEAD_MAX && !semi(m) && !closer(m)) {
      if (p(m, '{')) {
        body = m
        break
      }
      if (ps(m, "->") && result == null) result = statedType(m + 1)
      m = if (opener(m)) after(m) else m + 1
    }
    val start = t[i].start
    val scopeEnd = if (body >= 0) endOffset(body) else if (m in 1..n) t[m - 1].end else text.length
    val scope = start..maxOf(start, scopeEnd)
    if (generics >= 0) {
      val own = decls.size
      typeParameters(generics, scope)
      whereBounds(k, if (body >= 0) body else m, own)
    }
    val labels = StringBuilder()
    parameters(params, scope, labels)
    val said = labels.toString().trimEnd()
    if (named >= 0) {
      when {
        top == null -> declare(named, SymbolKind.FUNCTION, null, null, result, access(i) > 0, said)
        top.kind == TYPE_BODY -> declare(named, SymbolKind.METHOD, top.owner, null, if (named == i && kw(i, "init")) top.owner else result, memberExported(top, i), said, i)
        else -> declare(named, SymbolKind.FUNCTION, null, start..maxOf(start, blockEnd() ?: scopeEnd), result, false, said)
      }
    }
    if (body >= 0) braces[body] = Frame(BLOCK, body, 0, 0)
  }

  /** Where the names of the block that is being walked cease to be seen; of a switch, where the case that is being walked ends. Null at the file's level. */
  private fun blockEnd(): Int? = blocks.lastOrNull()?.let { if (it.kind == SWITCH && it.caseEnd >= 0) it.caseEnd else it.scopeEnd }

  private fun localScope(from: Int): IntRange {
    val last = blockEnd() ?: text.length
    val first = minOf(from, last)
    return first..maxOf(first, last)
  }

  /** `let` or `var` at [i] as a statement: the file's, a type's or a block's names, by where it stands. */
  private fun valueDecl(i: Int) {
    val top = stack.lastOrNull()
    if (top != null && top.kind == GROUP) return
    val constant = kw(i, "let")
    val whole = offsetAt(stmtEnd[minOf(n, i + 1)])
    var j = i + 1
    var count = 0
    while (count++ < 64) {
      var nameAt = -1
      var tuple = -1
      if (p(j, '(')) {
        tuple = j
        j = after(j)
      }
      else if (name(j)) {
        nameAt = j
        j++
      }
      else return
      var type: String? = null
      val stated = p(j, ':')
      if (stated) {
        type = statedType(j + 1)
        j = typeEnd(j + 1)
      }
      if (p(j, '=')) {
        // A type that is stated and not read (a composition, a function's) is not replaced by what the value is made by.
        if (type == null && nameAt >= 0 && !stated) type = valueType(j + 1)
        // Past the value, to the comma that brings the next name.
        var m = j + 1
        var steps = 0
        while (m < n && !semi(m) && !closer(m) && !p(m, ',') && steps++ < HEAD_MAX) {
          m = when {
            opener(m) -> after(m)
            // The commas of a generic type's arguments do not end the value.
            p(m, '<') && adjacent(m) && ident(m - 1) -> genericEnd(m).let { if (it > m) it + 1 else m + 1 }
            else -> m + 1
          }
        }
        j = m
      }
      else if (p(j, '{')) {
        // What it is worked out by, or what watches it.
        braces[j] = Frame(BLOCK, j, 0, 0)
      }
      // Seen from where its own value ends: the next name of the same statement may be given it.
      val seenFrom = if (p(j, ',')) t[j].start else whole
      if (nameAt >= 0) one(nameAt, top, constant, type, i, seenFrom)
      if (tuple >= 0) {
        // A tuple taken apart: each name in it.
        val stop = minOf(n, end[tuple], tuple + 1 + ANGLE_MAX)
        for (k in tuple + 1 until stop) {
          if (name(k) && !p(k + 1, ':') && !p(k - 1, '.') && !p(k - 1, ':')) one(k, top, constant, null, i, seenFrom)
        }
      }
      if (p(j, ',') && (name(j + 1) || p(j + 1, '('))) j++ else return
    }
  }

  private fun one(at: Int, top: Frame?, constant: Boolean, type: String?, word: Int, seenFrom: Int) {
    when {
      top == null -> declare(at, if (constant) SymbolKind.CONSTANT else SymbolKind.VARIABLE, null, null, type, access(word) > 0)
      top.kind == TYPE_BODY -> declare(at, SymbolKind.FIELD, top.owner, null, type, memberExported(top, word), null, word)
      else -> declare(at, SymbolKind.VARIABLE, null, localScope(seenFrom), type)
    }
  }

  /** The name at [k] bound by a pattern or a condition, seen in [scope]; and in [also], where what it is seen in has a gap (a `guard`'s else). */
  private fun bind(k: Int, scope: IntRange, type: String? = null, also: IntRange? = null) {
    declared[k] = true
    if (w(k) == "self") return
    if (also != null) add(w(k), t[k].start, k, SymbolKind.VARIABLE, null, also, type)
    add(w(k), t[k].start, k, SymbolKind.VARIABLE, null, scope, type)
  }

  /**
   * The names a pattern between [from] and [to] binds, each seen in [scope]: the name after a `let` or `var`, or,
   * once one of them stands before the whole pattern ([all]), every plain name in it.
   */
  private fun pattern(from: Int, to: Int, all: Boolean, scope: IntRange, also: IntRange? = null) {
    var every = all
    var k = from
    val stop = minOf(to, n, from + HEAD_MAX)
    while (k < stop) {
      if (kw(k, "let") || kw(k, "var")) {
        handled[k] = true
        if (name(k + 1) && !p(k + 2, '.') && !(p(k + 2, '(') && adjacent(k + 2))) {
          bind(k + 1, scope, null, also)
          k += 2
        }
        else {
          every = true
          k++
        }
        continue
      }
      if (kw(k, "as") || kw(k, "is")) {
        // A type follows: its names are not bound.
        k++
        if (p(k, '?') || p(k, '!')) k++
        var steps = 0
        while (k < stop && steps++ < ANGLE_MAX && (ident(k) || p(k, '.') || p(k, '<') || p(k, '>') || p(k, '?') || p(k, '[') || p(k, ']') || p(k, ':'))) k++
        continue
      }
      if (every && name(k) && !p(k - 1, '.') && !p(k + 1, '.') && !p(k + 1, ':') && !(p(k + 1, '(') && adjacent(k + 1))) bind(k, scope, null, also)
      k++
    }
  }

  private fun scopeBetween(from: Int, to: Int): IntRange {
    val first = minOf(from, to)
    return first..maxOf(first, to)
  }

  /** The head of an `if`, a `guard` or a `while` at [i]: what its conditions bind is seen from the end of each condition to the end of the body (after a `guard`, of the block around it). */
  private fun conditions(i: Int) {
    val guard = kw(i, "guard")
    var m = i + 1
    var steps = 0
    var stop = -1
    while (m < n && steps++ < HEAD_MAX && !semi(m) && !closer(m)) {
      if (p(m, '{') || (guard && kw(m, "else"))) {
        stop = m
        break
      }
      m = if (p(m, '(') || p(m, '[')) after(m) else m + 1
    }
    if (stop < 0) return
    val body = if (!guard) stop else if (p(stop + 1, '{')) stop + 1 else -1
    val scopeEnd = if (guard) blockEnd() ?: text.length else endOffset(body)
    var a = i + 1
    while (a < stop) {
      var b = a
      var equals = -1
      while (b < stop && !p(b, ',')) {
        if (p(b, '=') && equals < 0) equals = b
        b = if (opener(b)) after(b) else b + 1
      }
      b = minOf(b, stop)
      // After a guard the name is seen once the statement is over, and before that in the conditions that follow its own: not in the else.
      val scope = if (guard) scopeBetween(if (body >= 0) endOffset(body) else t[stop].start, scopeEnd) else scopeBetween(t[b].start, scopeEnd)
      val also = if (guard && b < stop) scopeBetween(t[b].start, t[stop].start - 1) else null
      if (kw(a, "let") || kw(a, "var")) {
        handled[a] = true
        if (name(a + 1)) {
          val type = when {
            p(a + 2, ':') -> statedType(a + 3)
            // What is bound is the value unwrapped.
            p(a + 2, '=') -> valueType(a + 3, b)?.let { if (it.startsWith("=")) "$it!" else it.removeSuffix("?") }
            // `if let x {`: what the name meant before.
            else -> "=" + w(a + 1) + "!"
          }
          bind(a + 1, scope, type, also)
        }
        else if (p(a + 1, '(')) pattern(a + 1, if (equals > 0) equals else b, true, scope, also)
      }
      else if (kw(a, "case")) {
        handled[a] = true
        if (equals > 0) {
          pattern(a + 1, equals, false, scope, also)
          val dotted = if (p(a + 1, '.')) a + 2 else if ((kw(a + 1, "let") || kw(a + 1, "var")) && p(a + 2, '.')) a + 3 else -1
          if (dotted >= 0 && ident(dotted)) chainFrom(equals + 1)?.let { (chain, e) -> if (e == b) implicitOf[dotted] = chain }
        }
      }
      a = b + 1
    }
  }

  private fun forHead(i: Int) {
    var m = i + 1
    var steps = 0
    var inAt = -1
    while (m < n && steps++ < HEAD_MAX && !semi(m) && !p(m, '{') && !closer(m)) {
      if (kw(m, "in")) {
        inAt = m
        break
      }
      m = if (opener(m)) after(m) else m + 1
    }
    if (inAt < 0) return
    var body = -1
    var where = -1
    m = inAt + 1
    steps = 0
    while (m < n && steps++ < HEAD_MAX && !semi(m) && !closer(m)) {
      if (p(m, '{')) {
        body = m
        break
      }
      if (kw(m, "where") && where < 0) where = m
      m = if (p(m, '(') || p(m, '[')) after(m) else m + 1
    }
    if (body < 0) return
    val scope = scopeBetween(t[if (where >= 0) where else body].start, endOffset(body))
    when {
      kw(i + 1, "case") -> pattern(i + 2, inAt, false, scope)
      name(i + 1) && (inAt == i + 2 || p(i + 2, ':')) -> bind(i + 1, scope, if (p(i + 2, ':')) statedType(i + 3) else forElement(inAt + 1, if (where >= 0) where else body))
      else -> pattern(i + 1, inAt, true, scope)
    }
  }

  /** What a `for` over a chain of plain names that ends at [stop] gives each name: `in:` and the chain, for the rules to follow; null for any other sequence. */
  private fun forElement(from: Int, stop: Int): String? {
    val (chain, e) = chainFrom(from) ?: return null
    if (e != stop || '(' in chain || '?' in chain || '!' in chain) return null
    return SWIFT_ELEMENT + chain
  }

  private fun switchHead(i: Int) {
    val body = bodyAfter(i + 1)
    if (body < 0) return
    val subject = chainFrom(i + 1)?.takeIf { it.second == body }?.first
    braces[body] = Frame(SWITCH, body, 0, 0, subject = subject)
  }

  /** Where the case of the switch [top] whose statements start at [from] ends: before the next case of that switch, or with the switch. */
  private fun caseEnd(top: Frame, from: Int): Int {
    var e = from
    while (e < top.close && e < n) {
      if ((kw(e, "case") || kw(e, "default")) && (semi(e - 1) || p(e - 1, ':') || p(e - 1, '}') || kw(e - 1, "unknown"))) break
      e = if (opener(e)) after(e) else e + 1
    }
    return minOf(top.scopeEnd, maxOf(0, offsetAt(minOf(e, top.close)) - 1))
  }

  private fun caseAt(i: Int) {
    val top = stack.lastOrNull() ?: return
    if (top.kind == SWITCH) {
      var colon = -1
      var where = -1
      var m = i + 1
      var steps = 0
      while (m < top.close && steps++ < HEAD_MAX) {
        if (p(m, ':')) {
          colon = m
          break
        }
        if (kw(m, "where") && where < 0) where = m
        m = if (opener(m)) after(m) else m + 1
      }
      if (colon < 0) return
      val last = caseEnd(top, colon + 1)
      top.caseEnd = last
      val scope = scopeBetween(t[if (where >= 0) where else colon].start, last)
      val stop = if (where >= 0) where else colon
      var a = i + 1
      while (a < stop) {
        var b = a
        while (b < stop && !p(b, ',')) b = if (opener(b)) after(b) else b + 1
        b = minOf(b, stop)
        pattern(a, b, false, scope)
        val dotted = if (p(a, '.')) a + 1 else if ((kw(a, "let") || kw(a, "var")) && p(a + 1, '.')) a + 2 else -1
        if (dotted >= 0 && ident(dotted) && top.subject != null) implicitOf[dotted] = top.subject
        a = b + 1
      }
    }
    else if (top.kind == TYPE_BODY && top.enum) {
      var j = i + 1
      var count = 0
      while (ident(j) && !kw(j, "case") && count++ < 2_000) {
        declared[j] = true
        val values = p(j + 1, '(') && adjacent(j + 1)
        if (values) {
          // The labels of what a case carries are no names.
          val stop = minOf(n, end[j + 1], j + 2 + ANGLE_MAX)
          for (k in j + 2 until stop) if (ident(k) && p(k + 1, ':') && (p(k - 1, '(') || p(k - 1, ','))) declared[k] = true
        }
        add(w(j), t[j].start, j, SymbolKind.CONSTANT, top.owner, null, top.owner, top.exported)
        // The value of a case is short: a line of cases that never ends is not gone through once for each of them.
        var m = j + 1
        var steps = 0
        while (m < top.close && steps++ < CASE_VALUE_MAX && !semi(m) && !p(m, ',') && !closer(m)) m = if (opener(m)) after(m) else m + 1
        if (p(m, ',')) j = m + 1 else break
      }
    }
  }

  private fun catchAt(i: Int) {
    val body = bodyAfter(i + 1)
    if (body < 0) return
    var from = body
    for (m in i + 1 until minOf(body, i + 1 + HEAD_MAX)) if (kw(m, "where")) {
      from = m
      break
    }
    val scope = scopeBetween(t[from].start, endOffset(body))
    if (body == i + 1 || kw(i + 1, "where")) {
      // A catch that names nothing binds `error`.
      val at = t[i].start
      decls += Decl("error", SymbolKind.VARIABLE, null, at, lines.lineOf(at), scope, false, headOf(at), null)
    }
    else pattern(i + 1, body, false, scope)
  }

  /** `get`, `set`, `willSet`, `didSet` where they open a part of a property: no names, and the value they are handed is a name of their own. */
  private fun accessor(i: Int) {
    val top = stack.lastOrNull()
    if (top == null || top.kind == GROUP) return
    val starts = p(i - 1, '{') || p(i - 1, '}') || semi(i - 1) || wordIn(i - 1, ACCESSORS) || wordIn(i - 1, MODIFIERS) || kw(i - 1, "async") || kw(i - 1, "throws")
    if (!starts) return
    val named = p(i + 1, '(') && name(i + 2) && p(i + 3, ')') && p(i + 4, '{')
    val body = if (named) i + 4 else if (p(i + 1, '{')) i + 1 else -1
    val bare = p(i + 1, '}') || wordIn(i + 1, ACCESSORS) || kw(i + 1, "async") || kw(i + 1, "throws") || (semi(i + 1) && (p(i + 2, '}') || wordIn(i + 2, ACCESSORS)))
    if (body < 0 && !bare) return
    declared[i] = true
    if (body < 0) return
    val scope = scopeBetween(t[body].start, endOffset(body))
    if (named) {
      declared[i + 2] = true
      add(w(i + 2), t[i + 2].start, i + 2, SymbolKind.PARAMETER, null, scope, null)
    }
    else {
      val implied = when (w(i)) {
        "set", "willSet" -> "newValue"
        "didSet" -> "oldValue"
        else -> return
      }
      val at = t[i].start
      decls += Decl(implied, SymbolKind.PARAMETER, null, at, lines.lineOf(at), scope, false, headOf(at), null)
    }
  }

  /** A brace no declaration and no statement's head has claimed: where an `in` follows its first names it is a closure, and they are its parameters. */
  private fun closure(open: Int) {
    var k = open + 1
    var steps = 0
    while (p(k, '@') && steps++ < 4) {
      k++
      if (ident(k)) k++
      if (p(k, '(') && adjacent(k)) k = after(k)
    }
    val captures = if (p(k, '[') && closed[k]) k else -1
    if (captures >= 0) k = after(k)
    val params = k
    var listed = -1
    if (p(k, '(')) {
      if (!closed[k]) return
      listed = k
      k = after(k)
    }
    else {
      var count = 0
      while ((name(k) || kw(k, "_")) && count++ < ARGS_MAX) {
        k++
        if (p(k, ',')) k++ else break
      }
    }
    // Only what a closure's head may hold stands between its names and `in`: so the `in` of a loop inside a block is not taken for it.
    if (kw(k, "async")) k++
    if (kw(k, "throws")) k++
    if (ps(k, "->")) {
      k++
      steps = 0
      while (k < n && steps++ < 32 && !kw(k, "in")) {
        if (semi(k) || closer(k) || p(k, '{') || p(k, '=')) return
        k = if (opener(k)) after(k) else k + 1
      }
    }
    if (!kw(k, "in")) return
    val scope = scopeBetween(t[k].end, endOffset(open))
    if (captures >= 0) {
      var c = captures + 1
      val stop = end[captures]
      while (c < stop) {
        var at = c
        if (kw(at, "weak") || kw(at, "unowned")) {
          declared[at] = true
          at++
          if (p(at, '(') && closed[at] && end[at] - at == 2) {
            declared[at + 1] = true
            at = after(at)
          }
        }
        // A name given a value of its own is the closure's; a bare one is the name around it, taken in.
        if (name(at) && p(at + 1, '=')) bind(at, scope, valueType(at + 2))
        while (c < stop && !p(c, ',')) c = if (opener(c)) after(c) else c + 1
        c++
      }
    }
    if (listed >= 0) {
      var a = listed + 1
      val stop = end[listed]
      while (a < stop) {
        var b = a
        while (b < stop && !p(b, ',')) b = if (opener(b)) after(b) else b + 1
        val at = if (ident(a + 1) && p(a + 2, ':')) a + 1 else a
        if (ident(at) && (b == at + 1 || p(at + 1, ':'))) {
          declared[a] = true
          declared[at] = true
          if (name(at)) add(w(at), t[at].start, at, SymbolKind.PARAMETER, null, scope, if (p(at + 1, ':')) statedType(at + 2) else null)
        }
        a = b + 1
      }
    }
    else {
      var a = params
      while (a < k && ident(a)) {
        declared[a] = true
        if (name(a)) add(w(a), t[a].start, a, SymbolKind.PARAMETER, null, scope, null)
        a += 2
      }
    }
  }

  // ---- uses

  /** The labels the call at the parenthesis [open] is written with, a blank between them; null when they cannot be told. */
  private fun callLabels(open: Int): String? {
    if (!closed[open]) return null
    val stop = end[open]
    val out = StringBuilder()
    var a = open + 1
    var count = 0
    while (a < stop) {
      if (count++ >= ARGS_MAX) return null
      if (out.isNotEmpty()) out.append(' ')
      out.append(if (ident(a) && p(a + 1, ':')) w(a) else "_")
      var b = a
      while (b < stop && !p(b, ',')) {
        if (p(b, '<') && adjacent(b) && ident(b - 1)) {
          // The commas between the arguments of a generic type part no arguments of the call; where it may as well be two comparisons, the arguments are not counted.
          val close = angleClose(b)
          if (close in (b + 1) until stop) {
            if (genericEnd(b) < 0) return null
            b = close + 1
            continue
          }
        }
        // With something between the name and the `<` (a blank, a comment) it is a comparison far more often, yet it may hold a type's arguments: not counted either.
        if (p(b, '<') && !adjacent(b) && ident(b - 1) && angleClose(b) in (b + 1) until stop && commaBetween(b, angleClose(b))) return null
        b = if (opener(b)) after(b) else b + 1
      }
      a = b + 1
    }
    if (p(stop + 1, '{')) out.append(if (out.isEmpty()) "+" else " +")
    return out.toString()
  }

  /** Whether a comma stands between the tokens [from] and [to], in no bracket of its own. */
  private fun commaBetween(from: Int, to: Int): Boolean {
    var k = from + 1
    while (k < to) {
      if (p(k, ',')) return true
      k = if (opener(k)) after(k) else k + 1
    }
    return false
  }

  /** The `>` that closes the `<` at [open] where the two hold the arguments of a generic type that is then called, named into or passed on; -1 where they may be two comparisons. */
  private fun genericEnd(open: Int): Int {
    val close = angleClose(open)
    return if (close >= 0 && (p(close + 1, '(') || p(close + 1, '.') || p(close + 1, ',') || p(close + 1, ')'))) close else -1
  }

  private fun labelsAfter(i: Int): String? = if (p(i + 1, '(') && adjacent(i + 1)) callLabels(i + 1) else null

  private fun uses(): List<Use> {
    // The local names by where they begin to be seen, and those now seen by where they cease to be.
    val locals = decls.filter { it.scope != null }.sortedBy { it.scope!!.first }
    var next = 0
    val live = java.util.PriorityQueue<Decl>(16) { a, b -> a.scope!!.last.compareTo(b.scope!!.last) }
    val seen = HashMap<String, Int>()
    fun local(name: String, at: Int): Boolean {
      while (next < locals.size && locals[next].scope!!.first <= at) {
        val decl = locals[next++]
        live.add(decl)
        seen[decl.name] = (seen[decl.name] ?: 0) + 1
      }
      while (live.isNotEmpty() && live.peek().scope!!.last < at) {
        val gone = live.poll()
        seen[gone.name] = (seen[gone.name] ?: 1) - 1
      }
      return (seen[name] ?: 0) > 0
    }

    val out = ArrayList<Use>()
    for (i in 0 until n) {
      val tok = t[i]
      if (tok.kind != TokKind.IDENT || declared[i]) continue
      val name = w(i)
      val start = tok.start
      if (p(i - 1, '.')) {
        if (!escaped(i) && (name == "self" || name == "Type" || name == "Protocol")) continue
        val hangs = !valueEnds(i - 2)
        val qualifier = if (!hangs) chainEndingAt(i - 2)
        else implicitOf[i]?.let { ".$it" } ?: run {
          // Given to something it is a case of what that is; compared with something it most often is (`.?`: an operator may compare two types).
          val before = i - 2
          if (p(before, '=')) chainEndingAt(before - 1)?.let { ".$it" }
          else if (ps(before, "==") || ps(before, "!=")) chainEndingAt(before - 1)?.let { ".?$it" }
          else null
        }
        out += Use(name, start, qualifier, true, null, labelsAfter(i))
        continue
      }
      if (reserved(i) && !escaped(i)) {
        if (name == "self" || name == "Self" || name == "super") out += Use(name, start, null, false)
        continue
      }
      if (kw(i - 1, "break") || kw(i - 1, "continue")) continue
      // A closure's nameless parameters (`$0`) and a wrapper's own value (`$items`) are declared nowhere.
      out += if (name[0] == '$' || local(name, start) || !inType[i]) Use(name, start, null, false, null, labelsAfter(i))
      else Use(name, start, SWIFT_IMPLICIT, true, null, labelsAfter(i))
    }
    return out
  }
}
