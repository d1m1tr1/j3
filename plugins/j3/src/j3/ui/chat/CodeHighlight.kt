package j3.ui.chat

/** A stretch of a code block that is drawn in a colour of its own: `0xAARRGGBB`, and whether it is bold or italic. */
data class Span(val start: Int, val end: Int, val color: Int, val bold: Boolean, val italic: Boolean)

/** One token as a highlighter gives it. [color] is null where the highlighter names none. */
data class CodeToken(val start: Int, val end: Int, val color: Int?, val bold: Boolean, val italic: Boolean)

/** Where the tokens of a text come from, for the file name that stands for its language. Null: there are none. */
fun interface CodeTokens {
  fun tokens(text: String, fileName: String): List<CodeToken>?
}

/** A block larger than this is drawn plain. */
const val HIGHLIGHT_MAX_LINES = 2000
const val HIGHLIGHT_MAX_CHARS = 200_000

/** A line longer than this is never given to a highlighter: a grammar can hang on minified code. */
const val HIGHLIGHT_MAX_LINE = 5000

/** While a block arrives its colours are worked out again at most this often, in milliseconds. */
const val HIGHLIGHT_EVERY_MS = 150L

private const val WORD_LIMIT = 24

/** The words after a fence that mean no language. */
private val PLAIN_WORDS = setOf("console", "text", "plain", "txt", "plaintext", "output", "none", "nohighlight")

/** The words whose file is not `a.<word>`. */
private val FILE_OF_WORD = mapOf(
  "typescript" to "a.ts", "javascript" to "a.js", "node" to "a.js", "py" to "a.py", "python" to "a.py", "python3" to "a.py",
  "sh" to "a.sh", "bash" to "a.sh", "zsh" to "a.sh", "shell" to "a.sh", "yaml" to "a.yml", "kotlin" to "a.kt", "kts" to "a.kts",
  "rust" to "a.rs", "golang" to "a.go", "c++" to "a.cpp", "cc" to "a.cpp", "cxx" to "a.cpp", "c#" to "a.cs", "csharp" to "a.cs",
  "objc" to "a.m", "objective-c" to "a.m", "objectivec" to "a.m", "dockerfile" to "Dockerfile", "docker" to "Dockerfile",
  "make" to "Makefile", "makefile" to "Makefile", "patch" to DIFF_FILE, "ruby" to "a.rb", "markdown" to "a.md",
  "powershell" to "a.ps1", "terraform" to "a.tf", "perl" to "a.pl", "haskell" to "a.hs", "elixir" to "a.ex", "erlang" to "a.erl",
  "f#" to "a.fs", "fsharp" to "a.fs", "clojure" to "a.clj", "julia" to "a.jl", "latex" to "a.tex", "batch" to "a.bat",
  "starlark" to "a.bzl", "dotenv" to ".env", "env" to ".env", "razor" to "a.cshtml", "blade" to "a.blade.php",
  "jinja2" to "a.jinja", "j2" to "a.jinja", "django" to "a.jinja", "ps1" to "a.ps1", "pwsh" to "a.ps1", "gql" to "a.graphql",
  "protobuf" to "a.proto", "nginx" to "nginx.conf", "jade" to "a.pug", "ocaml" to "a.ml", "solidity" to "a.sol", "jsonl" to "a.jsonl",
  "hs" to "a.hs", "proto3" to "a.proto", "rhtml" to "a.erb",
)

