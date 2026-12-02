package j3.code.ts

import j3.code.Decl
import j3.code.FileSymbols
import j3.code.Import
import j3.code.Lang
import j3.code.LanguageParser
import j3.code.Lines
import j3.code.MARKUP_USE
import j3.code.SymbolKind
import j3.code.Tok
import j3.code.TokKind
import j3.code.Use
import j3.code.css.codeClose
import j3.code.css.expressionClasses
import j3.code.css.markupWords
import j3.code.langOf

/**
 * The declarations, uses and imports of one TypeScript or JavaScript file (JSX and TSX among them), by a tolerant
 * parser of j3's own (ruling 2): it follows the tokens and their brackets, never fails on a file that is
 * half-written, and takes time in proportion to the text. It knows no types beyond the names a file states.
 *
 * How the languages are laid into the shapes all languages share:
 * - What an `import` or a `require` brings is no declaration but an [Import]: its names map the local name to the
 *   imported one (`default` for the default export). `import * as ns` and `const ns = require(…)` have the alias
 *   and an IMPORT declaration of that name. What a file exports beyond its declarations is an [Import] of alias
 *   `export` (exported name to local name, with a target when it is re-exported from there; `*` is the whole
 *   module) or `export*`. A default export that has no name is a declaration called `default`.
 * - Every class body has a PARAMETER `this` over it, placed at the class's name, its type the class. A variable
 *   declared with an object literal has the type `{}`: its members are declared under its own name, and each method
 *   written short in it has such a `this` over its body. A function of the `function` keyword, and a method of an
 *   object that has no name, have a `this` of no type where another would reach in.
 * - What a class extends and implements are declarations of kind IMPORT owned by it. A name declared in a
 *   namespace is declared twice: as a member of the namespace, and as a local of its body.
 * - A member (`a.b`) has before it the chain as written, a step that is a call ending in `()`; `new K().m` has
 *   `new K`, `require('./x').y` has `require(./x)`, a name inside an import's braces `import(./x)`.
 * - An attribute of a JSX component is a member with nothing before it. The name of a tag in small letters is no use.
 */
object TsParser : LanguageParser {
  override fun parse(text: String, fileName: String): FileSymbols = try {
    tsParse(text, fileName)
  }
  catch (_: RuntimeException) {
    // No input is known to get here; if one does, the file is given as broken rather than the click as failed.
    FileSymbols(langOf(fileName) ?: Lang.TS, null, emptyList(), emptyList(), emptyList(), true)
  }
}

internal fun tsParse(text: String, fileName: String): FileSymbols {
  val lang = if (langOf(fileName) == Lang.JS) Lang.JS else Lang.TS
  // A JavaScript file may hold JSX whatever its name; in TypeScript only a .tsx does, where `<T>x` would be a cast.
  val jsx = lang == Lang.JS || fileName.endsWith(".tsx")
  return TsFile(text, lang, jsx).parse()
}

/** The alias of the [Import] that says what a file exports, and of the one that passes on all of another module. */
/** How far a JSX attribute's expression is read for the class names it writes. */
private const val EXPRESSION_MAX = 10_000

internal const val TS_EXPORT = "export"
internal const val TS_EXPORT_ALL = "export*"

/** The type of a variable declared with an object literal: its members are declared under the variable's own name. */
internal const val TS_OBJECT = "{}"
internal const val TS_DEFAULT = "default"

/**
 * [Use.labels] of a module's specifier as written (`from './x'`, `import './x'`, `import('./x')`): the click opens the
 * file it names, at line 1. [TS_REQUIRED_PATH] is a `require('./x')`'s, which a package's `exports` may map apart.
 */
internal const val TS_MODULE_PATH = "module-path"
internal const val TS_REQUIRED_PATH = "required-path"

private val RESERVED = setOf(
  "break", "case", "catch", "class", "const", "continue", "debugger", "default", "delete", "do", "else", "enum", "export", "extends", "false", "finally", "for",
  "function", "if", "import", "in", "instanceof", "new", "null", "return", "super", "switch", "this", "throw", "true", "try", "typeof", "var", "void", "while",
  "with", "yield", "let", "await", "undefined",
)

/** Words that are names unless a name follows them. */
private val CONTEXTUAL = setOf(
  "type", "interface", "namespace", "module", "declare", "abstract", "readonly", "public", "private", "protected", "override", "get", "set", "async", "as",
  "satisfies", "is", "keyof", "infer", "of", "from", "implements", "accessor", "asserts", "unique", "global", "out", "static",
)
private val PRIMITIVES = setOf("string", "number", "boolean", "any", "unknown", "never", "object", "symbol", "bigint")
private val MEMBER_WORDS = setOf("public", "private", "protected", "static", "readonly", "abstract", "override", "declare", "async", "accessor", "get", "set")
private val PARAMETER_WORDS = setOf("public", "private", "protected", "readonly", "override")
private val OBJECT_BEFORE = setOf("return", "typeof", "default", "yield", "await", "throw", "case", "in", "of", "as", "satisfies", "new", "void", "delete")

/** Words a statement starts with and no value goes on with: where one stands after a value, the value has ended, whatever the line. */
private val STATEMENT_WORDS = setOf(
  "const", "let", "var", "function", "class", "import", "export", "return", "if", "for", "while", "do", "switch", "try", "throw", "break", "continue", "interface", "enum",
)

/** Words that stand before parentheses and a block in a statement. */
private val STATEMENT_HEADS = setOf("if", "for", "while", "switch", "catch", "with", "function")

private const val GROUP = 0
private const val BLOCK = 1
private const val FUNC = 2
private const val OBJECT = 3
private const val CLASS = 4
private const val IFACE = 5
private const val ENUM = 6
private const val NAMESPACE = 7
private const val AMBIENT = 8
private const val CHAIN_MAX = 8
private const val ANGLE_MAX = 64
private const val LIST_MAX = 1_000
private const val TYPE_MAX = 400
private const val PATTERN_MAX = 500

/** What a handler knows of a brace before the walk reaches it. */
private class Brace(val kind: Int, val owner: String? = null, val scopeEnd: Int = 0, val cjs: Boolean = false, val noThis: Boolean = false, val ownerStart: Int = 0)

/** One open bracket while walking. */
private class Frame(val kind: Int, val open: Int, val close: Int, val owner: String?, val scopeEnd: Int) {
  /** For a class or interface body: where its next member starts. */
  var next = open + 1
  var members: HashSet<String>? = null
  var signatures: HashSet<String>? = null
  var cjs = false
  var forHeader = false
  var ownsThis = false
  var noThis = false
  var ownerStart = 0
}

private class TsFile(private val text: String, private val lang: Lang, jsx: Boolean) {
  private val lexed = tsLex(text, jsx)
  private val m: ByteArray
  private val t: List<Tok>

  init {
    val tokens = ArrayList<Tok>(lexed.tokens.size)
    val marks = ByteArray(lexed.tokens.size)
    for ((index, tok) in lexed.tokens.withIndex()) {
      if (tok.kind == TokKind.COMMENT || tok.kind == TokKind.TEXT) continue
      marks[tokens.size] = lexed.marks[index]
      tokens += tok
    }
    t = tokens
    m = marks
  }

  private val n = t.size
  private val end = IntArray(n) { -1 }
  private val closed = BooleanArray(n)
  private val openOf = IntArray(n) { -1 }

  /** For every token: the index of the end of statement or closing bracket that follows it at its own depth, or [n]. */
  private val stmtEnd = IntArray(n + 1)

  /** For a token a scan for the end of an expression has passed at its own depth: where that expression ends. No stretch is scanned twice. */
  private val scanned = IntArray(n) { -1 }
  private var broken = lexed.open
  private val lines = Lines(text)
  private val decls = ArrayList<Decl>()
  private val imports = ArrayList<Import>()
  private val declared = BooleanArray(n)
  private val consumed = BooleanArray(n)

  /** The `=>` of arrow functions whose parameters stand in parentheses: the name before such an arrow is the type of its result, no parameter. */
  private val afterParens = BooleanArray(n)
  private val overrides = HashMap<Int, Use>()
  private val braces = HashMap<Int, Brace>()
  private val forHeaders = HashSet<Int>()
  private val classNames = HashMap<Int, Pair<String, Int>>()
  private val defaultAt = HashMap<Int, Int>()
  private val exportedNames = HashSet<String>()
  private val declaredNames = HashSet<String>()

  /** A `let` or `var` whose type was read off its value: by name, the index of its declaration. A later value takes the type away. */
  private val inferred = HashMap<String, ArrayList<Int>>()

