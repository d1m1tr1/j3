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
)

/** The names of languages as people write them, by the file that stands for the language. */
private val LABEL_OF_FILE = mapOf(
  "a.ts" to "TypeScript", "a.tsx" to "TSX", "a.js" to "JavaScript", "a.jsx" to "JSX", "a.py" to "Python", "a.sh" to "Shell",
  "a.yml" to "YAML", "a.kt" to "Kotlin", "a.kts" to "Kotlin", "a.rs" to "Rust", "a.go" to "Go", "a.cpp" to "C++", "a.c" to "C",
  "a.h" to "C", "a.cs" to "C#", "a.m" to "Objective-C", "Dockerfile" to "Dockerfile", "Makefile" to "Makefile", "a.diff" to "Diff",
  "a.json" to "JSON", "a.jsonc" to "JSON", "a.json5" to "JSON5", "a.html" to "HTML", "a.css" to "CSS", "a.scss" to "SCSS",
  "a.less" to "Less", "a.sql" to "SQL", "a.xml" to "XML", "a.md" to "Markdown", "a.mdx" to "MDX", "a.java" to "Java",
  "a.swift" to "Swift", "a.rb" to "Ruby", "a.php" to "PHP", "a.toml" to "TOML", "a.lua" to "Lua", "a.dart" to "Dart",
  "a.ps1" to "PowerShell", "a.tf" to "Terraform", "a.hcl" to "HCL", "a.pl" to "Perl", "a.r" to "R", "a.scala" to "Scala",
  "a.hs" to "Haskell", "a.ex" to "Elixir", "a.erl" to "Erlang", "a.fs" to "F#", "a.clj" to "Clojure", "a.jl" to "Julia",
  "a.tex" to "LaTeX", "a.bat" to "Batch", "a.groovy" to "Groovy", "a.gradle" to "Gradle", "a.vue" to "Vue", "a.ini" to "INI",
  "a.graphql" to "GraphQL", "a.proto" to "Protocol Buffers", "a.zig" to "Zig",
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

/** What the head of a block says its language is: its name where j3 has one, else the word as written; `Text` for none. */
fun languageLabel(fence: String): String {
  val file = languageFor(fence) ?: return "Text"
  return LABEL_OF_FILE[file] ?: fenceWord(fence)
}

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
    if (lineEnd - lineStart > HIGHLIGHT_MAX_LINE) {
      val builder = text ?: StringBuilder(code.length).also { text = it }
      // What stands before this line and was not copied yet.
      builder.append(code, copiedTo(lengths, builder.length), lineStart)
      at += builder.length
      lengths += lineEnd - lineStart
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
fun spansFor(code: String, last: Highlighted?): List<Span> = when {
  last == null -> emptyList()
  code == last.code -> last.spans
  code.length > last.code.length && code.startsWith(last.code) -> last.spans.filter { it.end < last.code.length }
  else -> emptyList()
}

/** As [spansFor], for the sides of the lines of a diff: the last line of a block that is arriving may still change. */
fun diffSidesFor(code: String, last: Highlighted?): List<DiffSide?> = when {
  last == null || last.sides.isEmpty() -> emptyList()
  code == last.code -> last.sides
  code.length > last.code.length && code.startsWith(last.code) -> last.sides.dropLast(1)
  else -> emptyList()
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

/**
 * For each line of a `diff` block, whether it adds or removes; null for context, hunk heads and the two lines that
 * name the files (`--- a` followed by `+++ b`).
 */
fun diffSides(code: String): List<DiffSide?> {
  val lines = code.split('\n')
  val sides = ArrayList<DiffSide?>(lines.size)
  var fileHead = false
  for ((index, line) in lines.withIndex()) {
    val wasHead = fileHead
    fileHead = false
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
