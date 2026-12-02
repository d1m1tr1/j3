package j3.code

private val WORD = Regex("""[\p{L}_$][\p{L}\p{N}_$]*""")
private const val NO_NAME_BEFORE = """(?<![\p{L}\p{N}_$])"""
private const val NO_NAME_AFTER = """(?![\p{L}\p{N}_$])"""

/**
 * The shapes of a line that defines [word] in the language of [fileName], for the text search that stands in where
 * no index answers (the spec's section C). Each is tried on one line at a time, through [definesOn]. What they find is never certain.
 * A [word] that is not a name gives none; an unknown language gives the shapes most languages share.
 */
fun definitionPatterns(word: String, fileName: String): List<Regex> {
  if (!WORD.matches(word)) return emptyList()
  val name = Regex.escape(word) + NO_NAME_AFTER
  fun after(keywords: String): Regex = Regex("$NO_NAME_BEFORE(?:$keywords)\\s+$name")
  fun raw(pattern: String): Regex = Regex(pattern.replace("NAME", name))
  val assigned = raw("""^\s*NAME\s*:?=(?!=)""")
  return when (langOf(fileName)) {
    Lang.GO -> listOf(
      raw("""${NO_NAME_BEFORE}func\s+(?:\([^)]*\)\s*)?NAME"""), after("type|const|var"), raw("""^\s*NAME\s*(?::=|=(?!=))"""),
    )
    Lang.PHP -> listOf(
      raw("""${NO_NAME_BEFORE}function\s+(?:&\s*)?NAME"""), after("class|interface|trait|enum|const"), raw("""\${'$'}NAME\s*=(?!=)"""),
      raw("""${NO_NAME_BEFORE}define\(\s*['"]NAME['"]"""),
    )
    Lang.TS, Lang.JS -> listOf(
      raw("""${NO_NAME_BEFORE}function(?:\s*\*\s*|\s+)NAME"""), after("class|interface|enum|type|namespace|module|const|let|var"),
      raw("""${NO_NAME_BEFORE}NAME\s*[:=]\s*(?:async\b|function\b|\()"""),
      raw("""^\s*(?:(?:public|private|protected|static|readonly|async|override|abstract|get|set)\s+)*NAME\s*(?:<[^>]*>)?\([^)]*\)\s*(?::[^{;]+)?\{"""),
    )
    Lang.PYTHON -> listOf(after("def|class"), assigned)
    Lang.JAVA -> listOf(
      after("class|interface|enum|record"),
      raw("""$NO_NAME_BEFORE(?:public|private|protected|static|final|abstract|synchronized|native|default)\s[^=;(]*?${NO_NAME_BEFORE}NAME\s*[(=;]"""),
    )
    Lang.KOTLIN -> listOf(
      raw("""${NO_NAME_BEFORE}fun\s+(?:<[^>]*>\s*)?(?:[\w(][\w.<>?, ()]*\.)?NAME"""), after("class|interface|object|typealias|val|var"),
    )
    Lang.RUST -> listOf(after("fn|struct|enum|trait|type|mod|const|static|union"), raw("""${NO_NAME_BEFORE}let\s+(?:mut\s+)?NAME"""), after("macro_rules!"))
    Lang.SWIFT -> listOf(after("func|class|struct|enum|protocol|extension|typealias|actor|let|var|case"))
    // A class or id in a selector before its brace, a variable given a value, a keyframes or mixin name.
    Lang.CSS -> listOf(raw("""[.#%]NAME(?![\w-])[^;{}]*\{"""), raw("""(?:--|\${'$'}|@)NAME\s*:"""), after("@keyframes|@mixin"))
    Lang.HTML -> emptyList()
    null -> listOf(
      after("function|def|fn|func|fun|class|interface|struct|enum|trait|type|module|sub"),
      raw("""$NO_NAME_BEFORE(?:const|let|var|val)\s+NAME\s*(?::[^=]+)?=(?!=)"""),
    )
  }
}

/**
 * Whether [line] has one of the [patterns]. A line of more than [maxLine] characters is not source worth searching
 * (the index's own cap) and is not looked at, which also bounds what a pattern can cost.
 */
fun definesOn(line: String, patterns: List<Regex>, maxLine: Int = 5_000): Boolean =
  line.length <= maxLine && patterns.any { it.containsMatchIn(line) }