  private fun p(i: Int, c: Char): Boolean = i in 0 until n && t[i].kind == TokKind.PUNCT && t[i].end - t[i].start == 1 && text[t[i].start] == c && m[i] != MARK_IN_TAG
  private fun ps(i: Int, s: String): Boolean = i in 0 until n && t[i].kind == TokKind.PUNCT && t[i].end - t[i].start == s.length && text.startsWith(s, t[i].start)
  private fun w(i: Int): String = text.substring(t[i].start, t[i].end)
  private fun ident(i: Int): Boolean = i in 0 until n && t[i].kind == TokKind.IDENT && m[i].toInt() == 0
  private fun kw(i: Int, s: String): Boolean = ident(i) && t[i].end - t[i].start == s.length && text.startsWith(s, t[i].start)
  private fun reserved(i: Int): Boolean = t[i].end - t[i].start <= 10 && w(i) in RESERVED

  /** A name that can be declared: no reserved word. */
  private fun name(i: Int): Boolean = ident(i) && !reserved(i)
  private fun semi(i: Int): Boolean = i >= n || t[i].kind == TokKind.SEMI
  private fun string(i: Int): Boolean = i in 0 until n && t[i].kind == TokKind.STRING
  private fun dot(i: Int): Boolean = p(i, '.') || ps(i, "?.")
  private fun opener(i: Int): Boolean = i in 0 until n && t[i].kind == TokKind.PUNCT && (text[t[i].start] == '(' || text[t[i].start] == '[' || text[t[i].start] == '{' || ps(i, "\${")) && t[i].end - t[i].start <= 2 && m[i] != MARK_IN_TAG
  private fun closer(i: Int): Boolean = i in 0 until n && t[i].kind == TokKind.PUNCT && t[i].end - t[i].start == 1 && (text[t[i].start] == ')' || text[t[i].start] == ']' || text[t[i].start] == '}') && m[i] != MARK_IN_TAG
  private fun spec(i: Int): String = text.substring(minOf(t[i].end, t[i].start + 1), maxOf(t[i].start + 1, t[i].end - 1))

  private fun after(i: Int): Int = if (closed[i]) end[i] + 1 else maxOf(end[i], i + 1)

  private fun endOffset(i: Int): Int = when {
    closed[i] -> t[end[i]].end
    end[i] in 0 until n -> t[end[i]].start
    else -> text.length
  }

  private fun offsetAt(i: Int): Int = if (i in 0 until n) t[i].start else text.length

  /** The offset at which what ends before the token [i] ends. */
  private fun endBefore(i: Int): Int = if (i in 1..n) t[i - 1].end else if (i <= 0) 0 else text.length

  fun parse(): FileSymbols {
    match()
    walk()
    val found = if (exportedNames.isEmpty()) decls else decls.map { if (it.scope == null && it.owner == null && !it.exported && it.name in exportedNames) it.copy(exported = true) else it }
    return FileSymbols(lang, null, found, uses(), imports, broken)
  }

  /** Pairs the brackets. A closer that fits no open bracket is passed over; a bracket left open ends at the end of the text. */
  private fun match() {
    val stack = IntArray(n)
    var top = 0
    val counts = IntArray(3)
    fun slot(c: Char): Int = when (c) { '(', ')' -> 0; '[', ']' -> 1; else -> 2 }
    for (i in 0 until n) {
      if (opener(i)) {
        stack[top++] = i
        counts[slot(text[t[i].start])]++
      }
      else if (closer(i)) {
        val want = slot(text[t[i].start])
        if (top > 0 && slot(text[t[stack[top - 1]].start]) == want) {
          val o = stack[--top]
          end[o] = i
          closed[o] = true
          openOf[i] = o
          counts[want]--
        }
        else {
          broken = true
          if (counts[want] > 0) {
            while (top > 0 && slot(text[t[stack[top - 1]].start]) != want) {
              val cut = stack[--top]
              end[cut] = i
              counts[slot(text[t[cut].start])]--
            }
            val o = stack[--top]
            end[o] = i
            closed[o] = true
            openOf[i] = o
            counts[want]--
          }
        }
      }
    }
    if (top > 0) broken = true
    while (top > 0) end[stack[--top]] = n
    stmtEnd[n] = n
    for (i in n - 1 downTo 0) stmtEnd[i] = if (semi(i) || closer(i)) i else if (opener(i)) stmtEnd[minOf(n, after(i))] else stmtEnd[i + 1]
  }

  // ---- scans that stay inside a bound, or are done once for a stretch of tokens

  /** The index after the `>` that closes the `<` at [open], within a bound; -1 when it is not found there. */
  private fun angleClose(open: Int): Int {
    var depth = 0
    var k = open
    var steps = 0
    while (k < n && steps++ < ANGLE_MAX) {
      if (p(k, '<')) depth++
      else if (p(k, '>')) {
        if (--depth == 0) return k + 1
      }
      else if (semi(k) || closer(k)) return -1
      k = if (opener(k)) after(k) else k + 1
    }
    return -1
  }

  /** As [angleClose] for the type arguments of a call (`f<A, B>(x)`): the `>` must be followed by `(`, and nothing between is an operator. Gives the index of the `>`, or -1. */
  private fun typeArguments(open: Int): Int {
    if (!(ident(open - 1) || p(open - 1, ')'))) return -1
    var depth = 0
    var k = open
    var steps = 0
    while (k < n && steps++ < ANGLE_MAX) {
      val tok = t[k]
      if (p(k, '<')) depth++
      else if (p(k, '>')) {
        if (--depth == 0) return if (p(k + 1, '(')) k else -1
      }
      else if (tok.kind == TokKind.SEMI || closer(k)) return -1
      else if (tok.kind == TokKind.PUNCT && !opener(k) && !p(k, ',') && !p(k, '.') && !p(k, '|') && !p(k, '&') && !p(k, '?') && !p(k, ':') && !ps(k, "=>")) return -1
      k = if (opener(k)) after(k) else k + 1
    }
    return -1
  }

  /** Whether a statement starts at [k] although no line ended: a statement's word after what can end a value (`a = b const c = d`). */
  private fun statementAt(k: Int): Boolean {
    if (!ident(k) || k == 0 || t[k].end - t[k].start > 9 || w(k) !in STATEMENT_WORDS) return false
    if (kw(k, "import") && (p(k + 1, '(') || dot(k + 1))) return false
    val before = t[k - 1]
    return when (before.kind) {
      TokKind.IDENT -> !dot(k) && m[k - 1].toInt() == 0 && !(before.end - before.start <= 10 && w(k - 1) in OBJECT_BEFORE) && !kw(k - 1, "async") && !kw(k - 1, "export") && !kw(k - 1, "default")
      TokKind.NUMBER, TokKind.STRING, TokKind.REGEX, TokKind.TEMPLATE -> true
      TokKind.PUNCT -> p(k - 1, ')') || p(k - 1, ']') || p(k - 1, '}')
      else -> false
    }
  }

  /** Where the expression that starts at [from] ends: the index of the comma, end of statement or closing bracket at its depth. Each stretch of tokens is gone over once. */
  private fun exprEnd(from: Int): Int {
    var k = from
    val passed = ArrayList<Int>()
    while (k < n) {
      if (semi(k) || p(k, ',') || closer(k) || (k > from && statementAt(k))) break
      val known = scanned[k]
      if (known >= 0) {
        k = known
        break
      }
      passed += k
      k = when {
        opener(k) -> after(k)
        p(k, '<') -> typeArguments(k).let { if (it > k) it + 1 else k + 1 }
        else -> k + 1
      }
    }
    for (index in passed) scanned[index] = k
    return k
  }

  /** Where the type that starts at [from] ends, before [stop]: at a comma or `=` outside its angle brackets, the end of the statement, a closing bracket, the brace of a body. */
  private fun typeEnd(from: Int, stop: Int): Int {
    var k = from
    var depth = 0
    var steps = 0
    // A type longer than any that is written is cut short: the scan is bounded whatever the text.
    while (k < stop && k < n && steps++ < TYPE_MAX) {
      if (semi(k) || closer(k) || (k > from && statementAt(k))) break
      // A bracket that starts a line after a whole type starts the next member (an index or call signature), not more of this type.
      if (k > from && (p(k, '(') || p(k, '[')) && (ident(k - 1) || p(k - 1, '>') || p(k - 1, ']') || p(k - 1, '}') || p(k - 1, ')') || string(k - 1)) && lineBreakBefore(k)) break
      if (p(k, '<')) depth++
      else if (p(k, '>')) depth = maxOf(0, depth - 1)
      else if (depth == 0 && (p(k, ',') || p(k, '='))) break
      else if (p(k, '{') && k > from && (ident(k - 1) || p(k - 1, '>') || p(k - 1, ']') || p(k - 1, '}') || p(k - 1, ')') || string(k - 1) || t[k - 1].kind == TokKind.NUMBER)) break
      k = if (opener(k)) after(k) else k + 1
    }
    return minOf(k, stop)
  }

