package j3.code

import j3.code.css.CssParser
import j3.code.css.CssRules
import j3.code.css.MarkupParser
import j3.code.go.GoParser
import j3.code.go.GoRules
import j3.code.php.PhpParser
import j3.code.php.PhpRules
import j3.code.rust.RustParser
import j3.code.rust.RustRules
import j3.code.swift.SwiftParser
import j3.code.swift.SwiftRules
import j3.code.ts.TsParser
import j3.code.ts.TsRules

/** The parser of j3's own for a file by its name; null for a language that has none (Java and the others go elsewhere). */
fun parserFor(fileName: String): LanguageParser? = when (langOf(fileName)) {
  Lang.GO -> GoParser
  Lang.PHP -> PhpParser
  Lang.TS, Lang.JS -> TsParser
  Lang.SWIFT -> SwiftParser
  Lang.RUST -> RustParser
  Lang.CSS -> CssParser
  Lang.HTML -> MarkupParser
  else -> null
}

/** The rules across files of a language j3 indexes itself; null for any other. */
fun rulesFor(lang: Lang): CrossFile? = when (lang) {
  Lang.GO -> GoRules
  Lang.PHP -> PhpRules
  Lang.TS, Lang.JS -> TsRules
  Lang.SWIFT -> SwiftRules
  Lang.RUST -> RustRules
  Lang.CSS, Lang.HTML -> CssRules
  else -> null
}

/** The languages j3 indexes itself, in the order the status shows them. */
val INDEXED_LANGUAGES: List<Lang> = listOf(Lang.GO, Lang.PHP, Lang.TS, Lang.JS, Lang.SWIFT, Lang.RUST, Lang.CSS, Lang.HTML)

/** A language's name as it is shown. */
fun langName(lang: Lang): String = when (lang) {
  Lang.JAVA -> "Java"
  Lang.GO -> "Go"
  Lang.PHP -> "PHP"
  Lang.TS -> "TypeScript"
  Lang.JS -> "JavaScript"
  Lang.KOTLIN -> "Kotlin"
  Lang.PYTHON -> "Python"
  Lang.RUST -> "Rust"
  Lang.SWIFT -> "Swift"
  Lang.CSS -> "CSS"
  Lang.HTML -> "HTML"
}

/** A count as it is shown: `4,210`. */
fun grouped(count: Int): String {
  val digits = count.toString()
  val negative = digits.startsWith("-")
  val body = if (negative) digits.substring(1) else digits
  val out = StringBuilder()
  for (i in body.indices) {
    if (i > 0 && (body.length - i) % 3 == 0) out.append(',')
    out.append(body[i])
  }
  return if (negative) "-$out" else out.toString()
}
