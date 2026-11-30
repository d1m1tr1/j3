package j3.code.go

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
 * Go's declarations, uses and imports from one file's text, by a tolerant parser of j3's own (ruling 2): it follows
 * the tokens and their brackets, never fails on a file that is half-written, and takes time in proportion to the
 * text. It knows no types beyond the names a file states (`var s Store`, `s := &Store{}`, a parameter `s *Store`).
 */
object GoParser : LanguageParser {
  override fun parse(text: String, fileName: String): FileSymbols = try {
    goParse(text)
  }
  catch (_: RuntimeException) {
    // No input is known to get here; if one does, the file is given as broken rather than the click as failed.
    FileSymbols(Lang.GO, null, emptyList(), emptyList(), emptyList(), true)
  }
}

internal fun goParse(text: String): FileSymbols = GoFile(text).parse()

/** The name an import is used under when it has no alias: the last element of its path, without a version. */
internal fun goImportName(path: String): String {
  val parts = path.split('/')
  var last = parts.last()
  if (parts.size > 1 && last.length > 1 && last[0] == 'v' && last.drop(1).all { it.isDigit() }) last = parts[parts.size - 2]
  val version = last.lastIndexOf(".v")
  if (version > 0 && version + 2 < last.length && last.substring(version + 2).all { it.isDigit() }) last = last.substring(0, version)
  return last
}

private const val BLOCK = 0
private const val LITERAL = 1
private const val TYPE_BODY = 2
private const val GROUP = 3
private const val FUNC_BODY = 4
private const val TYPE_DONE = 5
private const val CHAIN_MAX = 8
private const val ELSE_SEARCH = 2_000

/** One open bracket while walking: where it ends, and for a block the end of its scope and the names declared in it. */
private class Frame(val kind: Int, val close: Int, val scopeEnd: Int, val litType: String?, val elemType: String?, var names: HashSet<String>?) {
  /** For the body of a function literal: the header that was open around it, taken up again when the body ends. */
  var outer: HeaderState? = null
}

private class HeaderState(val depth: Int, val decls: ArrayList<Int>, val names: HashSet<String>?)

private class GoFile(private val text: String) {
  private val lexed = goLex(text)
  private val t: List<Tok> = lexed.tokens.filter { it.kind != TokKind.COMMENT }
  private val n = t.size

  /** For an opening bracket: the index of its closer, or of the token at which it was cut off (then [closed] is false). */
  private val end = IntArray(n) { -1 }
  private val closed = BooleanArray(n)

  /** For every token: the index of the end of statement that follows it at its own depth (groups are stepped over), or [n]. */
  private val stmtEnd = IntArray(n + 1)
  private var broken = lexed.open
  private val lines = Lines(text)
  private val decls = ArrayList<Decl>()
  private val imports = ArrayList<Import>()

  /** Tokens that declare a name, or are otherwise no use of one. */
  private val declared = BooleanArray(n)

  /** Keys of composite literals: the token to the literal's type, "" when that is not known. */
  private val keyOf = HashMap<Int, String>()
  private val braceKind = HashMap<Int, Int>()
  private val bodyNames = HashMap<Int, HashSet<String>>()
  private var unit: String? = null