  private fun lineBreakBefore(k: Int): Boolean {
    for (at in t[k - 1].end until t[k].start) if (text[at] == '\n') return true
    return false
  }

  /** The one named type that starts at [from] (`Repo`, `ns.Repo`, `Repo<T>`, `Repo | null`), or null: no array, no union of two, none of the language's own. */
  private fun typeName(from: Int): String? {
    var k = from
    if (kw(k, "readonly")) k++
    if (!name(k)) return null
    var written = w(k)
    if (written in PRIMITIVES) return null
    k++
    if (dot(k) && ident(k + 1)) {
      written += "." + w(k + 1)
      k += 2
    }
    if (p(k, '<')) {
      k = angleClose(k)
      if (k < 0) return null
    }
    if (p(k, '|') && (kw(k + 1, "null") || kw(k + 1, "undefined"))) k += 2
    if (dot(k) || p(k, '[') || p(k, '|') || p(k, '&') || ident(k)) return null
    return written
  }

  /** Whether a function's value starts at [a]: `function`, `async …`, `x => …`, `(…) => …`, `<T>(…) => …`. */
  private fun functionAt(a: Int): Boolean = when {
    kw(a, "function") -> true
    kw(a, "async") -> kw(a + 1, "function") || p(a + 1, '(') || (name(a + 1) && ps(a + 2, "=>"))
    name(a) -> ps(a + 1, "=>")
    p(a, '(') -> closed[a] && arrowAfter(a)
    p(a, '<') -> angleClose(a).let { it > 0 && p(it, '(') && closed[it] && arrowAfter(it) }
    else -> false
  }

  /** Whether the parentheses at [open] are an arrow function's parameters: `=>` follows them, or the type of a result and then `=>`. */
  private fun arrowAfter(open: Int): Boolean = arrowOf(open) >= 0

  private fun arrowOf(open: Int): Int {
    val a = after(open)
    if (ps(a, "=>")) return a
    // In `c ? (a) : b => d` the parentheses are a value, not parameters.
    if (!p(a, ':') || p(open - 1, '?')) return -1
    var k = a + 1
    var depth = 0
    var steps = 0
    while (k < n && steps++ < ANGLE_MAX) {
      if (semi(k) || closer(k)) return -1
      if (p(k, '<')) depth++
      else if (p(k, '>')) depth = maxOf(0, depth - 1)
      else if (depth == 0) {
        if (ps(k, "=>")) return k
        if (p(k, ',') || p(k, '=')) return -1
        if (p(k, '{') && k > a + 1 && !p(k - 1, '|') && !p(k - 1, '&')) return -1
      }
      k = if (opener(k)) after(k) else k + 1
    }
    return -1
  }

  // ---- declaring

  private val stack = ArrayList<Frame>()
  private val scopes = ArrayList<Frame>()
  private val functions = ArrayList<Frame>()
  private val thisOwners = ArrayList<Frame?>()
  private val fileSignatures = HashSet<String>()

  private fun add(name: String, start: Int, kind: SymbolKind, owner: String?, scope: IntRange?, type: String?, exported: Boolean = false) {
    if (name.isEmpty()) return
    declaredNames += name
    decls += Decl(name, kind, owner, start, lines.lineOf(start), scope, exported && scope == null, lines.head(start), type)
  }

  private fun declare(i: Int, kind: SymbolKind, owner: String?, scope: IntRange?, type: String?, exported: Boolean = false) {
    declared[i] = true
    add(w(i), t[i].start, kind, owner, scope, type, exported)
  }

  /** The range a name declared at [start] is seen in: its block's (from the block's start when [hoisted]), or its function's when it is a `var`; null at the file's level. */
  private fun scopeOf(start: Int, hoisted: Boolean, ofFunction: Boolean): IntRange? {
    val frame = (if (ofFunction) functions.lastOrNull() else scopes.lastOrNull()) ?: return null
    val from = if (hoisted) minOf(start, t[frame.open].start) else start
    return from..maxOf(from, frame.scopeEnd)
  }

  /** Declares the name at [i] where it stands: in its scope, and as a member of the namespace whose body it stands in directly. */
  private fun declareHere(i: Int, kind: SymbolKind, type: String?, exported: Boolean, hoisted: Boolean, ofFunction: Boolean = false) {
    val scope = scopeOf(t[i].start, hoisted, ofFunction)
    val around = scopes.lastOrNull()
    if (around != null && around.kind == NAMESPACE && !ofFunction) add(w(i), t[i].start, kind, around.owner, null, type, true)
    declare(i, kind, null, scope, type, exported)
  }

  private fun statementStart(i: Int): Boolean =
    i == 0 || semi(i - 1) || p(i - 1, '{') || p(i - 1, '}') || kw(i - 1, "export") || kw(i - 1, "default") || kw(i - 1, "declare") || kw(i - 1, "abstract") || kw(i - 1, "async")

  private fun exported(i: Int): Boolean {
    var k = i - 1
    var steps = 0
    while (steps++ < 4 && (kw(k, "declare") || kw(k, "abstract") || kw(k, "async") || kw(k, "default") || kw(k, "const"))) k--
    return kw(k, "export")
  }

  // ---- the walk

  private fun walk() {
    var i = 0
    while (i < n) {
      while (stack.isNotEmpty() && stack.last().close <= i) {
        val gone = stack.removeLast()
        if (scopes.isNotEmpty() && scopes.last() === gone) scopes.removeLast()
        if (functions.isNotEmpty() && functions.last() === gone) functions.removeLast()
        if (gone.ownsThis || gone.noThis) thisOwners.removeLast()
      }
      val tok = t[i]
      if (m[i] == MARK_TAG || m[i] == MARK_ATTR || m[i] == MARK_IN_TAG) {
        i++
        continue
      }
      val top = stack.lastOrNull()
      if (top != null && (top.kind == CLASS || top.kind == IFACE) && i >= top.next) member(i, top)
      if (tok.kind == TokKind.IDENT) {
        if (declared[i] || dot(i - 1)) Unit
        else if (top != null && top.kind == ENUM) {
          if (p(i - 1, '{') || p(i - 1, ',')) declare(i, SymbolKind.CONSTANT, top.owner, null, top.owner, true)
        }
        else if (top != null && top.kind == OBJECT && keyAt(i, top)) Unit
        else keyword(i)
      }
      else if (tok.kind == TokKind.PUNCT) {
        if (m[i] == MARK_BRACE) {
          if (text[tok.start] == '{') stack += Frame(GROUP, i, end[i], null, 0)
        }
        else if (p(i, '{')) brace(i)
        else if (p(i, '(')) {
          if (!consumed[i] && closed[i] && arrowAfter(i)) arrowFunction(i)
          stack += Frame(GROUP, i, end[i], null, 0).also { it.forHeader = i in forHeaders }
        }
        else if (p(i, '[') || ps(i, "\${")) stack += Frame(GROUP, i, end[i], null, 0)
      }
      i++
    }
  }

  private fun brace(i: Int) {
    val known = braces[i]
    val kind = known?.kind ?: when {
      i == 0 -> BLOCK
      t[i - 1].kind == TokKind.PUNCT -> if (p(i - 1, ')') || p(i - 1, ']') || p(i - 1, '}') || p(i - 1, '{') || p(i - 1, '>') || ps(i - 1, "=>") || m[i - 1] == MARK_BRACE || (p(i - 1, ':') && caseBefore(i - 1))) BLOCK else OBJECT
      t[i - 1].kind == TokKind.IDENT -> if (!dot(i - 2) && w(i - 1) in OBJECT_BEFORE) OBJECT else BLOCK
      else -> BLOCK
    }
    val frame = Frame(kind, i, end[i], known?.owner, if (known != null && known.scopeEnd > 0) known.scopeEnd else endOffset(i))
    stack += frame
    when (kind) {
      BLOCK, FUNC, NAMESPACE -> {
        scopes += frame
        if (kind != BLOCK) functions += frame
        if (known != null && known.noThis) {
          frame.noThis = true
          thisOwners += null
        }
      }
      CLASS -> {
        frame.members = HashSet()
        frame.ownsThis = true
        thisOwners += frame
      }
      OBJECT -> {
        frame.cjs = known?.cjs == true
        frame.ownerStart = known?.ownerStart ?: 0
      }
    }
  }