/** The names of languages as people write them, by the file that stands for the language. */
private val LABEL_OF_FILE = mapOf(
  "a.ts" to "TypeScript", "a.tsx" to "TSX", "a.js" to "JavaScript", "a.jsx" to "JSX", "a.py" to "Python", "a.sh" to "Shell",
  "a.yml" to "YAML", "a.kt" to "Kotlin", "a.kts" to "Kotlin", "a.rs" to "Rust", "a.go" to "Go", "a.cpp" to "C++", "a.c" to "C",
  "a.h" to "C", "a.cs" to "C#", "a.m" to "Objective-C", "Dockerfile" to "Dockerfile", "Makefile" to "Makefile", "a.diff" to "Diff",
  "a.json" to "JSON", "a.jsonc" to "JSONC", "a.json5" to "JSON5", "a.html" to "HTML", "a.css" to "CSS", "a.scss" to "SCSS",
  "a.less" to "Less", "a.sql" to "SQL", "a.xml" to "XML", "a.md" to "Markdown", "a.mdx" to "MDX", "a.java" to "Java",
  "a.swift" to "Swift", "a.rb" to "Ruby", "a.php" to "PHP", "a.toml" to "TOML", "a.lua" to "Lua", "a.dart" to "Dart",
  "a.ps1" to "PowerShell", "a.tf" to "Terraform", "a.hcl" to "HCL", "a.pl" to "Perl", "a.r" to "R", "a.scala" to "Scala",
  "a.hs" to "Haskell", "a.ex" to "Elixir", "a.erl" to "Erlang", "a.fs" to "F#", "a.clj" to "Clojure", "a.jl" to "Julia",
  "a.tex" to "LaTeX", "a.bat" to "Batch", "a.groovy" to "Groovy", "a.gradle" to "Gradle", "a.vue" to "Vue", "a.ini" to "INI",
  "a.graphql" to "GraphQL", "a.proto" to "Protocol Buffers", "a.zig" to "Zig", "a.cmake" to "CMake", "a.bzl" to "Starlark",
  "a.bazel" to "Bazel", ".env" to ".env", "nginx.conf" to "Nginx", "a.svelte" to "Svelte", "a.astro" to "Astro", "a.cshtml" to "Razor",
  "a.razor" to "Razor", "a.blade.php" to "Blade", "a.twig" to "Twig", "a.erb" to "ERB", "a.jinja" to "Jinja",
  "a.handlebars" to "Handlebars", "a.hbs" to "Handlebars", "a.pug" to "Pug", "a.yaml" to "YAML",
  "a.ml" to "OCaml", "a.nix" to "Nix", "a.sol" to "Solidity", "a.csv" to "CSV", "a.exs" to "Elixir", "a.mjs" to "JavaScript",
  "a.cjs" to "JavaScript", "a.mts" to "TypeScript", "a.cts" to "TypeScript", "a.vb" to "Visual Basic", "a.jsonl" to "JSON Lines",
  "a.bash" to "Shell", "a.zsh" to "Shell", "a.htm" to "HTML", "a.hpp" to "C++", "a.cc" to "C++",
  "a.sc" to "Scala", "a.sbt" to "sbt", "a.eex" to "EEx", "a.heex" to "HEEx", "a.leex" to "EEx", "a.mli" to "OCaml",
)

/** The first word of what stands after a fence, in small letters. Empty when there is none. */
private fun fenceWord(fence: String): String = fence.trim().takeWhile { !it.isWhitespace() && it != ',' && it != '{' }.lowercase()

/**
 * The file name that stands for the language named after a fence, for the platform to pick a highlighter by; null
 * for no language. Only the first word counts. A word j3 does not know is tried as an extension. The name is made
 * of the word only when the word is letters, digits, `+`, `#`, `-` or `_`: a path, or anything odd, names nothing,
 * and no file is ever looked for.
 */
fun languageFor(fence: String): String? {
  val word = fenceWord(fence)
  if (word.isEmpty() || word.length > WORD_LIMIT || word in PLAIN_WORDS) return null
  if (!word.all { it in 'a'..'z' || it in '0'..'9' || it == '+' || it == '#' || it == '-' || it == '_' }) return null
  FILE_OF_WORD[word]?.let { return it }
  if (word == "diff") return DIFF_FILE
  // Past the table only letters and digits make an extension.
  return if (word.all { it in 'a'..'z' || it in '0'..'9' }) "a.$word" else null
}