  private fun p(i: Int, c: Char): Boolean = i in 0 until n && t[i].kind == TokKind.PUNCT && t[i].end - t[i].start == 1 && text[t[i].start] == c
  private fun ps(i: Int, s: String): Boolean = i in 0 until n && t[i].kind == TokKind.PUNCT && t[i].end - t[i].start == s.length && text.startsWith(s, t[i].start)
  private fun w(i: Int): String = text.substring(t[i].start, t[i].end)
  private fun kw(i: Int, s: String): Boolean = i in 0 until n && t[i].kind == TokKind.IDENT && t[i].end - t[i].start == s.length && text.startsWith(s, t[i].start)
  private fun name(i: Int): Boolean = i in 0 until n && t[i].kind == TokKind.IDENT && !goKeyword(w(i))
  private fun semi(i: Int): Boolean = i >= n || t[i].kind == TokKind.SEMI
  private fun string(i: Int): Boolean = i in 0 until n && t[i].kind == TokKind.STRING
  private fun opener(i: Int): Boolean = p(i, '(') || p(i, '[') || p(i, '{')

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
    return FileSymbols(Lang.GO, unit, decls, uses(), imports, broken)
  }

  /**
   * Pairs the brackets. A closer that fits no open bracket is passed over; a bracket left open ends at the end of
   * the text, or at the next declaration that starts a line, which is where a half-written function ends in practice.
   */
  private fun match() {
    val stack = IntArray(n)
    var top = 0
    val counts = IntArray(3)
    fun slot(c: Char): Int = when (c) { '(', ')' -> 0; '[', ']' -> 1; else -> 2 }
    for (i in 0 until n) {
      val tok = t[i]
      if (tok.kind == TokKind.IDENT && top > 0 && (tok.start == 0 || text[tok.start - 1] == '\n') &&
          (kw(i, "func") || kw(i, "type") || kw(i, "var") || kw(i, "const") || kw(i, "import"))) {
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
              counts[slot(c)]--
            }
          }
        }
      }
    }
    if (top > 0) broken = true
    while (top > 0) end[stack[--top]] = n
    stmtEnd[n] = n
    for (i in n - 1 downTo 0) stmtEnd[i] = if (semi(i)) i else if (opener(i)) stmtEnd[minOf(n, after(i))] else stmtEnd[i + 1]
  }

  private fun declare(i: Int, kind: SymbolKind, owner: String?, scope: IntRange?, type: String?) {
    declared[i] = true
    val name = w(i)
    if (name == "_") return
    add(name, t[i].start, kind, owner, scope, type)
  }

  private fun add(name: String, start: Int, kind: SymbolKind, owner: String?, scope: IntRange?, type: String?) {
    decls += Decl(name, kind, owner, start, lines.lineOf(start), scope, scope == null && name[0].isUpperCase(), lines.head(start), type)
  }

  /** The named type that starts at [i], without pointers and type arguments: `Store`, `store.Store`; null for any other type. */
  private fun typeName(i: Int): String? {
    var j = i
    if (ps(j, "...")) j++
    var stars = 0
    while (p(j, '*') && stars++ < 4) j++
    if (!name(j)) return null
    return if (p(j + 1, '.') && name(j + 2)) w(j) + "." + w(j + 2) else w(j)
  }

  /** The type a value gets from what stands right of `:=` or `=`, where that names it: `T{…}`, `&T{…}`, `new(T)`. */
  private fun valueType(i: Int): String? {
    var j = i
    if (p(j, '&')) j++
    if (!name(j)) return null
    if (w(j) == "new" && p(j + 1, '(')) return typeName(j + 2)
    val named = typeName(j) ?: return null
    val brace = if ('.' in named) j + 3 else j + 1
    return if (p(brace, '{') && t[brace].start == t[brace - 1].end) named else null
  }

  /** The index after the statement or spec that holds [from]: past its end of statement, never beyond [stop]. */
  private fun skipSpec(from: Int, stop: Int): Int = minOf(stop, stmtEnd[minOf(from, n)]) + 1

  /** The offset at which the statement that holds token [i] ends: from there on a name it declares is seen. */
  private fun stmtOffset(i: Int): Int = stmtEnd[minOf(maxOf(i, 0), n)].let { if (it < n) t[it].start else text.length }

  // ---- the walk: declarations are found and marked; uses are read off afterwards.

  private fun walk() {
    val stack = ArrayList<Frame>()
    // The blocks among the open frames, innermost last: asked for at every name, so not searched for in the stack.
    val blocks = ArrayList<Frame>()
    // The depth at which the header of an if, for or switch is open, or -1; and what was declared in it.
    var header = -1
    var headerDecls = ArrayList<Int>()
    var headerNames: HashSet<String>? = null
    var lastClosed = -1
    var lastClosedKind = -1
    var i = 0
    while (i < n) {
      while (stack.isNotEmpty() && stack.last().close <= i) {
        val gone = stack.removeLast()
        if (gone.kind == BLOCK) blocks.removeLast()
        gone.outer?.let {
          header = it.depth
          headerDecls = it.decls
          headerNames = it.names
        }
        lastClosed = gone.close
        lastClosedKind = gone.kind
      }
      if (header > stack.size) header = -1
      val tok = t[i]
      if (tok.kind == TokKind.IDENT) {
        val block = blocks.lastOrNull()
        when {
          kw(i, "package") -> if (name(i + 1)) {
            if (unit == null) unit = w(i + 1)
            declared[i + 1] = true
          }
          kw(i, "import") -> if (stack.isEmpty()) importDecl(i + 1)
          kw(i, "const") -> valueDecl(i + 1, SymbolKind.CONSTANT, block)
          kw(i, "var") -> valueDecl(i + 1, SymbolKind.VARIABLE, block)
          kw(i, "type") -> typeDecl(i + 1, block)
          kw(i, "func") -> funcDecl(i, stack.isEmpty())
          kw(i, "if") || kw(i, "for") || kw(i, "switch") || kw(i, "select") -> {
            header = stack.size
            headerDecls.clear()
            headerNames = null
          }
          else -> {
            val top = stack.lastOrNull()
            if (top != null && top.kind == LITERAL && top.close > i && p(i + 1, ':') && (p(i - 1, '{') || p(i - 1, ',')) && name(i)) {
              // Whether the type is a struct is not known here: the rules look, and `T{}` tells them it is a key.
              if (top.litType != null) keyOf[i] = top.litType + "{}"
              else if (top.elemType == null) keyOf[i] = ""
            }
            else if (top != null && top.kind == BLOCK && p(i + 1, ':') && name(i) && (i == 0 || semi(i - 1) || p(i - 1, '{') || p(i - 1, '}'))) {
              declared[i] = true  // a label: its own kind of name, never a use of a value
            }
          }
        }
      }
      else if (tok.kind == TokKind.PUNCT) {
        if (ps(i, ":=")) {
          val inHeader = header == stack.size
          if (inHeader && headerNames == null) headerNames = HashSet()
          shortDecl(i, blocks.lastOrNull(), if (inHeader) headerNames else null, if (inHeader) headerDecls else null)
        }
        else if (p(i, '(') || p(i, '[')) stack += Frame(GROUP, end[i], 0, null, null, null)
        else if (p(i, '{')) {
          val registered = braceKind[i]
          val top = stack.lastOrNull()
          val tight = i > 0 && t[i - 1].end == tok.start
          val afterType = lastClosed == i - 1 && lastClosedKind == TYPE_BODY
          val nested = top != null && top.kind == LITERAL && (p(i - 1, '{') || p(i - 1, ',') || p(i - 1, ':'))
          val looksLiteral = name(i - 1) || p(i - 1, ']') || afterType
          // In a header Go itself reads `x {` and `T {` as the body; only a literal of a slice, array or map type can stand there bare.
          val bracketed = afterType || (name(i - 1) && bracketBefore(i - 1))
          when {
            registered == FUNC_BODY -> Frame(BLOCK, end[i], endOffset(i), null, null, bodyNames[i] ?: HashSet()).let {
              if (header >= 0) {
                // Handed over, not copied: a header full of names around many literals stays in proportion.
                it.outer = HeaderState(header, headerDecls, headerNames)
                header = -1
                headerDecls = ArrayList()
                headerNames = null
              }
              stack += it
              blocks += it
            }
            registered == TYPE_DONE -> stack += Frame(TYPE_BODY, end[i], 0, null, null, null)
            kw(i - 1, "struct") -> {
              structFields(i, null, emptySet())
              stack += Frame(TYPE_BODY, end[i], 0, null, null, null)
            }
            kw(i - 1, "interface") -> {
              interfaceMethods(i, null)
              stack += Frame(TYPE_BODY, end[i], 0, null, null, null)
            }
            nested -> stack += Frame(LITERAL, end[i], 0, top?.elemType, null, null)
            header == stack.size && !(tight && bracketed) -> {
              val scopeEnd = chainEnd(i)
              for (index in headerDecls) decls[index] = decls[index].let {
                val first = minOf(it.scope?.first ?: it.start, tok.start)
                it.copy(scope = first..maxOf(first, scopeEnd))
              }
              headerDecls.clear()
              Frame(BLOCK, end[i], endOffset(i), null, null, HashSet()).let { stack += it; blocks += it }
              headerNames = null
              header = -1
            }
            looksLiteral -> stack += literalFrame(i)
            else -> Frame(BLOCK, end[i], endOffset(i), null, null, HashSet()).let { stack += it; blocks += it }
          }
        }
      }
      i++
    }
  }

  /** Whether the type name at [i] (`T` or `pkg.T`, a `*` before it) follows a closing bracket: `[]T`, `map[K]T`. */
  private fun bracketBefore(i: Int): Boolean {
    var before = if (p(i - 1, '.') && name(i - 2)) i - 3 else i - 1
    if (p(before, '*')) before--
    return p(before, ']')
  }

  /** The frame of the composite literal whose brace is at [i]: the type its keys are fields of, or the type of its elements. */
  private fun literalFrame(i: Int): Frame {
    var type: String? = null
    var before = i - 1
    if (name(i - 1)) {
      if (p(i - 2, '.') && name(i - 3)) {
        type = w(i - 3) + "." + w(i - 1)
        before = i - 4
      }
      else {
        type = w(i - 1)
        before = i - 2
      }
      if (p(before, '*')) before--
    }
    // `[]T{`, `[4]T{`, `map[K]T{`: the keys are indexes or map keys, the elements are T.
    val ofElements = type != null && p(before, ']')
    return Frame(LITERAL, end[i], 0, if (ofElements) null else type, if (ofElements) type else null, null)
  }

  /** Where the scope of a name declared in a header ends: the end of its block, and of the else blocks that follow it. */
  private fun chainEnd(brace: Int): Int {
    var e = brace
    var guard = 0
    while (guard++ < 64 && closed[e] && kw(end[e] + 1, "else")) {
      var j = end[e] + 2
      // Steps are counted, not tokens: a group or a function literal is one step however long it is.
      var steps = 0
      while (j < n && steps++ < ELSE_SEARCH && !(p(j, '{') && !(t[j - 1].end == t[j].start && name(j - 1) && bracketBefore(j - 1)))) {
        j = if (kw(j, "func")) afterLiteral(j) else if (opener(j)) after(j) else j + 1
      }
      if (j >= n || !p(j, '{')) break
      e = j
    }
    return endOffset(e)
  }

  /** The index after the function literal whose `func` is at [i]: past its body, which is no body of the statement around it. */
  private fun afterLiteral(i: Int): Int {
    var k = i + 1
    var steps = 0
    while (k < n && steps++ < ELSE_SEARCH) {
      if ((kw(k, "struct") || kw(k, "interface")) && p(k + 1, '{')) k = after(k + 1)
      else if (p(k, '{')) return after(k)
      else if (semi(k)) return k
      else k = if (opener(k)) after(k) else k + 1
    }
    return k
  }

  private fun shortDecl(at: Int, block: Frame?, headerNames: HashSet<String>?, headerDecls: ArrayList<Int>?) {
    if (block == null && headerNames == null) return
    val found = ArrayList<Int>()
    var j = at - 1
    while (name(j) && found.size < 16) {
      found += j
      if (p(j - 1, ',')) j -= 2
      else {
        j--
        break
      }
    }
    if (found.isEmpty() || p(j, '.')) return
    val names = headerNames ?: block?.names ?: return
    val scopeEnd = block?.scopeEnd ?: text.length
    val type = if (found.size == 1) valueType(at + 1) else null
    // Seen from the end of its statement on, so the right side still means what the name meant before.
    val seenFrom = minOf(stmtOffset(at), maxOf(scopeEnd, t[at].end))
    for (index in found.asReversed()) {
      val name = w(index)
      if (name == "_") {
        declared[index] = true
        continue
      }
      if (!names.add(name)) continue
      declare(index, SymbolKind.VARIABLE, null, seenFrom..maxOf(seenFrom, scopeEnd), type)
      headerDecls?.add(decls.size - 1)
    }
  }

  private fun importDecl(i: Int) {
    if (p(i, '(')) {
      var j = i + 1
      val stop = end[i]
      while (j < stop) j = importSpec(j)
    }
    else importSpec(i)
  }

  private fun importSpec(j: Int): Int {
    var k = j
    var alias: String? = null
    var aliasAt = -1
    if (name(k)) {
      alias = w(k)
      aliasAt = k
      k++
    }
    else if (p(k, '.')) {
      alias = "."
      k++
    }
    if (!string(k)) return k + 1
    val path = text.substring(t[k].start, t[k].end).trim('"', '`')
    val start = if (aliasAt >= 0) t[aliasAt].start else t[k].start
    imports += Import(alias, path, emptyMap(), start)
    if (aliasAt >= 0) declared[aliasAt] = true
    val local = when (alias) {
      null -> goImportName(path)
      "_", "." -> null
      else -> alias
    }
    if (!local.isNullOrEmpty()) decls += Decl(local, SymbolKind.IMPORT, null, start, lines.lineOf(start), null, false, lines.head(start), null)
    return k + 1
  }

  private fun scopeFrom(i: Int, block: Frame?): IntRange? = if (block == null) null else t[i].start..maxOf(t[i].start, block.scopeEnd)

  private fun valueDecl(i: Int, kind: SymbolKind, block: Frame?) {
    if (p(i, '(')) {
      var j = i + 1
      val stop = end[i]
      while (j < stop) j = valueSpec(j, stop, kind, block)
    }
    else if (name(i)) valueSpec(i, n, kind, block)
  }

  private fun valueSpec(j: Int, stop: Int, kind: SymbolKind, block: Frame?): Int {
    val names = ArrayList<Int>()
    var k = j
    while (k < stop && name(k)) {
      names += k
      if (p(k + 1, ',')) k += 2
      else {
        k++
        break
      }
    }
    if (names.isEmpty()) return skipSpec(j, stop)
    val type = when {
      k >= stop || semi(k) -> null
      p(k, '=') -> if (names.size == 1) valueType(k + 1) else null
      else -> typeName(k)
    }
    val seenFrom = stmtOffset(k)
    for (index in names) {
      declare(index, kind, null, if (block == null) null else minOf(seenFrom, block.scopeEnd).let { it..maxOf(it, block.scopeEnd) }, type)
      block?.names?.add(w(index))
    }
    return skipSpec(k, stop)
  }

  private fun typeDecl(i: Int, block: Frame?) {
    if (p(i, '(')) {
      var j = i + 1
      val stop = end[i]
      while (j < stop) j = typeSpec(j, stop, block)
    }
    else if (name(i)) typeSpec(i, n, block)
  }

  private fun typeParameters(open: Int): Boolean =
    name(open + 1) && (name(open + 2) || p(open + 2, ',') || p(open + 2, '~') || p(open + 2, '[') || kw(open + 2, "interface") ||
                       kw(open + 2, "func") || kw(open + 2, "map") || kw(open + 2, "chan"))

  private fun typeSpec(j: Int, stop: Int, block: Frame?): Int {
    if (!name(j)) return skipSpec(j, stop)
    var k = j + 1
    var parameters = -1
    if (p(k, '[') && typeParameters(k)) {
      parameters = k
      k = after(k)
    }
    if (p(k, '=')) k++
    val owner = w(j)
    val scope = scopeFrom(j, block)
    val own = if (parameters >= 0) parameterNames(parameters).mapTo(HashSet()) { w(it.first) } else emptySet()
    when {
      kw(k, "struct") && p(k + 1, '{') -> {
        declare(j, SymbolKind.TYPE, null, scope, null)
        structFields(k + 1, if (scope == null) owner else null, own)
        braceKind[k + 1] = TYPE_DONE
      }
      kw(k, "interface") && p(k + 1, '{') -> {
        declare(j, SymbolKind.INTERFACE, null, scope, null)
        interfaceMethods(k + 1, if (scope == null) owner else null)
        braceKind[k + 1] = TYPE_DONE
      }
      else -> declare(j, SymbolKind.TYPE, null, scope, typeName(k)?.takeIf { it !in own })
    }
    val next = skipSpec(k, stop)
    if (parameters >= 0) {
      val last = minOf(n, next) - 1
      val within = t[j].start..maxOf(t[j].start, if (last >= 0) t[last].end else text.length)
      for ((index, _) in parameterNames(parameters)) declare(index, SymbolKind.TYPE, null, within, null)
    }
    return next
  }

  /** [own] are the type's own type parameters: a field of such a type has no type that can be named. */
  private fun structFields(open: Int, owner: String?, own: Set<String>) {
    var j = open + 1
    val stop = end[open]
    while (j < stop) {
      if (semi(j)) {
        j++
        continue
      }
      var first = j
      if (p(first, '*')) first++
      if (name(first)) {
        val names = ArrayList<Int>()
        var k = first
        while (k < stop && name(k)) {
          names += k
          if (p(k + 1, ',')) k += 2
          else {
            k++
            break
          }
        }
        val alone = k >= stop || semi(k) || string(k)
        val qualified = p(k, '.') && name(k + 1)
        val generic = p(k, '[') && closed[k] && !p(k + 1, ']') && after(k).let { it >= stop || semi(it) || string(it) }
        if (names.size == 1 && (alone || qualified || generic || first != j)) {
          // An embedded type: a field under the type's own name, and a use of the type as well.
          if (owner != null) {
            val at = if (qualified) k + 1 else first
            if (qualified || w(first) !in own) add(w(at), t[at].start, SymbolKind.FIELD, owner, null, if (qualified) w(first) + "." + w(at) else w(first))
          }
        }
        else {
          val type = typeName(k)?.takeIf { it !in own }
          for (index in names) if (owner != null) declare(index, SymbolKind.FIELD, owner, null, type) else declared[index] = true
        }
      }
      j = skipSpec(j, stop)
    }
  }

  private fun interfaceMethods(open: Int, owner: String?) {
    var j = open + 1
    val stop = end[open]
    while (j < stop) {
      if (semi(j)) {
        j++
        continue
      }
      val next = skipSpec(j, stop)
      if (name(j) && p(j + 1, '(')) {
        if (owner != null) declare(j, SymbolKind.METHOD, owner, null, null) else declared[j] = true
        val last = minOf(n, next) - 1
        val within = t[j].start..maxOf(t[j].start, t[maxOf(j, last)].end)
        for ((index, type) in parameterNames(j + 1)) declare(index, SymbolKind.PARAMETER, null, within, type)
        val results = after(j + 1)
        if (p(results, '(')) for ((index, type) in parameterNames(results)) declare(index, SymbolKind.PARAMETER, null, within, type)
      }
      else if (owner != null && name(j)) {
        // An embedded interface, alone on its line (`Reader`, `io.Closer`, `Set[T]`): as a struct's embedded type, and a use of it too.
        val qualified = p(j + 1, '.') && name(j + 2)
        val last = if (qualified) j + 2 else j
        val rest = if (p(last + 1, '[') && closed[last + 1]) after(last + 1) else last + 1
        if (rest >= stop || semi(rest)) add(w(last), t[last].start, SymbolKind.FIELD, owner, null, if (qualified) w(j) + "." + w(last) else w(j))
      }
      j = next
    }
  }

  /**
   * The names a parameter list declares, each with its type's name: in Go either every parameter has a name or none
   * has, and `a, b int` gives both the type of the last.
   */
  private fun parameterNames(open: Int): List<Pair<Int, String?>> {
    val stop = end[open]
    val groups = ArrayList<IntArray>()
    var a = open + 1
    var k = a
    while (k < stop) {
      if (p(k, ',')) {
        if (k > a) groups += intArrayOf(a, k)
        a = k + 1
        k++
      }
      else k = if (opener(k)) after(k) else k + 1
    }
    if (a < stop) groups += intArrayOf(a, stop)
    fun named(g: IntArray): Boolean = name(g[0]) && g[1] - g[0] >= 2 && !p(g[0] + 1, '.') && !semi(g[0] + 1)
    if (groups.none { named(it) }) return emptyList()
    val out = ArrayList<Pair<Int, String?>>()
    var type: String? = null
    for (g in groups.asReversed()) {
      if (named(g)) {
        type = typeName(g[0] + 1)
        out += g[0] to type
      }
      else if (name(g[0]) && (g[1] - g[0] == 1 || semi(g[0] + 1))) out += g[0] to type
    }
    out.reverse()
    return out
  }

  private fun receiverType(open: Int): String? {
    var j = open + 1
    if (name(j) && (name(j + 1) || p(j + 1, '*'))) j++
    var stars = 0
    while (p(j, '*') && stars++ < 4) j++
    return if (name(j)) w(j) else null
  }

  private fun funcDecl(i: Int, topLevel: Boolean) {
    var k = i + 1
    var owner: String? = null
    var receiver = -1
    var nameAt = -1
    if (topLevel) {
      if (p(k, '(') && closed[k] && name(after(k)) && (p(after(k) + 1, '(') || p(after(k) + 1, '['))) {
        receiver = k
        owner = receiverType(k)
        nameAt = after(k)
        k = nameAt + 1
      }
      else if (name(k)) {
        nameAt = k
        k++
      }
    }
    var typeParams = -1
    if (nameAt >= 0 && p(k, '[')) {
      typeParams = k
      k = after(k)
    }
    val kind = if (receiver >= 0) SymbolKind.METHOD else SymbolKind.FUNCTION
    if (!p(k, '(')) {
      if (nameAt >= 0) declare(nameAt, kind, owner, null, null)
      return
    }
    val params = k
    k = after(k)
    var results = -1
    if (p(k, '(')) {
      results = k
      k = after(k)
    }
    else {
      var guard = 0
      while (k < n && !semi(k) && !p(k, '{') && guard++ < 64) {
        if ((kw(k, "struct") || kw(k, "interface")) && p(k + 1, '{')) k = after(k + 1)
        else if (p(k, '(') || p(k, '[')) k = after(k)
        else if (t[k].kind == TokKind.PUNCT && !p(k, '*') && !p(k, '.') && !ps(k, "<-")) break
        else k++
      }
    }
    val body = if (p(k, '{')) k else -1
    val scopeEnd = if (body >= 0) endOffset(body) else if (k in 1..n) t[k - 1].end else text.length
    val scope = t[i].start..maxOf(t[i].start, scopeEnd)
    if (nameAt >= 0) declare(nameAt, kind, owner, null, null)
    val names = HashSet<String>()
    for (group in intArrayOf(receiver, typeParams, params, results)) {
      if (group < 0) continue
      for ((index, type) in parameterNames(group)) {
        declare(index, if (group == typeParams) SymbolKind.TYPE else SymbolKind.PARAMETER, null, scope, type)
        names += w(index)
      }
    }
    if (body >= 0) {
      braceKind[body] = FUNC_BODY
      bodyNames[body] = names
    }
  }

  // ---- uses

  private fun uses(): List<Use> {
    val out = ArrayList<Use>()
    for (i in 0 until n) {
      val tok = t[i]
      if (tok.kind != TokKind.IDENT || declared[i]) continue
      val name = w(i)
      if (name == "_" || goKeyword(name)) continue
      if (kw(i - 1, "break") || kw(i - 1, "continue") || kw(i - 1, "goto")) continue
      val key = keyOf[i]
      out += when {
        key != null -> Use(name, tok.start, key.ifEmpty { null }, true)
        p(i - 1, '.') -> Use(name, tok.start, chain(i), true)
        else -> Use(name, tok.start, null, false)
      }
    }
    return out
  }

  /** The plain names before the dot before [i], joined by dots; null when something else stands there. */
  private fun chain(i: Int): String? {
    var j = i - 2
    if (!name(j)) return null
    val parts = ArrayList<String>(2)
    parts += w(j)
    while (p(j - 1, '.')) {
      if (!name(j - 2) || parts.size >= CHAIN_MAX) return null
      j -= 2
      parts += w(j)
    }
    return if (parts.size == 1) parts[0] else parts.asReversed().joinToString(".")
  }
}