  /** Whether the colon at [colon] ends a `case …:` or `default:`: looked for a few tokens back, to the start of the statement. */
  private fun caseBefore(colon: Int): Boolean {
    var k = colon - 1
    var steps = 0
    while (k >= 0 && steps++ < 16) {
      // `case x:` has something between; `case:` alone, and `default:` among an object's keys, are keys.
      if (kw(k, "case")) return k < colon - 1 && !dot(k - 1)
      if (kw(k, "default")) return k == colon - 1 && stack.lastOrNull()?.kind != OBJECT
      if (semi(k) || p(k, '{') || p(k, '}') || p(k, '?') || p(k, ',') || p(k, '(')) return false
      k--
    }
    return false
  }

  private fun keyword(i: Int) {
    val length = t[i].end - t[i].start
    if (length > 10) {
      plainName(i)
      return
    }
    when (w(i)) {
      "import" -> importDecl(i)
      "export" -> exportDecl(i)
      "function" -> functionDecl(i)
      "class" -> classDecl(i)
      "interface" -> if (name(i + 1) && statementStart(i)) interfaceDecl(i) else plainName(i)
      "type" -> if (name(i + 1) && (p(i + 2, '=') || p(i + 2, '<')) && statementStart(i)) aliasDecl(i) else plainName(i)
      "enum" -> if (name(i + 1) && p(i + 2, '{')) {
        declareHere(i + 1, SymbolKind.TYPE, null, exported(i), hoisted = true)
        braces[i + 2] = Brace(ENUM, w(i + 1))
      }
      "namespace", "module" -> if (statementStart(i) && name(i + 1)) namespaceDecl(i)
      else if (string(i + 1) && p(i + 2, '{')) braces[i + 2] = Brace(AMBIENT)
      else if (p(i + 1, '.')) commonJs(i)
      else plainName(i)
      "global" -> if (kw(i - 1, "declare") && p(i + 1, '{')) braces[i + 1] = Brace(AMBIENT) else plainName(i)
      "const", "let", "var" -> if (!kw(i + 1, "enum")) varDecl(i)
      "catch" -> if (p(i + 1, '(') && closed[i + 1]) {
        consumed[i + 1] = true
        val body = after(i + 1)
        val from = t[i + 1].start
        val scope = from..maxOf(from, if (p(body, '{')) endOffset(body) else t[end[i + 1]].end)
        val found = ArrayList<Int>()
        if (name(i + 2)) found += i + 2 else if (opener(i + 2)) bindings(i + 2, found)
        for (k in found) declare(k, SymbolKind.PARAMETER, null, scope, null)
      }
      "for" -> if (p(i + 1, '(')) forHeaders += i + 1 else if (kw(i + 1, "await") && p(i + 2, '(')) forHeaders += i + 2
      "this" -> thisMember(i)
      "exports" -> commonJs(i)
      else -> plainName(i)
    }
  }

  /** A name that is no keyword here: the one parameter of an arrow function, a label, a member given to a prototype, a variable given another value. */
  private fun plainName(i: Int) {
    if (!name(i)) return
    if (ps(i + 1, "=>") && !afterParens[i + 1]) {
      val arrow = i + 1
      val from = t[i].start
      declare(i, SymbolKind.PARAMETER, null, from..maxOf(from, arrowBody(arrow)), null)
      return
    }
    if (p(i + 1, ':') && statementStart(i) && !kw(i - 1, "default") && (stack.isEmpty() || stack.last().kind == BLOCK || stack.last().kind == FUNC)) {
      declared[i] = true
      return
    }
    // Given another value: every variable of that name whose type was read off its value loses it, whichever of them is meant.
    if (p(i + 1, '=')) inferred.remove(w(i))?.let { for (index in it) decls[index] = decls[index].copy(type = null) }
    if (statementStart(i) && p(i + 1, '.') && kw(i + 2, "prototype") && p(i + 3, '.') && ident(i + 4) && p(i + 5, '=')) {
      declared[i + 2] = true
      declare(i + 4, SymbolKind.METHOD, w(i), null, null, true)
    }
  }

  /** Registers the body of the arrow function whose `=>` is at [arrow]; gives the offset at which it ends. */
  private fun arrowBody(arrow: Int): Int {
    val body = arrow + 1
    if (p(body, '{')) {
      val scopeEnd = endOffset(body)
      braces[body] = Brace(FUNC, scopeEnd = scopeEnd)
      return scopeEnd
    }
    val known = scanned[arrow]
    return endBefore(if (known >= 0) known else exprEnd(body))
  }

  private fun arrowFunction(open: Int) {
    consumed[open] = true
    val arrow = arrowOf(open)
    if (arrow < 0) return
    afterParens[arrow] = true
    var from = t[open].start
    var typeParams = -1
    if (p(open - 1, '>')) {
      // <T,>(x: T) => …: back to the `<` these parameters' types start at.
      var depth = 0
      var k = open - 1
      var steps = 0
      while (k >= 0 && steps++ < ANGLE_MAX) {
        if (p(k, '>')) depth++
        else if (p(k, '<') && --depth == 0) {
          typeParams = k
          break
        }
        k--
      }
      if (typeParams >= 0) from = t[typeParams].start
    }
    val scope = from..maxOf(from, arrowBody(arrow))
    typeParameters(typeParams, scope)
    parameters(open, scope, null)
  }

  // ---- imports and exports

  private fun importDecl(i: Int) {
    if (p(i + 1, '(') || dot(i + 1) || !(i == 0 || semi(i - 1) || p(i - 1, '{') || p(i - 1, '}') || kw(i - 1, "export"))) return
    val start = t[i].start
    var j = i + 1
    if (string(j)) {
      imports += Import(null, spec(j), emptyMap(), start)
      return
    }
    if (kw(j, "type") && ((name(j + 1) && !kw(j + 1, "from")) || p(j + 1, '{') || p(j + 1, '*'))) j++
    val names = LinkedHashMap<String, String>()
    val braced = ArrayList<Pair<Int, String>>()
    var alias = -1
    if (name(j) && p(j + 1, '=')) {
      // import x = require('y')
      if (kw(j + 2, "require") && p(j + 3, '(') && string(j + 4)) {
        imports += Import(w(j), spec(j + 4), emptyMap(), start, required = true)
        declare(j, SymbolKind.IMPORT, null, null, null)
        declared[j + 2] = true
      }
      return
    }
    if (name(j)) {
      names[w(j)] = TS_DEFAULT
      j++
      if (p(j, ',')) j++
    }
    if (p(j, '*') && kw(j + 1, "as") && name(j + 2)) {
      alias = j + 2
      j += 3
    }
    else if (p(j, '{')) {
      val stop = end[j]
      var k = j + 1
      var guard = 0
      while (k < stop && guard++ < LIST_MAX) {
        if (kw(k, "type") && ident(k + 1) && !kw(k + 1, "as")) k++
        if (!ident(k)) {
          k++
          continue
        }
        val imported = w(k)
        braced += k to imported
        if (kw(k + 1, "as") && ident(k + 2)) {
          names[w(k + 2)] = imported
          k += 3
        }
        else {
          names[imported] = imported
          k++
        }
      }
      j = after(j)
    }
    if (!kw(j, "from") || !string(j + 1)) return
    val target = spec(j + 1)
    if (alias >= 0) {
      imports += Import(w(alias), target, emptyMap(), start)
      declare(alias, SymbolKind.IMPORT, null, null, null)
    }
    if (names.isNotEmpty() || alias < 0) imports += Import(null, target, names, start)
    for ((k, imported) in braced) {
      if (imported == TS_DEFAULT) declared[k] = true else overrides[k] = Use(imported, t[k].start, "import($target)", true)
    }
  }

