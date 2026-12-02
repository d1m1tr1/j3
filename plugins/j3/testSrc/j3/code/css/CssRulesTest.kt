package j3.code.css

import j3.code.IndexLimits
import j3.code.Resolution
import j3.code.indexOfTexts
import j3.code.langOf
import j3.code.offsetOf
import j3.code.parserFor
import j3.code.relocate
import j3.code.resolve
import j3.code.rulesFor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** What a stylesheet cannot be certain of is never opened (the review of the first CSS commit). */
class CssRulesTest {
  private fun click(files: Map<String, String>, file: String, at: String, on: String): Resolution {
    val view = indexOfTexts("/p", files) { parserFor(it) }
    val text = files.getValue(file)
    return resolve(listOf(view), file, parserFor(file)!!.parse(text, file), offsetOf(text, at, on), rulesFor(langOf(file)!!)!!, IndexLimits())
  }

  @Test
  fun `an id is not taken for a font of its name when it is found again`() {
    val files = mapOf("a.css" to "@font-face{font-family:brand}#brand{}\n", "a.html" to "<div id=\"brand\"></div>\n")
    val found = click(files, "a.html", "id=\"brand\"", "brand") as Resolution.Exact
    val again = relocate(found.target, parserFor("a.css")!!.parse(files.getValue("a.css"), "a.css"))
    assertEquals(found.target.decl.start, again?.decl?.start)
  }

  @Test
  fun `an ampersand's name is made only under a parent that is one class`() {
    val files = mapOf("a.scss" to ".card span { &__icon {} }\n.card:hover { &__x {} }\n", "a.html" to "<div class=\"card__icon card__x\"></div>\n")
    assertEquals(Resolution.Nothing, click(files, "a.html", "card__icon", "card__icon"))
    assertEquals(Resolution.Nothing, click(files, "a.html", "card__x", "card__x"))
  }

  @Test
  fun `an attribute selector's quoted value declares nothing, and its search stays in its own selector`() {
    val files = mapOf("a.css" to "[data-x=\"] .ghost\"] {}\n", "a.html" to "<div class=\"ghost\"></div>\n")
    assertEquals(Resolution.Nothing, click(files, "a.html", "\"ghost\"", "ghost"))
    val big = "[x{}\n".repeat(100_000)
    fun took(text: String): Long {
      val started = System.nanoTime()
      CssParser.parse(text, "a.css")
      return (System.nanoTime() - started) / 1_000_000
    }
    took(big)
    val small = took("[x{}\n".repeat(25_000))
    val large = took(big)
    assertTrue(large <= maxOf(500, small * 12), "four times the selectors took $large ms against $small ms")
  }

  @Test
  fun `a class written by an expression is not known`() {
    val files = mapOf("a.css" to ".active {}\n.card {}\n", "a.svelte" to "<div class=\"card { active }\"></div>\n", "b.vue" to "<template><p class=\"{{ active }}\"></p></template>\n")
    assertEquals(Resolution.Nothing, click(files, "a.svelte", "{ active }", "active"))
    assertTrue(click(files, "a.svelte", "\"card {", "card") is Resolution.Exact, "a word outside the braces is still a class")
    assertEquals(Resolution.Nothing, click(files, "b.vue", "{{ active }}", "active"))
  }

  @Test
  fun `a named import of a CSS module is no stylesheet`() {
    val files = mapOf("x.module.css" to ".foo {}\n.bar {}\n", "a.ts" to "import { foo } from './x.module.css'\nfoo.bar\n")
    assertTrue(click(files, "a.ts", "foo.bar", "bar") !is Resolution.Exact)
  }

  @Test
  fun `an animation's keywords are no keyframes, and a family of two words is one name`() {
    val files = mapOf("a.css" to "@keyframes linear {}\n.x { animation: 1s linear; }\n@font-face { font-family: Open Sans; }\n.y { font-family: Open; }\n.z { font-family: Open Sans, serif; }\n")
    assertEquals(Resolution.Nothing, click(files, "a.css", "1s linear", "linear"))
    assertEquals(Resolution.Nothing, click(files, "a.css", "font-family: Open; }", "Open"))
    assertTrue(click(files, "a.css", "Open Sans, serif", "Open") is Resolution.Exact)
  }

  @Test
  fun `two files a SCSS path may mean are not one`() {
    val files = mapOf("main.scss" to "@use \"./theme\";\n", "theme.scss" to "\$a: 1;\n", "_theme.scss" to "\$b: 2;\n")
    assertTrue(click(files, "main.scss", "\"./theme\"", "./theme") !is Resolution.Exact)
  }

  @Test
  fun `the second round - a word against a brace, a family over lines, a path with its extension, a function's arguments`() {
    val files = mapOf(
      "a.css" to ".card {}\n.active {}\n@font-face { font-family: Open; }\n.x { font-family: Open\nSans; }\n@keyframes jump-start {}\n@keyframes linear {}\n" +
        ".y { animation: 1s steps(2, jump-start); }\n.z { animation-name: linear; }\n",
      "a.svelte" to "<div class=\"card{suffix}\"></div>\n",
      "a.tsx" to "export const A = () => <div className=\"{ active }\" />\n",
      "main.scss" to "@use \"./theme.scss\";\n", "theme.scss" to "\$a: 1;\n", "_theme.scss" to "\$b: 2;\n",
    )
    assertEquals(Resolution.Nothing, click(files, "a.svelte", "card{", "card"), "a class with a suffix written by code")
    assertEquals(Resolution.Nothing, click(files, "a.css", "Open\nSans", "Open"), "one family over two lines")
    assertTrue(click(files, "main.scss", "\"./theme.scss\"", "./theme.scss") !is Resolution.Exact, "a path written with its extension, beside its partial")
    assertEquals(Resolution.Nothing, click(files, "a.css", "2, jump-start", "jump-start"), "a function's argument")
    assertTrue(click(files, "a.css", "animation-name: linear", "linear") is Resolution.Exact, "animation-name names a keyframes, whatever its word")
    assertTrue(click(files, "a.tsx", "{ active }", "active") is Resolution.Exact, "braces in a JSX string are letters")
  }

  @Test
  fun `a CSS module's camelCase name finds the kebab class unless the config says otherwise`() {
    val base = mapOf("x.module.css" to ".card-title {}\n", "a.ts" to "import s from './x.module.css'\ns.cardTitle\n")
    assertTrue(click(base, "a.ts", "s.cardTitle", "cardTitle") is Resolution.Exact, "no config: camelCase as the bundlers offer it")
    val asIs = base + ("vite.config.ts" to "export default { css: { modules: { localsConvention: 'asIs' } } }\n")
    assertTrue(click(asIs, "a.ts", "s.cardTitle", "cardTitle") !is Resolution.Exact, "the names as they are written")
    val unread = base + ("vite.config.ts" to "const convention = pick()\nexport default { css: { modules: { localsConvention: convention } } }\n")
    assertTrue(click(unread, "a.ts", "s.cardTitle", "cardTitle") is Resolution.Candidates, "a config not read as data: a list, not a guess")
  }
}