/**
 * What the head of a block says its language is: its name where j3 has one, else the word as written; `Text` for
 * none. A `mermaid` block says `diagram` and a `math` block `math`: they are shown as their source for now.
 */
fun languageLabel(fence: String): String {
  SOURCE_LABELS[fenceWord(fence)]?.let { return it }
  val file = languageFor(fence) ?: return "Text"
  return LABEL_OF_FILE[file] ?: fenceWord(fence)
}

/** The name of the language of the file name [file] stands for, where j3 has one. */
fun fileLabel(file: String): String? = LABEL_OF_FILE[file]

/** The blocks that are drawn as pictures on GitHub, shown as their source here, by their word. */
private val SOURCE_LABELS = mapOf("mermaid" to "diagram", "math" to "math")

/** Whether a block is small enough to be highlighted at all. */
fun highlightable(code: String): Boolean {
  if (code.length > HIGHLIGHT_MAX_CHARS) return false
  var lines = 1
  for (char in code) if (char == '\n' && ++lines > HIGHLIGHT_MAX_LINES) return false
  return true
}

/**
 * A text as it is given to a highlighter: [text] is the code without the content of its lines that are too long.
 * [cutAt] are the places in [text] where something was taken out, in order, and [cutLength] how much.
 */
class LexedText(val text: String, private val cutAt: IntArray, private val cutLength: IntArray) {
  /** Where the stretch from [start] to [end] of [text] lies in the code. A stretch does not begin in what was taken out. */
  fun original(start: Int, end: Int): Pair<Int, Int> {
    var from = start
    var to = end
    for (index in cutAt.indices) {
      if (cutAt[index] <= start) from += cutLength[index]
      if (cutAt[index] < end) to += cutLength[index]
    }
    return from to to
  }
}

/** [code] without the content of each line longer than [HIGHLIGHT_MAX_LINE]; the line breaks all stay. */
fun withoutLongLines(code: String): LexedText {
  var text: StringBuilder? = null
  val at = ArrayList<Int>()
  val lengths = ArrayList<Int>()
  var lineStart = 0
  while (lineStart <= code.length) {
    val lineEnd = code.indexOf('\n', lineStart).let { if (it < 0) code.length else it }
    // The line without what ends it: `\r\n` is a line break as a whole, and stays.
    val contentEnd = if (lineEnd > lineStart && lineEnd < code.length && code[lineEnd - 1] == '\r') lineEnd - 1 else lineEnd
    if (contentEnd - lineStart > HIGHLIGHT_MAX_LINE) {
      val builder = text ?: StringBuilder(code.length).also { text = it }
      // What stands before this line and was not copied yet.
      builder.append(code, copiedTo(lengths, builder.length), lineStart)
      at += builder.length
      lengths += contentEnd - lineStart
    }
    lineStart = lineEnd + 1
  }
  val builder = text ?: return LexedText(code, IntArray(0), IntArray(0))
  builder.append(code, copiedTo(lengths, builder.length), code.length)
  return LexedText(builder.toString(), at.toIntArray(), lengths.toIntArray())
}

/** The place in the code up to which a text of [length] characters, with these cuts in it, has been copied. */
private fun copiedTo(lengths: List<Int>, length: Int): Int = length + lengths.sum()

/**
 * The spans to draw for [tokens] of [lexed]: only tokens that differ from plain text in [defaultColor], neighbours
 * that look the same joined, each put where it lies in the code.
 */
fun spansOf(tokens: List<CodeToken>, lexed: LexedText, defaultColor: Int): List<Span> {
  val spans = ArrayList<Span>()
  var lastEnd = -1
  for (token in tokens) {
    if (token.start < 0 || token.end > lexed.text.length || token.start >= token.end) continue
    val color = token.color ?: defaultColor
    if (color == defaultColor && !token.bold && !token.italic) continue
    val last = spans.lastOrNull()
    val (start, end) = lexed.original(token.start, token.end)
    if (last != null && lastEnd == token.start && last.color == color && last.bold == token.bold && last.italic == token.italic) {
      spans[spans.size - 1] = last.copy(end = end)
    }
    else {
      spans += Span(start, end, color, token.bold, token.italic)
    }
    lastEnd = token.end
  }
  return spans
}

