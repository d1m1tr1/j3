package j3.code.php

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
 * PHP's declarations, uses and imports from one file's text, by a tolerant parser of j3's own (ruling 2): it follows
 * the tokens and their brackets, never fails on a file that is half-written, and takes time in proportion to the text.
 *
 * How PHP is laid into the shapes all languages share:
 * - A property is a FIELD under its name without the `$`; a parameter and a local keep it. A variable is its
 *   function's from where it first stands to the function's end; a variable of the file level is the file's only.
 * - Every class has a PARAMETER `$this` over its body, placed at the class's name, its type the class.
 * - A `use` brings no declaration: it is an [Import] whose alias is the kind (null for a class or namespace,
 *   `function`, `const`) and whose one name maps the local name to the full one. A `namespace` statement is an
 *   [Import] of alias `namespace`: the uses and names after it are that namespace's.
 * - A use of a name with a namespace (`A\B`) has the name after the last backslash and the rest, backslash at its
 *   end, as its qualifier. A member (`$a->b`, `A::b`) has before it the chain as written: `$this->repo`,
 *   `Status::Paid`, `new Service`, `make()`; a step that is a call ends in `()`.
 * - A file with several namespaces gives each name of the file level its namespace as owner, a backslash before it
 *   (`\App\Orders`, `\` alone for the global one), which no class's name can be.
 * - A variable given a second value of another type has no type. What an arrow function first names is not declared.
 * - A static method has a `$this` of no type over its body, so the class's does not reach into it.
 */
object PhpParser : LanguageParser {
  override fun parse(text: String, fileName: String): FileSymbols = try {
    phpParse(text)
  }
  catch (_: RuntimeException) {
    // No input is known to get here; if one does, the file is given as broken rather than the click as failed.
    FileSymbols(Lang.PHP, null, emptyList(), emptyList(), emptyList(), true)
  }
}

internal fun phpParse(text: String): FileSymbols = PhpFile(text).parse()

/** The alias of the [Import] that stands for a `namespace` statement. */
/** [Decl.labels] of a member a class's doc comment declares (`@property`, `@method`): a real member the class has or inherits comes first. */
internal const val PHP_DOC_MEMBER = "@doc"

internal const val PHP_NAMESPACE = "namespace"

/** The name an anonymous class is declared under. */
internal const val PHP_ANONYMOUS = "class@anonymous"

/** The owner of a name of the global namespace in a file that has several. */
internal const val PHP_GLOBAL = "\\"

private val KEYWORDS = setOf(
  "abstract", "and", "array", "as", "break", "callable", "case", "catch", "class", "clone", "const", "continue", "declare", "default", "do", "echo",
  "else", "elseif", "empty", "enddeclare", "endfor", "endforeach", "endif", "endswitch", "endwhile", "enum", "eval", "exit", "die", "extends", "final", "finally",
  "fn", "for", "foreach", "from", "function", "global", "goto", "if", "implements", "include", "include_once", "instanceof", "insteadof", "interface",
  "isset", "list", "match", "namespace", "new", "or", "print", "private", "protected", "public", "readonly", "require", "require_once", "return",
  "switch", "throw", "trait", "try", "unset", "use", "var", "while", "xor", "yield", "true", "false", "null", "int", "float", "bool", "string",
  "void", "mixed", "never", "object", "iterable", "__dir__", "__file__", "__line__", "__class__", "__function__", "__method__", "__namespace__", "__trait__",
)
private val MODIFIERS = setOf("public", "private", "protected", "static", "abstract", "final", "readonly", "var")
private val NO_TYPE = setOf(
  "int", "float", "bool", "string", "array", "callable", "iterable", "object", "mixed", "void", "never", "null", "false", "true", "integer", "boolean", "double", "resource",
)
internal val PHP_SUPERGLOBALS = setOf("\$GLOBALS", "\$_SERVER", "\$_GET", "\$_POST", "\$_FILES", "\$_COOKIE", "\$_SESSION", "\$_REQUEST", "\$_ENV", "\$argv", "\$argc")

private const val GROUP = 0
private const val BLOCK = 1
private const val CLASS = 2
private const val FUNC = 3
private const val ATTR = 4
private const val TRAITS = 5
private const val CHAIN_MAX = 8
private const val WORD_MAX = 13
private const val LIST_BACK = 64

/** The words whose parentheses are the head of a statement: what follows their `)` starts a statement of its own. */
private val STATEMENT_HEADS = setOf("if", "elseif", "while", "for", "foreach", "declare")

/** The words of the language after which a bracket opens a list and not a subscript. */
private val BEFORE_A_LIST = setOf("yield", "from", "return", "echo", "print", "and", "or", "xor", "as", "case", "throw", "else", "do", "in", "instanceof", "clone", "await", "include", "include_once", "require", "require_once", "new", "elseif", "if", "while", "for", "foreach", "switch", "match", "fn", "use", "global", "static", "const", "default", "finally", "try", "catch")

/** One open bracket while walking. For a class body its [owner]; for a function body the [names] it has and where its locals end. */
private class Frame(
  val kind: Int,
  val close: Int,
  val owner: String? = null,
  val enum: Boolean = false,
  /** The variables of a function: each to the index of its declaration, -1 for one a closure took in from around it. */
  val names: HashMap<String, Int>? = null,
  val scopeEnd: Int = 0,
  val noThis: Boolean = false,
)

/**
 * What a doc comment says of types: of parameters by name, of the result, and `@var` lines (the name null when none
 * is given); and over a class the members it has by magic (`@property`, `@property-read`, `@property-write`, `@method`).
 */
private class Doc(val params: Map<String, String>, val result: String?, val vars: List<Pair<String?, String>>, val members: List<DocMember> = emptyList())

/** A member a class's doc comment declares: its [name] (a property without its `$`) at [start] in the text, its [kind] and the [type] of its value or result. */
private class DocMember(val name: String, val start: Int, val kind: SymbolKind, val type: String?)

private class PhpFile(private val text: String) {
  private val lexed = phpLex(text)
  private val docs = HashMap<Int, Doc>()
  private val t: List<Tok> = code()
  private val n = t.size

  /** For an opening bracket: the index of its closer, or of the token at which it was cut off (then [closed] is false). */
  private val end = IntArray(n) { -1 }
  private val closed = BooleanArray(n)

  /** For a closing bracket that has one: the index of its opener. */
  private val openOf = IntArray(n) { -1 }

  /** For every token: the index of the innermost bracket open around it, or -1. */
  private val parent = IntArray(n) { -1 }

  /** For every token: the index of the comma, end of statement or closing bracket that ends the expression it stands in, or [n]. */
  private val exprEnd = IntArray(n + 1)
  private var broken = lexed.open
  private val lines = Lines(text)
  private val decls = ArrayList<Decl>()
  private val imports = ArrayList<Import>()

  /** Tokens that declare a name, or are otherwise no use of one. */
  private val declared = BooleanArray(n)
  private val roles = arrayOfNulls<SymbolKind>(n)
  private val overrides = HashMap<Int, Use>()
  private val braces = HashMap<Int, Frame>()
  private val catchTypes = HashMap<Int, String>()
  private val headings = ArrayList<Decl>()

  /** The members classes' doc comments give, by the class's name: added when the file is read, see [parse]. */
  private val docMembers = ArrayList<Pair<String, List<DocMember>>>()
  private var unit: String? = null
  private var namespaces = 0

  /** The names of the parameters of the arrow functions whose expression is being walked, each with how many of them have it. */
  private val arrowNames = HashMap<String, Int>()

  /** The declarations of the parameters of the arrow functions being read, by name, the innermost last. */
  private val arrowDecls = HashMap<String, ArrayList<Int>>()
  private val arrowEnds = ArrayList<Pair<Int, List<String>>>()

  /** For each of them: how many functions were open around it (so a closure inside it is not taken for it), and whether it is static. */
  private val arrowDepths = ArrayList<Int>()
  private val arrowStatic = ArrayList<Boolean>()
  private var propertyType: String? = null

  /** The tokens that are code; a doc comment is kept for the token that follows it. */
  private fun code(): List<Tok> {
    val out = ArrayList<Tok>(lexed.tokens.size)
    var doc: Tok? = null
    for (tok in lexed.tokens) {
      if (tok.kind == TokKind.TEXT) continue
      if (tok.kind == TokKind.COMMENT) {
        if (text.startsWith("/**", tok.start)) doc = tok
        continue
      }
      if (doc != null) {
        docOf(doc)?.let { docs[out.size] = it }
        doc = null
      }
      out += tok
    }
    return out
  }

  private fun p(i: Int, c: Char): Boolean = i in 0 until n && t[i].kind == TokKind.PUNCT && t[i].end - t[i].start == 1 && text[t[i].start] == c
  private fun ps(i: Int, s: String): Boolean = i in 0 until n && t[i].kind == TokKind.PUNCT && t[i].end - t[i].start == s.length && text.startsWith(s, t[i].start)
  private fun w(i: Int): String = text.substring(t[i].start, t[i].end)
  private fun ident(i: Int): Boolean = i in 0 until n && t[i].kind == TokKind.IDENT
  private fun variable(i: Int): Boolean = i in 0 until n && t[i].kind == TokKind.VARIABLE
  private fun semi(i: Int): Boolean = i >= n || t[i].kind == TokKind.SEMI
  private fun kw(i: Int, s: String): Boolean =
    i in 0 until n && t[i].kind == TokKind.IDENT && t[i].end - t[i].start == s.length && text.regionMatches(t[i].start, s, 0, s.length, ignoreCase = true)

  private fun lower(i: Int): String = if (t[i].end - t[i].start <= WORD_MAX) w(i).lowercase() else ""
  private fun modifier(i: Int): Boolean = ident(i) && lower(i) in MODIFIERS
  private fun arrow(i: Int): Boolean = ps(i, "->") || ps(i, "?->")
  private fun opener(i: Int): Boolean = p(i, '(') || p(i, '[') || p(i, '{') || ps(i, "#[")
  private fun closer(i: Int): Boolean = p(i, ')') || p(i, ']') || p(i, '}')

  /** The first token after the group that opens at [i]. Always beyond [i]. */
  private fun after(i: Int): Int = if (closed[i]) end[i] + 1 else maxOf(end[i], i + 1)

  /** The offset at which the group that opens at [i] ends. */
  private fun endOffset(i: Int): Int = when {
    closed[i] -> t[end[i]].end
    end[i] in 0 until n -> t[end[i]].start
    else -> text.length
  }

  fun parse(): FileSymbols {
    match()
    walk()
    addDocMembers()
    var found: List<Decl> = decls
    if (namespaces > 1) {
      // The namespace that holds a declaration: the last `namespace` statement before it.
      val marks = imports.filter { it.alias == PHP_NAMESPACE }
      found = decls.map { decl ->
        if (decl.scope != null || decl.owner != null || decl.kind == SymbolKind.IMPORT) decl
        else {
          var low = 0
          var high = marks.size - 1
          var at = -1
          while (low <= high) {
            val middle = (low + high) ushr 1
            if (marks[middle].start <= decl.start) {
              at = middle
              low = middle + 1
            }
            else high = middle - 1
          }
          decl.copy(owner = PHP_GLOBAL + (if (at < 0) "" else marks[at].target))
        }
      }
    }
    return FileSymbols(Lang.PHP, unit, found, uses(), imports, broken, headings)
  }

  /**
   * The members of the classes' doc comments. Only for a class whose name no other type of the file has (the comment
   * stands before the class, where another class of that name could be taken for its owner), and never beside a real
   * member of that name and kind: the real one is the member.
   */
  private fun addDocMembers() {
    if (docMembers.isEmpty()) return
    // Counted and keyed once, from the real declarations alone: a doc member added is never taken for a real one.
    val types = HashMap<String, Int>()
    val real = HashSet<Triple<String, SymbolKind, String>>()
    for (decl in decls) {
      if (decl.owner == null && decl.scope == null && (decl.kind == SymbolKind.TYPE || decl.kind == SymbolKind.INTERFACE)) types.merge(decl.name.lowercase(), 1, Int::plus)
      val owner = decl.owner ?: continue
      if (decl.scope == null) real += Triple(owner, decl.kind, if (decl.kind == SymbolKind.METHOD) decl.name.lowercase() else decl.name)
    }
    for ((owner, members) in docMembers) {
      if (types[owner.lowercase()] != 1) continue
      for (member in members) {
        if (Triple(owner, member.kind, if (member.kind == SymbolKind.METHOD) member.name.lowercase() else member.name) in real) continue
        decls += Decl(member.name, member.kind, owner, member.start, lines.lineOf(member.start), null, true, lines.head(member.start), member.type, PHP_DOC_MEMBER)
      }
    }
  }

  /** Pairs the brackets. A closer that fits no open bracket is passed over; a bracket left open ends at the end of the text. */
  private fun match() {
    val stack = IntArray(n)
    var top = 0
    val counts = IntArray(3)
    fun slot(c: Char): Int = when (c) { '(', ')' -> 0; '[', ']', '#' -> 1; else -> 2 }
    for (i in 0 until n) {
      val tok = t[i]
      parent[i] = if (top > 0) stack[top - 1] else -1
      if (tok.kind != TokKind.PUNCT) continue
      val c = text[tok.start]
      val length = tok.end - tok.start
      if ((length == 1 && (c == '(' || c == '[' || c == '{')) || (length == 2 && c == '#')) {
        stack[top++] = i
        counts[slot(c)]++
      }
      else if (length == 1 && (c == ')' || c == ']' || c == '}')) {
        val want = slot(c)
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
            // The brackets opened since its own opener are cut off here.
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
    exprEnd[n] = n
    for (i in n - 1 downTo 0) exprEnd[i] = if (semi(i) || p(i, ',') || closer(i)) i else if (opener(i)) exprEnd[minOf(n, after(i))] else exprEnd[i + 1]
  }

  private fun declare(i: Int, kind: SymbolKind, owner: String?, scope: IntRange?, type: String?) {
    declared[i] = true
    add(w(i), t[i].start, kind, owner, scope, type)
  }

  private fun add(name: String, start: Int, kind: SymbolKind, owner: String?, scope: IntRange?, type: String?) {
    if (name.isEmpty()) return
    decls += Decl(name, kind, owner, start, lines.lineOf(start), scope, scope == null && kind != SymbolKind.IMPORT, lines.head(start), type)
  }

  /** The type the name at [i] stands for where it can be followed: `self`, `static` and `parent` in small letters, null for PHP's own. */
  private fun typeWord(i: Int): String? {
    val word = lower(i)
    return when {
      word == "self" || word == "static" || word == "parent" -> word
      word in NO_TYPE -> null
      else -> w(i)
    }
  }

  private fun typeRole(i: Int) {
    if (lower(i) !in NO_TYPE && lower(i) != "self" && lower(i) != "static" && lower(i) != "parent") roles[i] = SymbolKind.TYPE
  }

  // ---- the walk: declarations are found and marked; uses are read off afterwards.

  private val stack = ArrayList<Frame>()
  private val classes = ArrayList<Frame>()
  private val funcs = ArrayList<Frame>()
  private val fileFrame = Frame(FUNC, Int.MAX_VALUE, names = HashMap(), scopeEnd = text.length)

  private fun walk() {
    var i = 0
    while (i < n) {
      while (stack.isNotEmpty() && stack.last().close <= i) {
        val gone = stack.removeLast()
        if (gone.kind == CLASS) classes.removeLast()
        if (gone.kind == FUNC) funcs.removeLast()
      }
      while (arrowEnds.isNotEmpty() && arrowEnds.last().first <= i) {
        for (name in arrowEnds.removeLast().second) {
          arrowNames[name] = (arrowNames[name] ?: 1) - 1
          arrowDecls[name]?.removeLastOrNull()
        }
        arrowDepths.removeLast()
        arrowStatic.removeLast()
      }
      val tok = t[i]
      when (tok.kind) {
        TokKind.IDENT -> {
          val top = stack.lastOrNull()
          if (top != null && top.kind == ATTR && (ps(i - 1, "#[") || p(i - 1, ','))) roles[i] = SymbolKind.TYPE
          else if (top != null && top.kind == TRAITS) {
            if (!ps(i + 1, "::") && !ps(i - 1, "::") && !kw(i - 1, "insteadof")) declared[i] = true
          }
          else if (!arrow(i - 1) && !ps(i - 1, "::")) keyword(i)
        }
        TokKind.VARIABLE -> variableAt(i)
        TokKind.PUNCT -> {
          if (p(i, '{')) {
            val known = braces[i]
            val frame = if (known == null) Frame(BLOCK, end[i]) else Frame(known.kind, end[i], known.owner, known.enum, known.names, known.scopeEnd, known.noThis)
            stack += frame
            if (frame.kind == CLASS) classes += frame
            if (frame.kind == FUNC) funcs += frame
          }
          else if (p(i, '(') || p(i, '[')) stack += Frame(GROUP, end[i])
          else if (ps(i, "#[")) stack += Frame(ATTR, end[i])
        }
        else -> Unit
      }
      i++
    }
  }

  private fun keyword(i: Int) {
    when {
      kw(i, "namespace") -> namespaceDecl(i)
      kw(i, "use") -> useDecl(i)
      kw(i, "class") -> typeDecl(i, "class")
      kw(i, "interface") -> if (ident(i + 1)) typeDecl(i, "interface")
      kw(i, "trait") -> if (ident(i + 1)) typeDecl(i, "trait")
      kw(i, "enum") -> if (ident(i + 1) && (p(i + 2, '{') || p(i + 2, ':') || kw(i + 2, "implements"))) typeDecl(i, "enum")
      kw(i, "function") || kw(i, "fn") -> funcDecl(i)
      kw(i, "const") -> constDecl(i)
      kw(i, "case") -> {
        val top = stack.lastOrNull()
        if (top != null && top.kind == CLASS && top.enum && ident(i + 1)) declare(i + 1, SymbolKind.CONSTANT, top.owner, null, top.owner)
      }
      kw(i, "catch") -> if (p(i + 1, '(')) {
        val stop = minOf(end[i + 1], i + 34)
        var types = 0
        var type: String? = null
        for (j in i + 2 until stop) {
          if (ident(j)) {
            typeRole(j)
            types++
            type = typeWord(j)
          }
          else if (variable(j) && types == 1 && type != null) catchTypes[j] = type
        }
      }
      kw(i, "define") -> if (p(i + 1, '(') && i + 3 < n && t[i + 2].kind == TokKind.STRING && p(i + 3, ',')) {
        val from = t[i + 2].start + 1
        val to = t[i + 2].end - 1
        if (to > from && to - from <= 200 && phpNameStart(text[from]) && (from until to).all { phpNamePart(text[it]) || text[it] == '\\' }) {
          add(text.substring(from, to), from, SymbolKind.CONSTANT, null, null, null)
        }
      }
    }
  }

  private fun namespaceDecl(i: Int) {
    var j = i + 1
    var name = ""
    if (ident(j)) {
      name = w(j).trimStart('\\')
      j++
    }
    if (!(semi(j) || p(j, '{'))) return
    if (name.isNotEmpty()) {
      declared[i + 1] = true
      // The structure shows each namespace above what it holds; no lookup finds it.
      val at = t[i + 1].start
      headings += Decl(name, SymbolKind.IMPORT, null, at, lines.lineOf(at), null, false, lines.head(at), "namespace")
    }
    imports += Import(PHP_NAMESPACE, name, emptyMap(), t[i].start)
    if (namespaces == 0) unit = name.ifEmpty { null }
    namespaces++
  }

  private fun useDecl(i: Int) {
    val top = stack.lastOrNull()
    if (top != null && top.kind == CLASS) {
      // The traits a class takes in.
      var j = i + 1
      while (j < n && !semi(j) && !p(j, '{') && j < i + 64) {
        if (ident(j)) {
          roles[j] = SymbolKind.TYPE
          superType(top.owner, j)
        }
        j++
      }
      if (p(j, '{')) {
        // Methods renamed or chosen between traits: what the class has through them is not followed, and said so by a trait of no name.
        braces[j] = Frame(TRAITS, 0)
        val at = t[j].start
        decls += Decl("{}", SymbolKind.IMPORT, top.owner, at, lines.lineOf(at), null, false, lines.head(at), null)
      }
      return
    }
    // A closure's `use (…)` names variables around it; an import stands outside every function and class.
    if (p(i - 1, ')') || funcs.isNotEmpty() || classes.isNotEmpty() || (top != null && top.kind != BLOCK)) return
    var j = i + 1
    var kind: String? = null
    if (kw(j, "function") || kw(j, "const")) kind = lower(j++)
    var guard = 0
    while (j < n && !semi(j) && guard++ < USE_MAX) {
      if (!ident(j)) {
        j++
        continue
      }
      if (p(j + 1, '\\') && p(j + 2, '{')) {
        val prefix = w(j).trimStart('\\') + "\\"
        declared[j] = true
        val stop = end[j + 2]
        var k = j + 3
        while (k < stop && guard++ < USE_MAX) {
          var itemKind = kind
          if ((kw(k, "function") || kw(k, "const")) && ident(k + 1)) itemKind = lower(k++)
          k = if (ident(k)) importItem(k, prefix, itemKind) else k + 1
        }
        j = after(j + 2)
      }
      else j = importItem(j, "", kind)
    }
  }

  /** One name of a `use`, at [k]: its import and the use of the name itself, which is a full name whatever the namespace. Gives the index after it. */
  private fun importItem(k: Int, prefix: String, kind: String?): Int {
    val written = w(k)
    val full = prefix + written.trimStart('\\')
    var local = full.substringAfterLast('\\')
    var next = k + 1
    if (kw(next, "as") && ident(next + 1)) {
      local = w(next + 1)
      declared[next + 1] = true
      next += 2
    }
    imports += Import(kind, full, mapOf(local to full), t[k].start)
    val role = when (kind) {
      "function" -> SymbolKind.FUNCTION
      "const" -> SymbolKind.CONSTANT
      else -> SymbolKind.TYPE
    }
    val space = full.substringBeforeLast('\\', "")
    overrides[k] = Use(full.substringAfterLast('\\'), t[k].start + written.lastIndexOf('\\') + 1, if (space.isEmpty()) "\\" else "\\$space\\", true, role)
    return next
  }

  /** A type [owner] takes members from, named at [k]: a declaration of kind IMPORT owned by it. */
  private fun superType(owner: String?, k: Int) {
    val written = w(k)
    val cut = written.lastIndexOf('\\')
    val start = t[k].start + cut + 1
    decls += Decl(written.substring(cut + 1), SymbolKind.IMPORT, owner, start, lines.lineOf(start), null, false, lines.head(start), written)
  }

  private fun typeDecl(i: Int, word: String) {
    val anonymous = word == "class" && kw(i - 1, "new")
    var j = i + 1
    var nameAt = -1
    if (anonymous) {
      if (p(j, '(')) j = after(j)
    }
    else {
      if (!ident(j) || kw(j, "extends") || kw(j, "implements")) return
      nameAt = j
      j++
    }
    val name = if (anonymous) PHP_ANONYMOUS else w(nameAt)
    val supers = ArrayList<Int>()
    var parent: String? = null
    var mode = 0
    var guard = 0
    while (j < n && !p(j, '{') && !semi(j) && guard++ < 64) {
      if (kw(j, "extends")) mode = 1
      else if (kw(j, "implements")) mode = 2
      else if (ident(j) && mode != 0 && lower(j) !in NO_TYPE) {
        supers += j
        if (mode == 1 && parent == null && word != "interface") parent = w(j)
      }
      j++
    }
    val body = if (p(j, '{')) j else -1
    val start = if (anonymous) t[i].start else t[nameAt].start
    val scope = if (anonymous) start..maxOf(start, if (body >= 0) endOffset(body) else t[i].end) else null
    if (!anonymous) declared[nameAt] = true
    add(name, start, if (word == "interface") SymbolKind.INTERFACE else SymbolKind.TYPE, null, scope, parent)
    for (k in supers) {
      roles[k] = SymbolKind.TYPE
      superType(name, k)
    }
    if (body >= 0 && !anonymous) {
      // The members its doc comment gives it by magic, as phpactor reads them: at their line of the comment.
      var first = i
      var steps = 0
      while (first > 0 && steps++ < 64) {
        if (kw(first - 1, "final") || kw(first - 1, "abstract") || kw(first - 1, "readonly")) first--
        // An attribute `#[…]` between the comment and the class.
        else if (p(first - 1, ']') && openOf[first - 1] >= 0 && ps(openOf[first - 1], "#[")) first = openOf[first - 1]
        else break
      }
      docs[first]?.members?.let { if (it.isNotEmpty()) docMembers += name to it }
    }
    if (body >= 0) {
      braces[body] = Frame(CLASS, 0, name, word == "enum")
      val from = t[body].start
      decls += Decl("\$this", SymbolKind.PARAMETER, null, start, lines.lineOf(start), from..maxOf(from, endOffset(body)), false, lines.head(start), name)
    }
  }

  private fun constDecl(i: Int) {
    val top = stack.lastOrNull()
    if (funcs.isNotEmpty() && !(top != null && top.kind == CLASS)) return
    val owner = if (top != null && top.kind == CLASS) top.owner else null
    var j = i + 1
    var guard = 0
    while (j < n && guard++ < 64) {
      if (p(j, '?')) j++
      val nameAt = when {
        ident(j) && p(j + 1, '=') -> j
        ident(j) && ident(j + 1) && p(j + 2, '=') -> {
          typeRole(j)
          j + 1
        }
        else -> -1
      }
      if (nameAt < 0) break
      declare(nameAt, SymbolKind.CONSTANT, owner, null, null)
      val stop = exprEnd[minOf(n, nameAt + 2)]
      if (p(stop, ',')) j = stop + 1 else break
    }
  }

  private fun funcDecl(i: Int) {
    val short = kw(i, "fn")
    var j = i + 1
    if (p(j, '&')) j++
    var nameAt = -1
    if (!short && ident(j) && p(j + 1, '(')) {
      nameAt = j
      j++
    }
    if (!p(j, '(')) return
    val params = j
    j = after(j)
    var captured = -1
    if (kw(j, "use") && p(j + 1, '(')) {
      captured = j + 1
      j = after(j + 1)
    }
    var result: String? = null
    val stated = p(j, ':')
    if (stated) {
      j++
      if (p(j, '?')) j++
      val first = j
      var count = 0
      var guard = 0
      while (guard++ < 16 && ident(j)) {
        typeRole(j)
        count++
        j++
        if (p(j, '|') || p(j, '&')) j++ else break
      }
      if (count == 1) result = typeWord(first)
    }
    val top = stack.lastOrNull()
    val owner = when {
      nameAt < 0 -> null
      top != null && top.kind == CLASS -> top
      // A method after a brace that was never closed is still its class's.
      classes.isNotEmpty() && modifier(i - 1) -> classes.last()
      else -> null
    }
    val body = if (!short && p(j, '{')) j else -1
    val start = t[i].start
    val scopeEnd = when {
      body >= 0 -> endOffset(body)
      short && ps(j, "=>") -> exprEnd[minOf(n, j + 1)].let { if (it < n) t[it].start else text.length }
      j in 1..n -> t[j - 1].end
      else -> text.length
    }
    val scope = start..maxOf(start, scopeEnd)
    var first = i
    var steps = 0
    while (first > 0 && steps++ < 8 && modifier(first - 1)) first--
    val doc = docs[first]
    // A comment's type stands in only where the code states none: a stated type that cannot be followed is not overruled.
    if (!stated) result = doc?.result
    var static = kw(i - 1, "static")
    for (k in first until i) if (kw(k, "static")) static = true
    val noThis = static || (nameAt < 0 && funcs.lastOrNull()?.noThis == true)
    if (nameAt >= 0) declare(nameAt, if (owner != null) SymbolKind.METHOD else SymbolKind.FUNCTION, owner?.owner, null, result)

    val names = ArrayList<String>()
    val own = HashMap<String, Int>()
    val stop = end[params]
    var a = params + 1
    while (a < stop) {
      // One parameter: attributes, modifiers and a type, then its variable.
      var k = a
      var promoted = false
      var types = 0
      var type: String? = null
      var found = -1
      while (k < stop && !p(k, ',')) {
        if (found < 0) {
          if (variable(k)) found = k
          // A type in parentheses (`(A&B)|C`) is stated and cannot be followed.
          else if (p(k, '(')) types += 2
          else if (ident(k)) {
            val word = lower(k)
            if (word == "public" || word == "private" || word == "protected" || word == "readonly") promoted = true
            else {
              typeRole(k)
              types++
              type = typeWord(k)
            }
          }
        }
        k = if (opener(k)) after(k) else k + 1
      }
      if (found >= 0) {
        val name = w(found)
        if (types != 1) type = null
        if (types == 0) type = doc?.params?.get(name)
        declare(found, SymbolKind.PARAMETER, null, scope, type)
        names += name
        own[name] = decls.size - 1
        if (promoted && owner != null) add(name.substring(1), t[found].start + 1, SymbolKind.FIELD, owner.owner, null, type)
      }
      a = k + 1
    }
    if (short) {
      if (ps(j, "=>")) {
        for (name in names) {
          arrowNames[name] = (arrowNames[name] ?: 0) + 1
          arrowDecls.getOrPut(name) { ArrayList() } += own[name] ?: -1
        }
        arrowEnds += exprEnd[minOf(n, j + 1)] to names
        arrowDepths += funcs.size
        arrowStatic += noThis
        if (noThis && classes.isNotEmpty()) decls += Decl("\$this", SymbolKind.PARAMETER, null, start, lines.lineOf(start), scope, false, lines.head(start), null)
      }
      return
    }
    if (captured >= 0) {
      var k = captured + 1
      val around = (funcs.lastOrNull() ?: fileFrame).names!!
      while (k < end[captured]) {
        // Taken in by reference it is the very variable around the closure: a value given to it inside is given to that one.
        // (Unless it is an arrow function's parameter, which no function's names hold: then it is as one taken in by value.)
        val ofArrow = arrowEnds.isNotEmpty() && arrowDepths.last() == funcs.size && (arrowNames[w(k)] ?: 0) > 0
        if (variable(k)) {
          // An arrow function's parameter taken in by reference may be given any value inside: its type is no longer known.
          if (p(k - 1, '&') && ofArrow) arrowDecls[w(k)]?.lastOrNull()?.let { if (it >= 0) decls[it] = decls[it].copy(type = null) }
          own.putIfAbsent(w(k), if (p(k - 1, '&') && !ofArrow) around[w(k)] ?: -1 else -1)
        }
        k = if (opener(k)) after(k) else k + 1
      }
    }
    if (body >= 0) {
      braces[body] = Frame(FUNC, 0, names = own, scopeEnd = scopeEnd, noThis = noThis)
      if (noThis && classes.isNotEmpty()) decls += Decl("\$this", SymbolKind.PARAMETER, null, start, lines.lineOf(start), scope, false, lines.head(start), null)
    }
  }

  /** A variable: a property where it stands in a class's body, else its function's from where it first stands. */
  private fun variableAt(i: Int) {
    if (declared[i] || ps(i - 1, "::")) return
    val name = w(i)
    val inArrow = arrowEnds.isNotEmpty() && arrowDepths.last() == funcs.size
    if (name == "\$this") {
      if (funcs.lastOrNull()?.noThis == true || (inArrow && arrowStatic.last())) declared[i] = true
      return
    }
    if (name in PHP_SUPERGLOBALS) return
    val top = stack.lastOrNull()
    if (top != null && top.kind == CLASS) {
      property(i, top)
      return
    }
    // An arrow function's parameter given another value: its stated type no longer says what it is.
    // Standing as an element of a list (`[$x] = …`, `list($y, $x) = …`) it may be given one too.
    // Under a key (`['k' => $x] = …`) and taken by reference (`[&$x] = …`) it is an element all the same.
    val lead = if (p(i - 1, '&')) i - 2 else i - 1
    // What a `foreach` gives each value or key to (`as $x`, `as $k => $x`) is given one as well.
    // A catch that binds it gives it what was thrown. And once another name refers to it (`$y =& $x`, `[&$x]`), a value given through that one is given to it.
    val around = parent[i]
    val caught = p(i + 1, ')') && around >= 0 && p(around, '(') && kw(around - 1, "catch") && !arrow(around - 2) && !ps(around - 2, "::")
    val referred = p(i - 1, '&') && (p(i - 2, '=') || p(i - 2, '[') || p(i - 2, ',') || ps(i - 2, "=>"))
    val element = ((p(lead, '[') || p(lead, ',') || p(lead, '(') || ps(lead, "=>")) && (p(i + 1, ']') || p(i + 1, ',') || p(i + 1, ')')) && inAssignedList(i)) ||
                  (loopTarget(i) && (p(i + 1, ')') || ps(i + 1, "=>"))) || caught || referred
    if (inArrow && (arrowNames[name] ?: 0) > 0 && (p(i + 1, '=') || element)) arrowDecls[name]?.lastOrNull()?.let { if (it >= 0) decls[it] = decls[it].copy(type = null) }
    if (p(i - 1, '$') || (inArrow && (arrowNames[name] ?: 0) > 0)) return
    val function = funcs.lastOrNull() ?: fileFrame
    val names = function.names!!
    val assigned = p(i + 1, '=')
    val given = if (assigned && kw(i + 2, "new")) (if (kw(i + 3, "class")) PHP_ANONYMOUS else if (ident(i + 3)) typeWord(i + 3) else null) else null
    val known = names[name]
    if (known != null) {
      if (known >= 0) {
        // Given another value: unless that is of the type it had, the type is no longer known.
        if ((assigned || element) && !inArrow && (element || decls[known].type != given)) decls[known] = decls[known].copy(type = null)
        return
      }
      // Taken in by a closure: it is the one around the closure until the closure gives it a value of its own.
      if (!assigned || inArrow) return
    }
    else if (inArrow) return
    // What a closure took in and then gives a value may or may not have been given it when it is used: its type is not said.
    var type = if (known != null) null else catchTypes[i] ?: given
    if (type == null && known == null) type = docs[i]?.vars?.firstOrNull { it.first == null || it.first == name }?.second
    val from = t[i].start
    declare(i, SymbolKind.VARIABLE, null, from..maxOf(from, function.scopeEnd), type)
    names[name] = decls.size - 1
  }

  /**
   * Whether the list the token [i] stands in (`[…]`, `list(…)`) is what a `=` or a `foreach` gives values to. The
   * brackets around it are climbed by their pairs, so how long a list is does not matter; deeper than a few lists
   * within lists it is taken to be one.
   */
  private fun inAssignedList(i: Int): Boolean {
    var k = parent[i]
    var steps = 0
    while (k >= 0 && steps++ < LIST_BACK) {
      // Braces around it are a body or the arms of a match, and no list reaches over them; nor over the arguments of a call or a subscript, which are read.
      if (!listOpens(k)) return false
      val next = after(k)
      if (p(next, '=') || loopTarget(k)) return true
      // A list that is itself an element of a list around it: that one may be what is given values.
      if (!closed[k] || !(p(next, ']') || p(next, ',') || p(next, ')'))) return false
      k = parent[k]
    }
    return k >= 0
  }

  /** Whether what starts at [k] is what a `foreach` gives each value (or key) to: it follows `as`, or `=>` in the loop's head. */
  private fun loopTarget(k: Int): Boolean {
    // `list(` starts at its word.
    val at = if (p(k, '(') && kw(k - 1, "list")) k - 1 else k
    val lead = if (p(at - 1, '&')) at - 2 else at - 1
    if (kw(lead, "as") && !arrow(lead - 1) && !ps(lead - 1, "::")) return true
    val around = if (k in 0 until n) parent[k] else -1
    return ps(lead, "=>") && around >= 0 && p(around, '(') && kw(around - 1, "foreach") && !arrow(around - 2) && !ps(around - 2, "::")
  }

  /** Whether the brace at [open] holds the arms of a `match (…)`, whose value may be counted into (`match ($a) { … }[0]`). */
  private fun matchArms(open: Int): Boolean = p(open - 1, ')') && openOf[open - 1] >= 0 && kw(openOf[open - 1] - 1, "match")

  /** Whether the word at [k] is a word of the language there, and not a member or a constant named by one. */
  private fun wordAt(k: Int, words: Set<String>): Boolean = ident(k) && lower(k) in words && !arrow(k - 1) && !ps(k - 1, "::")

  /** Whether the bracket at [k] opens a list written out (`[…]` that is no subscript, `list(…)`). */
  private fun listOpens(k: Int): Boolean {
    if (p(k, '(')) return kw(k - 1, "list")
    if (!p(k, '[')) return false
    val before = k - 1
    return when {
      // After a name stands a subscript, after a word of the language (`yield [$x] = …`) a list.
      ident(before) -> wordAt(before, BEFORE_A_LIST)
      variable(before) || p(before, ']') -> false
      // After the head of a statement (`if ($c) [$x] = …`) a list, after a call's or a group's parenthesis a subscript.
      p(before, ')') -> openOf[before] >= 0 && wordAt(openOf[before] - 1, STATEMENT_HEADS)
      // After a body (`if ($c) { … } [$x] = …`) a list; after a name written in braces (`$o->{'a'}[…]`, `${'a'}[…]`) a subscript.
      p(before, '}') -> openOf[before].let { open -> open >= 0 && !(arrow(open - 1) || ps(open - 1, "::") || p(open - 1, '$') || matchArms(open)) }
      else -> true
    }
  }

  private fun property(i: Int, top: Frame) {
    var type: String?
    if (p(i - 1, ',')) type = propertyType
    else {
      var first = i
      var steps = 0
      while (first > 0 && steps++ < 8 && (ident(first - 1) || p(first - 1, '?') || p(first - 1, '|') || p(first - 1, '&'))) first--
      var types = 0
      type = null
      for (k in first until i) {
        if (!ident(k) || modifier(k)) continue
        typeRole(k)
        types++
        type = typeWord(k)
      }
      if (types != 1) type = null
      if (types == 0) type = docs[first]?.vars?.firstOrNull { it.first == null || it.first == w(i) }?.second
    }
    propertyType = type
    declared[i] = true
    add(w(i).substring(1), t[i].start + 1, SymbolKind.FIELD, top.owner, null, type)
  }

  // ---- doc comments

  private fun docOf(tok: Tok): Doc? {
    val stop = minOf(tok.end, tok.start + DOC_MAX)
    var params: HashMap<String, String>? = null
    var result: String? = null
    var vars: ArrayList<Pair<String?, String>>? = null
    var members: ArrayList<DocMember>? = null
    fun spaces(from: Int): Int {
      var k = from
      while (k < stop && (text[k] == ' ' || text[k] == '\t')) k++
      return k
    }
    // A word ends at a space or a bracket, but not inside a generic's `<…>`, which may hold spaces.
    fun word(from: Int): Int {
      var k = from
      var depth = 0
      while (k < stop && k - from < 200) {
        val c = text[k]
        if (c == '<') depth++ else if (c == '>' && depth > 0) depth--
        else if (depth == 0 && (c.isWhitespace() || c == '(')) break
        k++
      }
      return k
    }
    // Looked for inside the comment only: a search that ran on to the end of the text would be done once for every comment.
    fun tag(from: Int): Int {
      var k = from
      while (k < stop && text[k] != '@') k++
      return k
    }
    var at = tag(tok.start)
    while (at < stop) {
      var k = at + 1
      while (k < stop && (text[k] in 'a'..'z' || text[k] == '-')) k++
      val tag = text.substring(at + 1, k)
      if (tag == "property" || tag == "property-read" || tag == "property-write") {
        k = spaces(k)
        val from = k
        k = word(k)
        val type = docType(text.substring(from, k))
        k = spaces(k)
        if (k + 1 < stop && text[k] == '$' && phpNameStart(text[k + 1])) {
          val nameFrom = k + 1
          k += 2
          while (k < stop && phpNamePart(text[k])) k++
          // A name cut at the comment's limit is no name.
          if (k < stop) (members ?: ArrayList<DocMember>().also { members = it }) += DocMember(text.substring(nameFrom, k), nameFrom, SymbolKind.FIELD, type)
        }
      }
      else if (tag == "method") {
        k = spaces(k)
        var from = k
        k = word(k)
        if (text.substring(from, k).equals("static", ignoreCase = true) && spaces(k) < stop && text[spaces(k)] != '(') {
          k = spaces(k)
          from = k
          k = word(k)
        }
        // `@method name(…)` has no result written; `@method Type name(…)` has, its type maybe generic with spaces in it.
        var type: String? = null
        var nameFrom = from
        var nameEnd = k
        if (spaces(k) >= stop || text[spaces(k)] != '(') {
          type = docType(text.substring(from, k))
          nameFrom = spaces(k)
          nameEnd = word(nameFrom)
        }
        val open = spaces(nameEnd)
        if (open < stop && text[open] == '(' && nameEnd > nameFrom && phpNameStart(text[nameFrom]) && (nameFrom until nameEnd).all { phpNamePart(text[it]) }) {
          (members ?: ArrayList<DocMember>().also { members = it }) += DocMember(text.substring(nameFrom, nameEnd), nameFrom, SymbolKind.METHOD, type)
        }
        k = maxOf(k, nameEnd)
      }
      else if (tag == "param" || tag == "var" || tag == "return") {
        while (k < stop && (text[k] == ' ' || text[k] == '\t')) k++
        val from = k
        while (k < stop && !text[k].isWhitespace() && k - from < 200) k++
        val type = docType(text.substring(from, k))
        while (k < stop && (text[k] == ' ' || text[k] == '\t')) k++
        var name: String? = null
        if (k + 1 < stop && text[k] == '$' && phpNameStart(text[k + 1])) {
          val nameFrom = k
          k += 2
          while (k < stop && phpNamePart(text[k])) k++
          name = text.substring(nameFrom, k)
        }
        if (type != null) when (tag) {
          "return" -> if (result == null) result = type
          "var" -> (vars ?: ArrayList<Pair<String?, String>>().also { vars = it }) += name to type
          else -> if (name != null) (params ?: HashMap<String, String>().also { params = it })[name] = type
        }
      }
      at = tag(maxOf(k, at + 1))
    }
    if (params == null && result == null && vars == null && members == null) return null
    return Doc(params ?: emptyMap(), result, vars ?: emptyList(), members ?: emptyList())
  }

  /** The one class a doc comment's type names (`Repo`, `?Repo`, `Repo|null`, `Repo<int>`), or null: no list, no union, none of PHP's own. */
  private fun docType(raw: String): String? {
    var type = raw.removeSuffix("*/").removePrefix("?")
    if ('|' in type) {
      val parts = type.split('|').filter { !it.equals("null", ignoreCase = true) }
      if (parts.size != 1) return null
      type = parts[0]
    }
    type = type.substringBefore('<')
    if (type.isEmpty() || type.endsWith("[]")) return null
    if (!(phpNameStart(type[0]) || type[0] == '\\') || !type.all { phpNamePart(it) || it == '\\' } || type.endsWith("\\")) return null
    val word = type.lowercase()
    return when {
      word in NO_TYPE -> null
      word == "self" || word == "static" || word == "parent" -> word
      else -> type
    }
  }

  // ---- uses

  private fun uses(): List<Use> {
    val out = ArrayList<Use>()
    for (i in 0 until n) {
      val tok = t[i]
      val override = overrides[i]
      if (override != null) {
        out += override
        continue
      }
      if (declared[i]) continue
      if (tok.kind == TokKind.VARIABLE) {
        out += if (ps(i - 1, "::")) Use(w(i), tok.start, chain(i - 1), true, SymbolKind.FIELD) else Use(w(i), tok.start, null, false)
        continue
      }
      if (tok.kind != TokKind.IDENT) continue
      val word = w(i)
      val colons = ps(i - 1, "::")
      if (colons || arrow(i - 1)) {
        if (colons && kw(i, "class")) continue
        val role = if (p(i + 1, '(')) SymbolKind.METHOD else if (colons) SymbolKind.CONSTANT else SymbolKind.FIELD
        out += Use(word, tok.start, chain(i - 1), true, role)
        continue
      }
      val small = lower(i)
      if (small == "self" || small == "static" || small == "parent") {
        if (ps(i + 1, "::") || kw(i - 1, "new") || kw(i - 1, "instanceof")) out += Use(word, tok.start, null, false, SymbolKind.TYPE)
        continue
      }
      if (small in KEYWORDS) continue
      // A named argument is the parameter's name, which belongs to a function not known here.
      if (p(i + 1, ':') && (p(i - 1, '(') || p(i - 1, ','))) continue
      val role = roles[i] ?: when {
        kw(i - 1, "new") || kw(i - 1, "instanceof") || kw(i - 1, "extends") || kw(i - 1, "implements") || kw(i - 1, "insteadof") -> SymbolKind.TYPE
        ps(i + 1, "::") -> SymbolKind.TYPE
        p(i + 1, '(') -> SymbolKind.FUNCTION
        variable(i + 1) -> SymbolKind.TYPE
        else -> SymbolKind.CONSTANT
      }
      val cut = word.lastIndexOf('\\')
      out += if (cut < 0) Use(word, tok.start, null, false, role) else Use(word.substring(cut + 1), tok.start + cut + 1, word.substring(0, cut + 1), true, role)
    }
    return out
  }

  /** What stands before the arrow or the colons at [separator], as written; null when it is not a chain of names and calls. */
  private fun chain(separator: Int): String? {
    var k = separator - 1
    val parts = ArrayList<String>(2)
    while (parts.size < CHAIN_MAX) {
      var call = false
      if (p(k, ')')) {
        val open = openOf[k]
        if (open < 0) return null
        // (new Foo) and (new Foo(…)) in parentheses.
        if (kw(open + 1, "new") && ident(open + 2) && !kw(open + 2, "class") && (open + 3 == k || (p(open + 3, '(') && closed[open + 3] && end[open + 3] == k - 1))) {
          return "new " + w(open + 2) + parts.asReversed().joinToString("")
        }
        call = true
        k = open - 1
      }
      if (ident(k)) {
        val name = if (call) w(k) + "()" else w(k)
        if (arrow(k - 1)) {
          parts += "->$name"
          k -= 2
          continue
        }
        if (ps(k - 1, "::")) {
          parts += "::$name"
          k -= 2
          continue
        }
        val head = if (call && kw(k - 1, "new")) "new " + w(k) else name
        return head + parts.asReversed().joinToString("")
      }
      if (variable(k) && !call) {
        if (ps(k - 1, "::")) {
          parts += "::" + w(k)
          k -= 2
          continue
        }
        return w(k) + parts.asReversed().joinToString("")
      }
      return null
    }
    return null
  }

  private companion object {
    const val USE_MAX = 2_000
    const val DOC_MAX = 20_000
  }
}