  private fun exportDecl(i: Int) {
    if (!(i == 0 || semi(i - 1) || p(i - 1, '{') || p(i - 1, '}'))) return
    val start = t[i].start
    var j = i + 1
    if (kw(j, "type") && (p(j + 1, '{') || p(j + 1, '*'))) j++
    when {
      p(j, '{') -> {
        val names = LinkedHashMap<String, String>()
        val locals = ArrayList<Pair<Int, String>>()
        val stop = end[j]
        var k = j + 1
        var guard = 0
        while (k < stop && guard++ < LIST_MAX) {
          if (kw(k, "type") && ident(k + 1) && !kw(k + 1, "as")) k++
          if (!ident(k)) {
            k++
            continue
          }
          val local = w(k)
          locals += k to local
          if (kw(k + 1, "as") && (ident(k + 2) || string(k + 2))) {
            names[if (string(k + 2)) spec(k + 2) else w(k + 2)] = local
            declared[k + 2] = true
            k += 3
          }
          else {
            names[local] = local
            k++
          }
        }
        val a = after(j)
        if (kw(a, "from") && string(a + 1)) {
          val target = spec(a + 1)
          imports += Import(TS_EXPORT, target, names, start)
          for ((at, local) in locals) if (local == TS_DEFAULT) declared[at] = true else overrides[at] = Use(local, t[at].start, "import($target)", true)
        }
        else {
          imports += Import(TS_EXPORT, "", names, start)
          exportedNames += names.values
        }
      }
      p(j, '*') -> {
        if (kw(j + 1, "as") && ident(j + 2) && kw(j + 3, "from") && string(j + 4)) {
          imports += Import(TS_EXPORT, spec(j + 4), mapOf(w(j + 2) to "*"), start)
          declared[j + 2] = true
        }
        else if (kw(j + 1, "from") && string(j + 2)) imports += Import(TS_EXPORT_ALL, spec(j + 2), emptyMap(), start)
      }
      p(j, '=') -> if (name(j + 1)) {
        imports += Import(TS_EXPORT, "", mapOf(TS_DEFAULT to w(j + 1)), start)
        exportedNames += w(j + 1)
      }
      kw(j, "default") -> {
        var k = j + 1
        if (kw(k, "async") || kw(k, "abstract")) k++
        when {
          kw(k, "function") || kw(k, "class") -> {
            val named = if (kw(k, "function") && p(k + 1, '*')) k + 2 else k + 1
            if (name(named) && !kw(named, "extends") && !kw(named, "implements")) imports += Import(TS_EXPORT, "", mapOf(TS_DEFAULT to w(named)), start)
            else defaultAt[k] = j
          }
          name(k) && (semi(k + 1) || k + 1 >= n) -> {
            imports += Import(TS_EXPORT, "", mapOf(TS_DEFAULT to w(k)), start)
            exportedNames += w(k)
          }
          else -> {
            val literal = p(j + 1, '{')
            add(TS_DEFAULT, t[j].start, if (functionAt(j + 1)) SymbolKind.FUNCTION else SymbolKind.VARIABLE, null, null, if (literal) TS_OBJECT else null, true)
            if (literal) objectOf(j + 1, TS_DEFAULT, t[j].start)
          }
        }
      }
    }
  }

  /** The object literal at [brace] is what the name [owner], declared at [start], is: its members are that name's. */
  private fun objectOf(brace: Int, owner: String, start: Int) {
    braces[brace] = Brace(OBJECT, owner, ownerStart = start)
  }

  /** `exports.a = …`, `module.exports.a = …`, `module.exports = …` at the file's level. */
  private fun commonJs(i: Int) {
    if (scopes.isNotEmpty() || !(i == 0 || semi(i - 1) || p(i - 1, '}'))) return
    var nameAt = -1
    var value = -1
    if (kw(i, "exports")) {
      if (p(i + 1, '.') && ident(i + 2) && p(i + 3, '=')) {
        nameAt = i + 2
        value = i + 4
      }
    }
    else if (p(i + 1, '.') && kw(i + 2, "exports")) {
      if (p(i + 3, '.') && ident(i + 4) && p(i + 5, '=')) {
        nameAt = i + 4
        value = i + 6
      }
      else if (p(i + 3, '=')) value = i + 4
    }
    if (value < 0) return
    val alone = name(value) && (semi(value + 1) || value + 1 >= n)
    if (nameAt >= 0) {
      declared[nameAt] = true
      if (alone) {
        imports += Import(TS_EXPORT, "", mapOf(w(nameAt) to w(value)), t[i].start)
        exportedNames += w(value)
      }
      else valueDecl(w(nameAt), t[nameAt].start, value)
    }
    else if (alone) {
      imports += Import(TS_EXPORT, "", mapOf(TS_DEFAULT to w(value)), t[i].start)
      exportedNames += w(value)
    }
    else if (p(value, '{')) braces[value] = Brace(OBJECT, cjs = true)
    else valueDecl(TS_DEFAULT, t[i].start, value)
  }

  /** A name of the file level that CommonJS exports, with the value at [value]. */
  private fun valueDecl(name: String, start: Int, value: Int) {
    val kind = when {
      functionAt(value) -> SymbolKind.FUNCTION
      kw(value, "class") -> SymbolKind.TYPE
      else -> SymbolKind.VARIABLE
    }
    if (kind == SymbolKind.TYPE) classNames[value] = name to start
    add(name, start, kind, null, null, if (kw(value, "new") && name(value + 1)) "new " + w(value + 1) else null, true)
  }

  // ---- declarations

  private fun signatures(): HashSet<String> {
    val around = scopes.lastOrNull() ?: return fileSignatures
    return around.signatures ?: HashSet<String>().also { around.signatures = it }
  }

  private fun functionDecl(i: Int) {
    var j = i + 1
    if (p(j, '*')) j++
    var nameAt = -1
    if (name(j)) {
      nameAt = j
      j++
    }
    var typeParams = -1
    if (p(j, '<')) {
      val close = angleClose(j)
      if (close > 0) {
        typeParams = j
        j = close
      }
    }
    if (!p(j, '(')) return
    val params = j
    consumed[params] = true
    j = after(j)
    var result: String? = null
    if (p(j, ':')) {
      result = typeName(j + 1)
      j = typeEnd(j + 1, n)
    }
    val body = if (p(j, '{')) j else -1
    val start = t[i].start
    val scopeEnd = if (body >= 0) endOffset(body) else if (j in 1..n) t[j - 1].end else text.length
    val scope = start..maxOf(start, scopeEnd)
    val statement = statementStart(i) && !(kw(i - 1, "async") && !statementStart(i - 1))
    val nameless = defaultAt[i]
    if (nameAt >= 0) {
      if (statement) {
        // Overloads are one name: the first signature is the declaration, what follows it under that name is not another.
        val known = signatures()
        if (w(nameAt) in known) declared[nameAt] = true
        else {
          if (body < 0) known += w(nameAt)
          declareHere(nameAt, SymbolKind.FUNCTION, result, exported(i), hoisted = true)
        }
      }
      else declare(nameAt, SymbolKind.FUNCTION, null, scope, result)
    }
    else if (nameless != null) add(TS_DEFAULT, t[nameless].start, SymbolKind.FUNCTION, null, null, result, true)
    typeParameters(typeParams, scope)
    parameters(params, scope, null)
    if (body >= 0) {
      // Inside a class or an object that has a `this`, a function of this keyword has its own, of no known type.
      val hides = thisOwners.isNotEmpty()
      braces[body] = Brace(FUNC, scopeEnd = scopeEnd, noThis = hides)
      if (hides) decls += Decl("this", SymbolKind.PARAMETER, null, start, lines.lineOf(start), scope, false, lines.head(start), null)
    }
  }

  /** The names a type is made of or takes members from, read from [from] up to its body: each with the token of its last part. Gives the index it stopped at. */
  private fun heritage(from: Int, into: ArrayList<Pair<Int, String>>, extended: Array<String?>): Int {
    var j = from
    var guard = 0
    var extending = false
    while (j < n && !p(j, '{') && !semi(j) && guard++ < ANGLE_MAX) {
      if (kw(j, "extends") || kw(j, "implements") || p(j, ',')) {
        if (!p(j, ',')) extending = kw(j, "extends")
        j++
        if (name(j)) {
          var written = w(j)
          var last = j
          var parts = 0
          while (dot(last + 1) && ident(last + 2) && parts++ < 4) {
            written += "." + w(last + 2)
            last += 2
          }
          into += last to written
          if (extending && extended[0] == null) extended[0] = written
          j = last + 1
          if (p(j, '<')) angleClose(j).let { if (it > 0) j = it }
        }
      }
      else j++
    }
    return j
  }

  private fun superTypes(owner: String, supers: List<Pair<Int, String>>) {
    for ((k, written) in supers) {
      val start = t[k].start
      decls += Decl(w(k), SymbolKind.IMPORT, owner, start, lines.lineOf(start), null, false, lines.head(start), written)
    }
  }