/**
 * The spans of [code] as the language of [fileName] colours it; empty for a block over the limits, for a language
 * with no highlighter, and when the highlighter fails. Not for the UI thread: [source] reads the whole text.
 */
fun highlightSpans(code: String, fileName: String, defaultColor: Int, source: CodeTokens): List<Span> {
  if (code.isEmpty() || !highlightable(code)) return emptyList()
  val lexed = withoutLongLines(code)
  val tokens = try {
    source.tokens(lexed.text, fileName)
  }
  catch (e: kotlin.coroutines.cancellation.CancellationException) {
    throw e
  }
  catch (e: Exception) {
    if (e.javaClass.name == "com.intellij.openapi.progress.ProcessCanceledException") throw e
    null
  }
  return spansOf(tokens ?: return emptyList(), lexed, defaultColor)
}

/** The file name that stands for a diff. */
const val DIFF_FILE = "a.diff"

/** The colours worked out for a text; for a diff, [sides] says which of its lines add and remove. */
data class Highlighted(val code: String, val spans: List<Span>, val sides: List<DiffSide?> = emptyList())

/**
 * The spans to draw [code] with when [last] is what was coloured most recently. A block that is still arriving
 * keeps the colours of what was there: its new end is plain until the next colours are in, and so is the last
 * token of the old text, which may still grow. Any other change of the text makes it plain.
 */
fun spansFor(code: String, last: Highlighted?): List<Span> = when (drawnAs(code, last)) {
  Drawn.SAME -> last!!.spans
  Drawn.GROWN -> settledSpans(last!!)
  Drawn.PLAIN -> emptyList()
}

/** How a block is drawn against what was coloured last: with those colours, with them and a plain new end, or plain. */
enum class Drawn { SAME, GROWN, PLAIN }

/** How [code] is drawn when [last] is what was coloured most recently. */
fun drawnAs(code: String, last: Highlighted?): Drawn = when {
  // Said from the length alone: a block that has grown past the limit does not keep the colours of its start.
  last == null || code.length > HIGHLIGHT_MAX_CHARS -> Drawn.PLAIN
  code.length == last.code.length -> if (code == last.code) Drawn.SAME else Drawn.PLAIN
  code.length > last.code.length && code.startsWith(last.code) -> Drawn.GROWN
  else -> Drawn.PLAIN
}

/** The spans of [last] that stay while its text grows: all but one that reaches its end, which may still grow. */
fun settledSpans(last: Highlighted): List<Span> = last.spans.filter { it.end < last.code.length }

/** As [spansFor], for the sides of the lines of a diff: the last line of a block that is arriving may still change. */
fun diffSidesFor(code: String, last: Highlighted?): List<DiffSide?> = when (drawnAs(code, last)) {
  Drawn.SAME -> last!!.sides
  Drawn.GROWN -> last!!.sides.dropLast(1)
  Drawn.PLAIN -> emptyList()
}

/** How long to wait at [now] before colours are worked out again, when they were last worked out at [last]. */
fun highlightWait(now: Long, last: Long?): Long {
  if (last == null) return 0
  val since = now - last
  return if (since < 0) HIGHLIGHT_EVERY_MS else (HIGHLIGHT_EVERY_MS - since).coerceAtLeast(0)
}

/**
 * The colours of blocks that were worked out, most recently used last, held to a total size of code. The key is the
 * code itself, the file name of its language and the number of the colour scheme: a hash alone could give one block
 * the colours of another.
 */
class HighlightCache(private val maxChars: Int = 2_000_000) {
  private data class Key(val code: String, val fileName: String, val scheme: Int)

