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

  @Test
  fun `bound classes - conditions, nested objects, comments, cut and unclosed code are no class`() {
    val css = ".a {}\n.b {}\n.c {}\n.x {}\n.nested {}\n.card {}\n.active {}\n"
    val files = mapOf(
      "a.css" to css,
      "a.vue" to "<template><p :class=\"x === 'a' ? 'b' : 'c'\"></p><p :class=\"cx({ active: { nested: true } })\"></p>" +
        "<p :class=\"cx(t(/* ) */ 'x'), 'b')\"></p></template>\n",
      "b.vue" to "<template><p :class=\"`card" + " ${'$'}{ `".repeat(3_000) + "\"></p></template>\n",
      "c.tsx" to "const active = 123\nexport const N = () => <div class={{ active: enabled }} />\nexport const M = () => <div className={`x card\n",
    )
    assertEquals(Resolution.Nothing, click(files, "a.vue", "=== 'a'", "a"), "a string compared is no class")
    assertTrue(click(files, "a.vue", "? 'b'", "b") is Resolution.Exact)
    assertEquals(Resolution.Nothing, click(files, "a.vue", "nested: true", "nested"), "a key of an object inside a class map")
    assertEquals(Resolution.Nothing, click(files, "a.vue", "*/ 'x'", "x"), "what another function is given, a comment in it")
    val started = System.nanoTime()
    j3.code.parserFor("b.vue")!!.parse(files.getValue("b.vue"), "b.vue")
    assertTrue((System.nanoTime() - started) / 1_000_000 < 2_000, "unclosed templates nested thousands deep")
    assertTrue(click(files, "c.tsx", "{ active: enabled }", "active") is Resolution.Exact && (click(files, "c.tsx", "{ active: enabled }", "active") as Resolution.Exact).target.relative == "a.css",
               "the class map's key, not the constant of its name")
    assertEquals(Resolution.Nothing, click(files, "c.tsx", "x card\n", "card"), "a template literal never closed names nothing")
  }

  @Test
  fun `a component's styles - a scoped name twice is a list, and no number of style blocks hides one`() {
    val files = mapOf(
      "a.vue" to "<template><div class=\"card\"></div></template>\n" + "<style></style>\n".repeat(17) +
        "<style scoped lang=\"scss\">.card{} .a{} .a{} .b{@extend .a;}</style>\n",
      "g.css" to ".card {}\n",
    )
    assertTrue(click(files, "a.vue", "@extend .a", "a") is Resolution.Candidates, "two of one name in one scoped block")
    assertTrue(click(files, "a.vue", "class=\"card\"", "card") is Resolution.Candidates, "the scoped one beside the global one")
  }

  @Test
  fun `a CSS module's convention - only a literal that ends the value, only the nearest config above, all of it read`() {
    val module = mapOf("p/b/x.module.css" to ".card-title {}\n.cardTitle {}\n", "p/b/a.ts" to "import s from './x.module.css'\ns.cardTitle\n")
    assertTrue(click(module + ("p/a/vite.config.ts" to "export default { css: { modules: { localsConvention: 'asIs' } } }\n"), "p/b/a.ts", "s.cardTitle", "cardTitle") is Resolution.Candidates,
               "another package's config is not this one's")
    val kebab = mapOf("x.module.css" to ".card-title {}\n", "a.ts" to "import s from './x.module.css'\ns.cardTitle\n")
    for (config in listOf("{ localsConvention: 'camelCase' + suffix }", "{ \"localsConvention\": chooseConvention() }", "/*" + " ".repeat(200_001) + "*/ { localsConvention: 'asIs' }")) {
      assertTrue(click(kebab + ("vite.config.ts" to config), "a.ts", "s.cardTitle", "cardTitle") !is Resolution.Exact, "not read as data: $config".take(80))
    }
  }

  @Test
  fun `a CSS module's class is found where it is used by its camelCase name`() {
    val files = mapOf("x.module.css" to ".card-title {}\n", "a.ts" to "import s from './x.module.css'\ns.cardTitle\n")
    val view = indexOfTexts("/p", files) { parserFor(it) }
    val decl = view.file("x.module.css")!!.decls.single { it.name == "card-title" }
    val found = j3.code.usages(listOf(view), j3.code.Target("/p", "x.module.css", decl))
    assertEquals(1, found.certain)
  }

  @Test
  fun `bound classes, second round - operands, comments, interpolation in a value, unclosed, style blocks on one line`() {
    val files = mapOf(
      "a.css" to ".a {}\n.b {}\n",
      "a.vue" to "<template>" +
        "<p :class=\"'a' + suffix\"></p>" +
        "<p :class=\"x === /* c */ 'a'\"></p>" +
        "<p :class=\"x === ('a')\"></p>" +
        "<p :class=\"x === `a`\"></p>" +
        "<p :class=\"cx({ active: `${'$'}{cond ? 'a' : 'b'}` })\"></p>" +
        "<p :class=\"translate /* c */ ('a')\"></p>" +
        "<p :class=\"['a'\"></p>" +
        "</template>\n",
      "b.vue" to "<div class=\"b\"></div>\n<style lang=\"scss\">.a{} // tail</style><style lang=\"scss\">.b{}</style>\n",
    )
    val text = files.getValue("a.vue")
    val uses = j3.code.parserFor("a.vue")!!.parse(text, "a.vue").uses.filter { it.labels == CSS_MARKUP }.map { it.name }
    assertEquals(emptyList<String>(), uses.filter { it == "a" }, "no `a` of these is a class: $uses")
    assertTrue(click(files, "b.vue", "class=\"b\"", "b") is Resolution.Candidates, "the component's `.b` beside the global one")
    val many = "<p :class=\"/*\"></p>\n".repeat(30_000)
    val started = System.nanoTime()
    j3.code.parserFor("c.vue")!!.parse(many, "c.vue")
    assertTrue((System.nanoTime() - started) / 1_000_000 < 3_000, "an unclosed comment in each of many attributes")
  }

  @Test
  fun `a CSS module's convention - a value that goes on, a comment, a shorthand`() {
    val kebab = mapOf("x.module.css" to ".card-title {}\n", "a.ts" to "import s from './x.module.css'\ns.cardTitle\n")
    for (config in listOf(
      "export default { css: { modules: {\n  localsConvention: 'camelCase'\n    + suffix\n} } }\n",
      "import { localsConvention } from './naming'\nexport default { css: { modules: { localsConvention } } }\n",
    )) {
      assertTrue(click(kebab + ("vite.config.ts" to config), "a.ts", "s.cardTitle", "cardTitle") !is Resolution.Exact, "not plain data: ${config.take(60)}")
    }
    val both = mapOf("x.module.css" to ".card-title {}\n.cardTitle {}\n", "a.ts" to "import s from './x.module.css'\ns.cardTitle\n",
                     "vite.config.ts" to "// localsConvention: 'asIs'\nexport default {}\n")
    assertTrue(click(both, "a.ts", "s.cardTitle", "cardTitle") is Resolution.Candidates, "a comment says nothing")
  }

  @Test
  fun `a component's own class and a block's variable are found again when their tab opens`() {
    // The app reads the file again before its tab opens (relocate, with the index's symbols as they were): a name of
    // a component's `<style scoped>` or of a SCSS block is no local of a function, and is still found.
    for ((file, at, on) in listOf(
      Triple(CSS_PANEL, "class=\"panel\"", "panel"), Triple(CSS_PANEL, "{ open: isOpen", "open"),
      Triple("src/Badge.svelte", "class=\"badge-dot\"", "badge-dot"), Triple(CSS_THEME, "margin: \$local", "\$local"),
    )) {
      val found = click(CSS_WEB, file, at, on)
      assertTrue(found is Resolution.Exact, "$on is one place")
      val target = (found as Resolution.Exact).target
      val symbols = parserFor(target.relative)!!.parse(CSS_WEB.getValue(target.relative), target.relative)
      assertEquals(target.decl, relocate(target, symbols, symbols)?.decl, "$on found again")
    }
  }

  @Test
  fun `a block's variable is not taken for another block's of the same line`() {
    val d = "$"
    val old = ".a {\n  ${d}pad: 2px;\n}\n.b {\n  ${d}pad: 2px;\n}\n"
    val parser = parserFor("x.scss")!!
    val was = parser.parse(old, "x.scss")
    val first = was.decls.first { it.name == "${d}pad" }
    val target = j3.code.Target("/p", "x.scss", first)
    // `.a`'s is gone: which of the two is left cannot be told, so it is not found again.
    val gone = parser.parse(".b {\n  ${d}pad: 2px;\n}\n", "x.scss")
    assertEquals(null, relocate(target, gone, was))
    // Both still there, moved down: the first is still the first.
    val moved = parser.parse("// x\n\n" + old, "x.scss")
    assertEquals(moved.decls.filter { it.name == "${d}pad" }[0], relocate(target, moved, was)?.decl)
    val second = j3.code.Target("/p", "x.scss", was.decls.filter { it.name == "${d}pad" }[1])
    assertEquals(moved.decls.filter { it.name == "${d}pad" }[1], relocate(second, moved, was)?.decl)
    // A target already found again in the text now, with the index's symbols still those of before: it stays itself.
    val now = j3.code.Target("/p", "x.scss", moved.decls.filter { it.name == "${d}pad" }[1])
    assertEquals(now.decl, relocate(now, moved, was)?.decl)
  }
}