  private fun classDecl(i: Int) {
    var j = i + 1
    var nameAt = -1
    if (name(j) && !kw(j, "extends") && !kw(j, "implements")) {
      nameAt = j
      j++
    }
    var typeParams = -1
    if (p(j, '<')) {
      val close = angleClose(j)
      if (close > 0) {
        typeParams = j
        j = close
      }
    }
    val supers = ArrayList<Pair<Int, String>>()
    val extended = arrayOfNulls<String>(1)
    j = heritage(j, supers, extended)
    val body = if (p(j, '{')) j else -1
    val given = classNames[i]
    val nameless = defaultAt[i]
    val name: String
    val start: Int
    val range = t[i].start..maxOf(t[i].start, if (body >= 0) endOffset(body) else t[minOf(n - 1, maxOf(i, j - 1))].end)
    when {
      nameAt >= 0 -> {
        name = w(nameAt)
        start = t[nameAt].start
        if (statementStart(i)) declareHere(nameAt, SymbolKind.TYPE, extended[0], exported(i), hoisted = true)
        else declare(nameAt, SymbolKind.TYPE, null, range, extended[0])
      }
      given != null -> {
        name = given.first
        start = given.second
      }
      nameless != null -> {
        name = TS_DEFAULT
        start = t[nameless].start
        add(name, start, SymbolKind.TYPE, null, null, extended[0], true)
      }
      else -> {
        name = "class@anonymous"
        start = t[i].start
        add(name, start, SymbolKind.TYPE, null, range, extended[0])
      }
    }
    superTypes(name, supers)
    typeParameters(typeParams, range)
    if (body >= 0) {
      braces[body] = Brace(CLASS, name)
      val from = t[body].start
      decls += Decl("this", SymbolKind.PARAMETER, null, start, lines.lineOf(start), from..maxOf(from, endOffset(body)), false, lines.head(start), name)
    }
  }

  private fun interfaceDecl(i: Int) {
    val nameAt = i + 1
    var j = i + 2
    var typeParams = -1
    if (p(j, '<')) {
      val close = angleClose(j)
      if (close > 0) {
        typeParams = j
        j = close
      }
    }
    val supers = ArrayList<Pair<Int, String>>()
    j = heritage(j, supers, arrayOfNulls(1))
    declareHere(nameAt, SymbolKind.INTERFACE, null, exported(i), hoisted = true)
    superTypes(w(nameAt), supers)
    if (p(j, '{')) {
      braces[j] = Brace(IFACE, w(nameAt))
      typeParameters(typeParams, t[i].start..maxOf(t[i].start, endOffset(j)))
    }
  }

  private fun aliasDecl(i: Int) {
    val nameAt = i + 1
    var j = i + 2
    var typeParams = -1
    if (p(j, '<')) {
      val close = angleClose(j)
      if (close < 0) return
      typeParams = j
      j = close
    }
    if (!p(j, '=')) return
    var value = j + 1
    if (p(value, '|') || p(value, '&')) value++
    val last = stmtEnd[minOf(n, value)]
    val literal = p(value, '{') && (semi(after(value)) || after(value) >= n || closer(after(value)))
    declareHere(nameAt, SymbolKind.TYPE, if (literal) null else typeName(value), exported(i), hoisted = true)
    if (literal) braces[value] = Brace(IFACE, w(nameAt))
    typeParameters(typeParams, t[i].start..maxOf(t[i].start, offsetAt(last)))
  }

  private fun namespaceDecl(i: Int) {
    var j = i + 2
    var parts = 0
    while (dot(j) && ident(j + 1) && parts++ < 8) j += 2
    if (!p(j, '{')) return
    declareHere(i + 1, SymbolKind.TYPE, null, exported(i), hoisted = true)
    braces[j] = Brace(NAMESPACE, w(i + 1))
  }

  /** The type parameters between the `<` at [open] and its `>`: each a type seen in [scope], its own type the one it extends. */
  private fun typeParameters(open: Int, scope: IntRange) {
    if (open < 0) return
    val close = angleClose(open)
    if (close < 0) return
    var k = open + 1
    var depth = 0
    while (k < close - 1) {
      if (p(k, '<')) depth++
      else if (p(k, '>')) depth--
      else if (depth == 0 && (k == open + 1 || p(k - 1, ','))) {
        var at = k
        while ((kw(at, "const") || kw(at, "in") || kw(at, "out")) && ident(at + 1)) at++
        if (name(at)) declare(at, SymbolKind.TYPE, null, scope, if (kw(at + 1, "extends")) typeName(at + 2) else null)
      }
      k = if (opener(k)) after(k) else k + 1
    }
  }

  /** The names a pattern binds (`{ a, b: c, ...d }`, `[e, [f]]`), outermost bracket at [open]; the keys of an object pattern are marked as no use. */
  private fun bindings(open: Int, into: ArrayList<Int>) {
    val stop = minOf(n, end[open], open + PATTERN_MAX)
    for (k in open + 1 until stop) {
      if (!name(k) || dot(k - 1)) continue
      val before = k - 1
      val next = k + 1
      val leads = p(before, '{') || p(before, '[') || p(before, ',')
      if (p(next, ':') && leads) declared[k] = true
      else if ((leads || p(before, ':') || ps(before, "...")) && (p(next, ',') || p(next, '}') || p(next, ']') || p(next, '='))) into += k
    }
  }

  /** The parameters between the parentheses at [open], each seen in [scope]. A parameter of a constructor with a modifier is a field of [owner] too. */
  private fun parameters(open: Int, scope: IntRange, owner: Frame?) {
    val stop = minOf(n, end[open])
    var k = open + 1
    while (k < stop) {
      var property = false
      while (ident(k) && t[k].end - t[k].start <= 9 && w(k) in PARAMETER_WORDS && (ident(k + 1) || p(k + 1, '{') || p(k + 1, '['))) {
        property = true
        k++
      }
      if (ps(k, "...")) k++
      var e = k
      if (name(k) || kw(k, "this")) {
        var j = k + 1
        if (p(j, '?')) j++
        var type: String? = null
        if (p(j, ':')) {
          type = typeName(j + 1)
          j = typeEnd(j + 1, stop)
        }
        else if (p(j, '=') && kw(j + 1, "new") && name(j + 2)) type = "new " + w(j + 2)
        if (kw(k, "this")) declared[k] = true
        else {
          declare(k, SymbolKind.PARAMETER, null, scope, type)
          if (property && owner != null && owner.members?.add(w(k)) == true) add(w(k), t[k].start, SymbolKind.FIELD, owner.owner, null, type, true)
        }
        e = j
      }
      else if ((p(k, '{') || p(k, '[')) && closed[k]) {
        val found = ArrayList<Int>()
        bindings(k, found)
        for (x in found) declare(x, SymbolKind.PARAMETER, null, scope, null)
        e = after(k)
        if (p(e, ':')) e = typeEnd(e + 1, stop)
      }
      while (e < stop && !p(e, ',')) e = if (opener(e)) after(e) else e + 1
      k = e + 1
    }
  }

  private fun varDecl(i: Int) {
    val function = kw(i, "var")
    val constant = kw(i, "const")
    val exports = exported(i)
    val top = stack.lastOrNull()
    val header = top != null && top.kind == GROUP && top.forHeader && top.open == i - 1
    var headerEnd = 0
    if (header) {
      var body = top!!.close + 1
      if (body < n && t[body].kind == TokKind.SEMI && t[body].end == t[body].start) body++
      headerEnd = if (p(body, '{')) endOffset(body) else endBefore(stmtEnd[minOf(n, body)])
    }
    var j = i + 1
    var guard = 0
    while (j < n && guard++ < LIST_MAX) {
      val found = ArrayList<Int>()
      var single = -1
      var pattern = -1
      if (name(j)) {
        single = j
        found += j
        j++
      }
      else if ((p(j, '{') || p(j, '[')) && closed[j]) {
        pattern = j
        bindings(j, found)
        j = after(j)
      }
      else break
      if (p(j, '!')) j++
      var type: String? = null
      var stated = false
      if (p(j, ':')) {
        type = typeName(j + 1)
        stated = true
        j = typeEnd(j + 1, n)
      }
      // A `const` of the file's level is a constant; a `let`, a `var` and a local `const` are variables.
      val fileConstant = if (constant && scopes.isEmpty() && !header) SymbolKind.CONSTANT else SymbolKind.VARIABLE
      var kind = fileConstant
      var value = -1
      var brought = false
      var read = false
      if (p(j, '=')) {
        value = j + 1
        val required = kw(value, "require") && p(value + 1, '(') && string(value + 2) && p(value + 3, ')') && scopes.isEmpty()
        val rest = value + 4
        when {
          required && single >= 0 && (semi(rest) || rest >= n || p(rest, ',')) -> {
            imports += Import(w(single), spec(value + 2), emptyMap(), t[i].start, required = true)
            kind = SymbolKind.IMPORT
          }
          required && single >= 0 && dot(rest) && ident(rest + 1) && (semi(rest + 2) || rest + 2 >= n) -> {
            imports += Import(null, spec(value + 2), mapOf(w(single) to w(rest + 1)), t[i].start, required = true)
            brought = true
          }
          required && pattern >= 0 && p(pattern, '{') && (semi(rest) || rest >= n) -> {
            val names = LinkedHashMap<String, String>()
            var k = pattern + 1
            val stop = end[pattern]
            while (k < stop) {
              if (name(k) && p(k + 1, ':') && name(k + 2)) {
                names[w(k + 2)] = w(k)
                overrides[k] = Use(w(k), t[k].start, "require(${spec(value + 2)})", true)
                k += 3
              }
              else if (name(k)) {
                names[w(k)] = w(k)
                k++
              }
              else k = if (opener(k)) after(k) else k + 1
            }
            imports += Import(null, spec(value + 2), names, t[i].start, required = true)
            brought = true
          }
          single < 0 -> Unit
          kw(value, "class") -> {
            kind = SymbolKind.TYPE
            classNames[value] = w(single) to t[single].start
          }
          !stated && functionAt(value) -> kind = SymbolKind.FUNCTION
          // With a stated type the members are that type's; without, the literal's own, under the variable's name.
          p(value, '{') -> if (!stated) {
            type = TS_OBJECT
            objectOf(value, w(single), t[single].start)
          }
          !stated && kw(value, "new") && name(value + 1) -> {
            type = "new " + (if (dot(value + 2) && ident(value + 3)) w(value + 1) + "." + w(value + 3) else w(value + 1))
            read = true
          }
        }
      }
      if (!brought) {
        for (k in found) {
          val start = t[k].start
          val one = if (k == single) type else null
          if (header && !function) declare(k, kind, null, start..maxOf(start, headerEnd), one)
          else declareHere(k, if (k == single) kind else fileConstant, one, exports, hoisted = function, ofFunction = function)
          if (read && !constant && k == single) inferred.getOrPut(w(k)) { ArrayList(1) } += decls.size - 1
        }
      }
      if (value >= 0) {
        val stop = exprEnd(value)
        if (p(stop, ',')) {
          j = stop + 1
          continue
        }
      }
      else if (p(j, ',')) {
        j++
        continue
      }
      break
    }
  }