  private val entries = LinkedHashMap<Key, List<Span>>(64, 0.75f, true)

  var chars = 0
    private set

  @Synchronized
  fun get(code: String, fileName: String, scheme: Int): List<Span>? = entries[Key(code, fileName, scheme)]

  @Synchronized
  fun put(code: String, fileName: String, scheme: Int, spans: List<Span>) {
    if (code.length > maxChars) return
    val key = Key(code, fileName, scheme)
    if (entries.put(key, spans) == null) chars += code.length
    val eldest = entries.keys.iterator()
    while (chars > maxChars && eldest.hasNext()) {
      val next = eldest.next()
      if (next == key) continue
      chars -= next.code.length
      eldest.remove()
    }
  }

  @Synchronized
  fun clear() {
    entries.clear()
    chars = 0
  }
}

/** Which side of a diff a line is on. */
enum class DiffSide { ADDED, REMOVED }

private val HUNK_HEAD = Regex("""^@@ -\d+(?:,(\d+))? \+\d+(?:,(\d+))? @@""")

/**
 * For each line of a `diff` block, whether it adds or removes; null for context, hunk heads and the two lines that
 * name the files (`--- a` followed by `+++ b`). Inside a hunk, for as many lines as its head counts, a line is what
 * its first character says: a removed line that begins with `-- ` is a removed line.
 */
fun diffSides(code: String): List<DiffSide?> {
  val lines = code.split('\n')
  val sides = ArrayList<DiffSide?>(lines.size)
  var fileHead = false
  var oldLeft = 0
  var newLeft = 0
  for ((index, line) in lines.withIndex()) {
    val wasHead = fileHead
    fileHead = false
    if (oldLeft > 0 || newLeft > 0) {
      sides += when {
        line.startsWith("+") -> { newLeft--; DiffSide.ADDED }
        line.startsWith("-") -> { oldLeft--; DiffSide.REMOVED }
        // `\ No newline at end of file` is of neither side.
        line.startsWith("\\") -> null
        else -> { oldLeft--; newLeft--; null }
      }
      continue
    }
    val hunk = if (line.startsWith("@@")) HUNK_HEAD.find(line.take(80)) else null
    if (hunk != null) {
      oldLeft = hunk.groupValues[1].toIntOrNull() ?: 1
      newLeft = hunk.groupValues[2].toIntOrNull() ?: 1
      sides += null
      continue
    }
    sides += when {
      line.startsWith("--- ") && lines.getOrNull(index + 1)?.startsWith("+++ ") == true -> {
        fileHead = true
        null
      }
      wasHead && line.startsWith("+++ ") -> null
      line.startsWith("+") -> DiffSide.ADDED
      line.startsWith("-") -> DiffSide.REMOVED
      else -> null
    }
  }
  return sides
}

/**
 * Whether j3 itself finds the names of the functions a text of [fileName] declares. Only for Kotlin: the grammar the
 * platform has for it gives `fun` to its rule for keywords before the rule for a function is tried, so the name
 * after it is never a token of its own and has the colour of plain text.
 */
fun namesFunctions(fileName: String): Boolean = fileName.endsWith(".kt") || fileName.endsWith(".kts")

/** How far the search for one name looks past its `fun`: a declaration longer than this before its `(` has no coloured name. */
private const val NAME_SCAN = 200

private fun isWord(char: Char): Boolean = char.isLetterOrDigit() || char == '_'

/** The most characters between the two quotes of a character: `'\\u0041'`. */
private const val CHAR_SCAN = 8

/** How deep strings in the braces of strings are followed. Deeper, a string ends at the next quote. */
private const val TEMPLATE_DEPTH = 32

/**
 * For each character of the Kotlin text [text], whether it stands in a string, in a character or in a comment. A
 * string in one pair of quotes ends with its line. A string in three quotes and a comment end where they end, or
 * with the text. A comment may hold comments. What stands in the braces of a string counts as the string, and a
 * string in those braces does not end the string around it. One pass.
 */