  // ---- members

  /** `this.x = …` in a class: a field of the class, declared where it is first given a value. */
  private fun thisMember(i: Int) {
    if (!(p(i + 1, '.') && ident(i + 2) && p(i + 3, '='))) return
    val owner = thisOwners.lastOrNull() ?: return
    if (owner.kind != CLASS || owner.members?.add(w(i + 2)) != true) return
    val value = i + 4
    add(w(i + 2), t[i + 2].start, SymbolKind.FIELD, owner.owner, null, if (kw(value, "new") && name(value + 1)) "new " + w(value + 1) else null, true)
  }

  private fun memberDecl(frame: Frame, at: Int, kind: SymbolKind, type: String?) {
    val members = frame.members ?: HashSet<String>().also { frame.members = it }
    // A getter and its setter, and the signatures of an overloaded method, are one name.
    if (!members.add(w(at))) declared[at] = true else declare(at, kind, frame.owner, null, type, true)
  }

  /** One member of a class or interface body, starting at [i]; sets where the next one starts. */
  private fun member(i: Int, frame: Frame) {
    if (semi(i) || p(i, ',')) {
      frame.next = i + 1
      return
    }
    var j = i
    var guard = 0
    while (p(j, '@') && guard++ < 8) {
      j++
      while (ident(j) && dot(j + 1)) j += 2
      if (ident(j)) j++
      if (p(j, '(')) j = after(j)
    }
    while (ident(j) && t[j].end - t[j].start <= 9 && w(j) in MEMBER_WORDS && guard++ < 16 &&
           !(p(j + 1, '(') || p(j + 1, '=') || p(j + 1, ':') || semi(j + 1) || p(j + 1, '?') || p(j + 1, '!') || p(j + 1, '<') || p(j + 1, ',') || p(j + 1, '}'))) j++
    if (p(j, '*')) j++
    if (p(j, '{')) {
      braces[j] = Brace(FUNC)
      frame.next = after(j)
      return
    }
    var nameAt = -1
    when {
      kw(j, "new") && p(j + 1, '(') -> declared[j] = true
      ident(j) -> nameAt = j
      string(j) || (j < n && t[j].kind == TokKind.NUMBER) -> Unit
      p(j, '[') -> {
        if (name(j + 1) && p(j + 2, ':')) declared[j + 1] = true
        j = after(j) - 1
      }
      p(j, '(') || p(j, '<') -> j--
      else -> {
        frame.next = i + 1
        return
      }
    }
    var k = j + 1
    if (p(k, '?') || p(k, '!')) k++
    var typeParams = -1
    if (p(k, '<')) {
      val close = angleClose(k)
      if (close > 0) {
        typeParams = k
        k = close
      }
    }
    if (p(k, '(')) {
      val params = k
      consumed[params] = true
      k = after(k)
      var result: String? = null
      if (p(k, ':')) {
        result = typeName(k + 1)
        k = typeEnd(k + 1, frame.close)
      }
      val body = if (p(k, '{')) k else -1
      val start = t[i].start
      val scopeEnd = if (body >= 0) endOffset(body) else if (k in 1..n) t[k - 1].end else text.length
      val scope = start..maxOf(start, scopeEnd)
      if (nameAt >= 0) memberDecl(frame, nameAt, SymbolKind.METHOD, result)
      typeParameters(typeParams, scope)
      parameters(params, scope, if (nameAt >= 0 && frame.kind == CLASS && kw(nameAt, "constructor")) frame else null)
      if (body >= 0) {
        braces[body] = Brace(FUNC, scopeEnd = scopeEnd)
        frame.next = after(body)
      }
      else frame.next = if (p(k, ',')) k + 1 else if (p(k, '(') || p(k, '[')) k else stmtEnd[minOf(n, k)] + 1
      return
    }
    var type: String? = null
    var e = k
    if (p(k, ':')) {
      type = typeName(k + 1)
      e = typeEnd(k + 1, frame.close)
    }
    var kind = SymbolKind.FIELD
    if (p(e, '=')) {
      if (functionAt(e + 1)) kind = SymbolKind.METHOD
      else if (type == null && !p(k, ':') && kw(e + 1, "new") && name(e + 2)) type = "new " + w(e + 2)
    }
    val field = p(k, ':') || p(k, '=') || semi(k) || p(k, ',') || k >= frame.close
    if (nameAt >= 0 && field) memberDecl(frame, nameAt, kind, type)
    frame.next = when {
      !field && nameAt >= 0 -> i + 1
      p(e, ',') -> e + 1
      p(e, '(') || p(e, '[') -> e
      else -> stmtEnd[minOf(n, e)] + 1
    }
  }

  /** A name where an object or type literal has its keys, at [i]: a key, a method, or a name written short. True when it is no keyword to look at further. */
  private fun keyAt(i: Int, top: Frame): Boolean {
    val before = i - 1
    var leads = (before == top.open) || p(before, ',') || semi(before)
    if (!leads && (kw(before, "async") || kw(before, "get") || kw(before, "set") || kw(before, "readonly") || p(before, '*'))) {
      leads = before - 1 == top.open || p(before - 1, ',') || semi(before - 1) || kw(before - 1, "async")
    }
    if (!leads) return false
    var k = i + 1
    if ((kw(i, "async") || kw(i, "get") || kw(i, "set") || kw(i, "readonly")) && (ident(k) || string(k) || p(k, '[') || p(k, '*'))) {
      declared[i] = true
      return true
    }
    if (p(k, '?')) k++
    if (p(k, ':')) {
      declared[i] = true
      val value = k + 1
      if (top.cjs) {
        if (name(value) && (p(value + 1, ',') || p(value + 1, '}'))) {
          imports += Import(TS_EXPORT, "", mapOf(w(i) to w(value)), t[i].start)
          exportedNames += w(value)
        }
        else valueDecl(w(i), t[i].start, value)
      }
      else if (top.owner != null) {
        add(w(i), t[i].start, if (functionAt(value)) SymbolKind.METHOD else SymbolKind.FIELD, top.owner, null, if (kw(value, "new") && name(value + 1)) "new " + w(value + 1) else null, true)
      }
      return true
    }
    var params = k
    if (p(k, '<')) angleClose(k).let { if (it > 0) params = it }
    val short = p(params, '(') && closed[params] && (p(after(params), '{') || p(after(params), ':'))
    if (short && t[i].end - t[i].start <= 8 && w(i) in STATEMENT_HEADS) {
      // `if (x) {` in a block that was read as an object is a statement, not a method called `if`: its condition declares nothing.
      // Were it a method after all, its `this` would be its object: no other one is let into it.
      var body = after(params)
      if (p(body, ':')) body = typeEnd(body + 1, top.close)
      if (p(body, '{') && thisOwners.isNotEmpty()) {
        val start = t[i].start
        braces[body] = Brace(BLOCK, noThis = true)
        decls += Decl("this", SymbolKind.PARAMETER, null, start, lines.lineOf(start), start..maxOf(start, endOffset(body)), false, lines.head(start), null)
      }
      return false
    }
    if (short) {
      declared[i] = true
      consumed[params] = true
      var j = after(params)
      var result: String? = null
      if (p(j, ':')) {
        result = typeName(j + 1)
        j = typeEnd(j + 1, top.close)
      }
      val body = if (p(j, '{')) j else -1
      val start = t[i].start
      val scopeEnd = if (body >= 0) endOffset(body) else if (j in 1..n) t[j - 1].end else text.length
      val scope = start..maxOf(start, scopeEnd)
      if (top.cjs) add(w(i), start, SymbolKind.FUNCTION, null, null, result, true)
      else if (top.owner != null) add(w(i), start, SymbolKind.METHOD, top.owner, null, result, true)
      if (params != k) typeParameters(k, scope)
      parameters(params, scope, null)
      if (body >= 0) {
        // A method's `this` is its object: the named one it is a member of, else one that is not known, never the class around it.
        val own = top.owner != null && !top.cjs
        val hides = !own && thisOwners.isNotEmpty()
        braces[body] = Brace(FUNC, scopeEnd = scopeEnd, noThis = own || hides)
        if (own) decls += Decl("this", SymbolKind.PARAMETER, null, top.ownerStart, lines.lineOf(top.ownerStart), scope, false, lines.head(top.ownerStart), top.owner)
        else if (hides) decls += Decl("this", SymbolKind.PARAMETER, null, start, lines.lineOf(start), scope, false, lines.head(start), null)
      }
      return true
    }
    if (top.cjs && name(i) && (p(k, ',') || p(k, '}'))) {
      imports += Import(TS_EXPORT, "", mapOf(w(i) to w(i)), t[i].start)
      exportedNames += w(i)
    }
    return false
  }