internal fun kotlinTextAndComments(text: String): BooleanArray {
  val inside = BooleanArray(text.length)
  fun mark(from: Int, until: Int): Int {
    val end = minOf(until, text.length)
    java.util.Arrays.fill(inside, from, end, true)
    return end
  }

  /** The end of the character that opens at [at]; [at] + 1 when what opens there is no character. */
  fun charEnd(at: Int): Int {
    var j = at + 1
    val limit = minOf(text.length, at + 1 + CHAR_SCAN)
    while (j < limit && text[j] != '\'' && text[j] != '\n') j += if (text[j] == '\\') 2 else 1
    return if (j < limit && j > at + 1 && text[j] == '\'') j + 1 else at + 1
  }

  /** The end of the comment of several lines that opens at [at]: comments in it end first. With [inLine] it ends with its line at the latest. */
  fun commentEnd(at: Int, inLine: Boolean = false): Int {
    var depth = 1
    var j = at + 2
    while (j < text.length && depth > 0) {
      when {
        // Not past the line: what asks goes on from the line break itself.
        inLine && text[j] == '\n' -> return j
        text.startsWith("/*", j) -> { depth++; j += 2 }
        text.startsWith("*/", j) -> { depth--; j += 2 }
        else -> j++
      }
    }
    return j
  }

  /** The end of the line of [at]: where its line break stands, or the end of the text. */
  fun lineEnd(at: Int): Int = text.indexOf('\n', at).let { if (it < 0) text.length else it }

  /** The end of the string that opens at [at]. Each character is passed once, whatever stands in whatever. */
  fun stringEnd(at: Int, depth: Int): Int {
    val raw = text.startsWith("\"\"\"", at)
    var j = at + if (raw) 3 else 1
    while (j < text.length) {
      val char = text[j]
      when {
        raw && char == '"' && text.startsWith("\"\"\"", j) -> return j + 3
        !raw && char == '"' -> return j + 1
        !raw && char == '\n' -> return j
        !raw && char == '\\' -> j += if (j + 1 < text.length && text[j + 1] != '\n') 2 else 1
        char == '$' && depth < TEMPLATE_DEPTH && j + 1 < text.length && text[j + 1] == '{' -> {
          // The braces of the string: they end with their last brace, and in a string of one line with the line.
          var braces = 1
          j += 2
          while (j < text.length && braces > 0) {
            val within = text[j]
            when {
              within == '\n' && !raw -> return j
              within == '{' -> { braces++; j++ }
              within == '}' -> { braces--; j++ }
              within == '"' -> j = stringEnd(j, depth + 1)
              // A brace in a comment is no brace. A comment of one line ends the braces of a string of one line.
              within == '/' && text.startsWith("//", j) -> j = lineEnd(j)
              within == '/' && text.startsWith("/*", j) -> j = commentEnd(j, inLine = !raw)
              within == '\'' -> j = charEnd(j)
              else -> j++
            }
          }
        }
        else -> j++
      }
    }
    return text.length
  }

  var i = 0
  while (i < text.length) {
    val char = text[i]
    i = when {
      char == '/' && text.startsWith("//", i) -> mark(i, lineEnd(i))
      char == '/' && text.startsWith("/*", i) -> mark(i, commentEnd(i))
      char == '"' -> mark(i, stringEnd(i, 0))
      // A character: one sign, or a backslash and what it stands before, then the closing quote, soon.
      char == '\'' -> charEnd(i).let { end -> if (end > i + 1) mark(i, end) else end }
      else -> i + 1
    }
  }
  return inside
}

/**
 * Where the names of the functions stand that the Kotlin text [code] declares, in order: `fun`, then perhaps types
 * of its own in `<>`, perhaps the type it is on and a dot, then the name, then `(`, all on one line. A name on a line
 * too long to colour is passed over, and so is what stands in a string or in a comment, whatever colour a
 * highlighter gives it. Strings and comments are told in the whole text, long lines included. The work is bounded
 * for each `fun`, so it grows with the length of the text only.
 */