  // ---- uses

  private fun uses(): List<Use> {
    val out = ArrayList<Use>()
    var markup = false
    for (i in 0 until n) {
      val tok = t[i]
      if (tok.kind != TokKind.IDENT) continue
      // A JSX attribute `className="card active"`, `class="…"`, `id="main"`: the stylesheet's classes and id it names.
      if ((m[i] == MARK_IN_TAG || m[i] == MARK_ATTR) && i + 2 < n && t[i + 1].kind == TokKind.PUNCT && text[t[i + 1].start] == '=' && t[i + 2].kind == TokKind.STRING) {
        val attribute = w(i)
        val role = when (attribute) {
          "className", "class" -> SymbolKind.TYPE
          "id" -> SymbolKind.CONSTANT
          else -> null
        }
        val value = t[i + 2]
        if (role != null && value.end - value.start >= 2) {
          markupWords(text, value.start + 1, value.end - 1, role, out, templates = false)
          markup = true
        }
      }
      // `className={cx('a', { b: on })}`, `` className={`card ${x}`} ``: the plain names the expression writes.
      if ((m[i] == MARK_IN_TAG || m[i] == MARK_ATTR) && (w(i) == "className" || w(i) == "class") && i + 2 < n &&
          t[i + 1].kind == TokKind.PUNCT && text[t[i + 1].start] == '=' && t[i + 2].kind == TokKind.PUNCT && text[t[i + 2].start] == '{') {
        val open = t[i + 2].start
        // An expression cut off by the cap or never closed names nothing.
        val close = codeClose(text, open, minOf(text.length, open + EXPRESSION_MAX))
        if (close >= 0) {
          expressionClasses(text, open + 1, close, out)
          markup = true
        }
      }
      val override = overrides[i]
      if (override != null) {
        out += override
        continue
      }
      if (declared[i]) continue
      val mark = m[i]
      if (mark == MARK_IN_TAG) continue
      val word = w(i)
      if (mark == MARK_ATTR) {
        out += Use(word, tok.start, null, true)
        continue
      }
      if (mark == MARK_TAG) {
        val after = i > 0 && t[i - 1].kind == TokKind.PUNCT && text[t[i - 1].start] == '.' && m[i - 1] == MARK_IN_TAG
        val before = i + 1 < n && t[i + 1].kind == TokKind.PUNCT && text[t[i + 1].start] == '.' && m[i + 1] == MARK_IN_TAG
        if (after) out += Use(word, tok.start, tagChain(i), true)
        else if (before || word[0] in 'A'..'Z') out += Use(word, tok.start, null, false)
        continue
      }
      if (dot(i - 1)) {
        out += Use(word, tok.start, chain(i), true)
        continue
      }
      if (word.length <= 10) {
        if (word in RESERVED) {
          // `this` is left to the rules (a member of nothing): the scopes alone would open the `this` of no type that hides a class's.
          if (word == "this") out += Use(word, tok.start, null, true)
          continue
        }
        if (word in CONTEXTUAL) {
          val next = i + 1
          if (ident(next) || ((word == "from" || word == "module") && string(next)) || (word == "type" && (p(next, '{') || p(next, '*'))) || (word == "async" && p(next, '(')) || ((word == "static" || word == "global" || word == "declare") && p(next, '{')) ||
              ((word == "get" || word == "set" || word == "async" || word == "static" || word == "readonly") && (p(next, '[') || string(next) || p(next, '*')))) continue
        }
        if (word in PRIMITIVES && word !in declaredNames) continue
      }
      if (kw(i - 1, "break") || kw(i - 1, "continue")) continue
      out += Use(word, tok.start, null, false)
    }
    val paths = modulePaths()
    if (paths.isNotEmpty()) {
      out += paths
      out.sortBy { it.start }
    }
    if (markup) {
      out.sortBy { it.start }
      // A class map's key (`{ active: on }`) read as markup is no name of the code at that place.
      val classes = out.filter { it.labels == MARKUP_USE }.mapTo(HashSet()) { it.start }
      out.removeAll { it.labels != MARKUP_USE && it.start in classes }
    }
    return out
  }

  /**
   * The specifiers of the modules the file names, as uses of the text inside their quotes: after `from`, after a
   * statement's `import`, and alone inside `import(…)` or `require(…)`. Not in JSX, where a string is the page's text.
   */
  private fun modulePaths(): List<Use> {
    val out = ArrayList<Use>()
    for (k in 1 until n) {
      val tok = t[k]
      if (tok.kind != TokKind.STRING || m[k] == MARK_IN_TAG || m[k] == MARK_ATTR || tok.end - tok.start < 3) continue
      val quote = text[tok.start]
      if (quote != '\'' && quote != '"') continue
      val label = when {
        kw(k - 1, "from") || (kw(k - 1, "import") && !dot(k - 2)) -> TS_MODULE_PATH
        p(k - 1, '(') && p(k + 1, ')') && kw(k - 2, "import") && !dot(k - 3) -> TS_MODULE_PATH
        p(k - 1, '(') && p(k + 1, ')') && kw(k - 2, "require") && !dot(k - 3) -> TS_REQUIRED_PATH
        else -> continue
      }
      val written = spec(k)
      if (written.isEmpty() || written.length > 500 || written.indexOf('\n') >= 0) continue
      out += Use(written, tok.start + 1, null, false, labels = label)
    }
    return out
  }

  /** What stands before the dot of a JSX tag's name (`<ui.Row>`): the names before it. */
  private fun tagChain(i: Int): String? {
    val parts = ArrayList<String>(2)
    var k = i - 2
    while (k >= 0 && t[k].kind == TokKind.IDENT && m[k] == MARK_TAG && parts.size < CHAIN_MAX) {
      parts += w(k)
      if (k >= 2 && t[k - 1].kind == TokKind.PUNCT && text[t[k - 1].start] == '.' && m[k - 1] == MARK_IN_TAG) k -= 2 else break
    }
    return if (parts.isEmpty()) null else parts.asReversed().joinToString(".")
  }

  /** What stands before the dot before [i], as written; null when it is not a chain of names and calls. */
  private fun chain(i: Int): String? {
    var k = i - 2
    val parts = ArrayList<String>(2)
    while (parts.size < CHAIN_MAX) {
      if (p(k, '!')) k--
      var call = false
      if (p(k, ')')) {
        val open = openOf[k]
        if (open < 0) return null
        if (kw(open - 1, "require") && string(open + 1) && open + 2 == k && !dot(open - 2)) {
          return "require(" + spec(open + 1) + ")" + parts.asReversed().joinToString("") { ".$it" }
        }
        call = true
        k = open - 1
      }
      if (!ident(k)) return null
      val word = w(k)
      val part = if (call) "$word()" else word
      if (dot(k - 1)) {
        parts += part
        k -= 2
        continue
      }
      if (call && kw(k - 1, "new")) return "new $word" + parts.asReversed().joinToString("") { ".$it" }
      if (word.length <= 10 && word in RESERVED && word != "this" && word != "super") return null
      return part + parts.asReversed().joinToString("") { ".$it" }
    }
    return null
  }
}