fun declaredFunctions(code: String): List<IntRange> {
  val text = code
  val found = ArrayList<IntRange>()
  val notCode = kotlinTextAndComments(text)
  var from = 0
  // The line of the last `fun` looked at: where it begins, and where it ends.
  var lineStart = 0
  var lineEnd = -1
  while (true) {
    val at = text.indexOf("fun", from)
    if (at < 0) break
    from = at + 3
    // Once for each line that has a `fun`: the line is walked once.
    if (at >= lineEnd) {
      lineStart = text.lastIndexOf('\n', at) + 1
      lineEnd = text.indexOf('\n', at).let { if (it < 0) text.length else it }
    }
    // The line without what ends it, as [withoutLongLines] measures it.
    val contentEnd = if (lineEnd > lineStart && lineEnd < text.length && text[lineEnd - 1] == '\r') lineEnd - 1 else lineEnd
    if (contentEnd - lineStart > HIGHLIGHT_MAX_LINE) {
      // Nothing of a line too long to colour is looked at.
      from = lineEnd
      continue
    }
    if (notCode[at] || (at > 0 && isWord(text[at - 1]))) continue
    var i = at + 3
    while (i < text.length && (text[i] == ' ' || text[i] == '\t')) i++
    if (i == at + 3) continue
    if (i < text.length && text[i] == '<') {
      // Its own types, which may have types in them.
      val limit = minOf(text.length, i + NAME_SCAN)
      var depth = 0
      var j = i
      while (j < limit && text[j] != '\n') {
        if (text[j] == '<') depth++
        if (text[j] == '>' && --depth == 0) break
        j++
      }
      if (j >= limit || text[j] != '>') continue
      i = j + 1
      while (i < text.length && (text[i] == ' ' || text[i] == '\t')) i++
    }
    val limit = minOf(text.length, i + NAME_SCAN)
    var j = i
    while (j < limit && (isWord(text[j]) || text[j] in ".<>?, \t")) j++
    if (j >= limit || text[j] != '(') continue
    var end = j
    while (end > i && (text[end - 1] == ' ' || text[end - 1] == '\t')) end--
    var begin = end
    while (begin > i && isWord(text[begin - 1])) begin--
    // The name is all that stands there, or what follows the dot after the type the function is on.
    if (begin == end || text[begin].isDigit() || (begin > i && text[begin - 1] != '.')) continue
    found += begin until end
    from = j
  }
  return found
}

/**
 * [spans] with those of [extra] that touch none of them: what a highlighter coloured stays as it is, so a word in a
 * string or in a comment is not coloured again. Both are in order, and so is what is given.
 */
fun withSpans(spans: List<Span>, extra: List<Span>): List<Span> {
  if (extra.isEmpty()) return spans
  val out = ArrayList<Span>(spans.size + extra.size)
  var at = 0
  for (more in extra) {
    while (at < spans.size && spans[at].end <= more.start) out += spans[at++]
    if (at < spans.size && spans[at].start < more.end) continue
    out += more
  }
  while (at < spans.size) out += spans[at++]
  return out
}


/**
 * The keys of the editor's colour scheme whose grounds a removed and an added line of a diff have: the ones the
 * platform's diff viewer draws a deleted and an inserted line with.
 */
const val DIFF_REMOVED_KEY = "DIFF_DELETED"
const val DIFF_ADDED_KEY = "DIFF_INSERTED"

/**
 * The grounds of a removed and an added line in j3's dark scheme, as the boards draw them. The scheme file
 * `colorSchemes/j3IslandsDark.xml` gives them, and the dev command `diff-tab` checks that the running app resolves them.
 */
const val DIFF_REMOVED_GROUND = "402A2C"
const val DIFF_ADDED_GROUND = "253A2B"
