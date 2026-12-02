package j3.code.css

import j3.code.C
import j3.code.Click
import j3.code.E
import j3.code.N
import j3.code.O
import j3.code.U
import j3.code.indexOfTexts
import j3.code.parserFor
import j3.code.runClicks
import j3.code.runUsages
import j3.code.ts.TsParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CssClicksTest {
  private val base = "styles/base.css"
  private val theme = "styles/theme.scss"
  private val mixins = "styles/_mixins.scss"
  private val vars = "styles/_vars.scss"
  private val less = "styles/legacy.less"
  private val module = "src/Card.module.css"
  private val app = "src/App.tsx"
  private val html = "public/index.html"
  private val vue = "src/Widget.vue"
  private val panel = "src/Panel.vue"
  private val list = "src/List.tsx"
  private val d = "$"

  private val table = listOf(
    // styles/base.css: custom properties, keyframes, a font, declarations themselves
    Click(base, "padding: var(--gap)", "--gap", E(base, "--gap: 8px;")),
    Click(base, "color: var(--brand)", "--brand", C(2, base)),
    Click(base, "animation: spin 1s", "spin", E(base, "@keyframes spin")),
    Click(base, "\"Inter\", sans", "Inter", E(base, "font-family: \"Inter\";")),
    Click(base, ".card {\n  padding", "card", E(base, ".card {")),
    Click(base, "#main > .card .title", "main", E(base, "#main > .card .title {")),
    Click(base, "#main > .card .title", "title", E(base, "#main > .card .title {")),
    Click(base, ".dark {", "dark", E(base, ".dark {")),
    Click(base, "--brand: #3366ff", "--brand", E(base, "--brand: #3366ff;")),
    Click(base, "linear infinite", "infinite", N),
    Click(base, "/* .ghost is not", "ghost", N),
    Click(base, "rotate(360deg)", "rotate", N),
    Click(base, ".card:hover", "hover", N),
    Click(base, "src: url(\"inter.woff2\")", "inter", N),
    // styles/theme.scss: variables, a mixin, a placeholder, imports, a block's own variable, `&` names
    Click(theme, "border-radius: ${d}radius;", "${d}radius", E(theme, "${d}radius: 4px;")),
    Click(theme, "@include rounded(${d}radius)", "rounded", E(mixins, "@mixin rounded(")),
    Click(theme, "@include rounded(${d}radius)", "${d}radius", E(theme, "${d}radius: 4px;")),
    Click(theme, "@extend %panel", "%panel", E(theme, "%panel {")),
    Click(theme, "@extend %panel", "extend", N),
    Click(theme, "margin: ${d}local", "${d}local", E(theme, "${d}local: 2px;")),
    Click(theme, "width: ${d}size", "${d}size", E(vars, "${d}size: 16px;")),
    Click(theme, "background: var(--brand)", "--brand", C(2, base)),
    Click(theme, "@import \"mixins\"", "mixins", E(mixins, "@mixin rounded(", line = 1)),
    Click(theme, "@import \"./vars\"", "./vars", E(vars, "${d}size: 16px;", line = 1)),
    Click(theme, "@use \"sass:math\"", "sass:math", O("sass:math")),
    Click(theme, "&__icon {", "icon", E(theme, "&__icon {")),
    Click(theme, ".button {", "button", E(theme, ".button {")),
    Click(mixins, "border-radius: ${d}r", "${d}r", E(mixins, "@mixin rounded(${d}r)")),
    // styles/legacy.less: variables and a mixin
    Click(less, "solid @accent", "@accent", E(less, "@accent: #f60;")),
    Click(less, "color: @accent", "@accent", E(less, "@accent: #f60;")),
    Click(less, ".bordered();", "bordered", E(less, ".bordered() {")),
    Click(less, ".box {", "box", E(less, ".box {")),
    // src/App.tsx: classes and an id in JSX, a CSS module
    Click(app, "className=\"card active\"", "card", C(5, base)),
    Click(app, "className=\"card active\"", "active", E(base, ".card.active {")),
    Click(app, "id=\"main\"", "main", E(base, "#main > .card .title {")),
    Click(app, "styles.badge", "badge", E(module, ".badge {")),
    Click(app, "\"button__icon title\"", "button__icon", E(theme, "&__icon {")),
    Click(app, "\"button__icon title\"", "title", E(base, "#main > .card .title {")),
    Click(app, "className=\"ghost\"", "ghost", N),
    // public/index.html and a Vue template
    Click(html, "id=\"main\"", "main", E(base, "#main > .card .title {")),
    Click(html, "class=\"card\"", "card", C(5, base)),
    Click(html, "\"button button--primary\"", "button", E(theme, ".button {")),
    Click(html, "\"button button--primary\"", "button--primary", E(theme, "&--primary {")),
    Click(html, "<!-- <p class=\"dark\"> -->", "dark", N),
    Click(html, "const card = ", "card", N),
    Click(vue, "class=\"box\"", "box", E(less, ".box {")),
    // N13: a component's own styles, bound classes, class helpers, template literals, a CSS module's camelCase
    Click(panel, "class=\"panel\"", "panel", E(panel, ".panel { padding")),
    Click(panel, "{ open: isOpen", "open", E(panel, ".open {")),
    Click(panel, "'is-wide': wide", "is-wide", E(panel, ".is-wide {")),
    Click(panel, "['panel-title'", "panel-title", E(panel, ".panel-title {")),
    Click(panel, "? 'large'", "large", E(panel, ".large {")),
    Click(panel, ": 'small'", "small", N),
    Click(panel, "{ open: isOpen", "isOpen", N),
    Click(panel, "class=\"card\"", "card", C(5, base)),
    Click(panel, "margin: ${d}pad", "${d}pad", E(panel, "${d}pad: 2px;")),
    Click("src/Other.vue", "class=\"panel\"", "panel", N),
    Click("src/Badge.svelte", "class=\"badge-dot\"", "badge-dot", E("src/Badge.svelte", ".badge-dot {")),
    Click(list, "cx('card'", "card", C(5, base)),
    Click(list, "{ active: on }", "active", E(base, ".card.active {")),
    Click(list, "`title ", "title", E(base, "#main > .card .title {")),
    Click(list, "'dark'", "dark", E(base, ".dark {")),
    Click(list, "t('ghost')", "ghost", N),
    Click(list, "styles.badgeDot", "badgeDot", E(module, ".badge-dot {")),
  )

  private val parserOf = { path: String -> parserFor(path) }
  private val web = indexOfTexts(CSS_ROOT, CSS_WEB, parserOf)

  /** The parser of each row's own file. */
  private fun run(rows: List<Click>) {
    val byParser = rows.groupBy { parserFor(it.file)!! }
    var exact = 0
    for ((parser, group) in byParser) {
      val counts = runClicks("css", listOf(web), group, CSS_WEB, parser, j3.code.rulesFor(j3.code.langOf(group[0].file)!!)!!)
      assertEquals(0, counts["wrong"])
      exact += counts.getValue("exact")
    }
    assertTrue(exact > 0)
  }

  @Test
  fun `the click table`() {
    assertTrue(table.size >= 40, "at least 40 rows")
    run(table)
    val code = CSS_WEB.filterKeys { it.endsWith(".css") || it.endsWith(".scss") || it.endsWith(".less") }
    assertTrue(code.all { !CssParser.parse(it.value, it.key).broken }, "every stylesheet parses clean")
  }

  private val usages = listOf(
    U(base, "padding: var(--gap)", "--gap", 1, 0),
    U(base, "animation: spin 1s", "spin", 1, 0),
    U(theme, "border-radius: ${d}radius;", "${d}radius", 2, 0),
    U(theme, "@include rounded(${d}radius)", "rounded", 1, 0),
    U(theme, "@extend %panel", "%panel", 1, 0),
    U(theme, "width: ${d}size", "${d}size", 1, 0),
    U(less, "solid @accent", "@accent", 2, 0),
    U(less, ".bordered();", "bordered", 1, 0),
    U(app, "className=\"card active\"", "active", 2, 0),
    U(app, "id=\"main\"", "main", 2, 0),
    U(app, "styles.badge", "badge", 1, 0),
    U(app, "\"button__icon title\"", "button__icon", 1, 0),
    U(html, "\"button button--primary\"", "button", 1, 0),
    U(vue, "class=\"box\"", "box", 1, 0),
    U(panel, "class=\"panel\"", "panel", 1, 0),
    U(panel, "{ open: isOpen", "open", 1, 0),
    U(panel, "'is-wide': wide", "is-wide", 1, 0),
  )

  @Test
  fun `the usages table`() {
    // Each file is read by its own language's parser and asked of its own language's rules.
    val rules = j3.code.CrossFile { views, from, symbols, use -> j3.code.rulesFor(symbols.lang)?.targets(views, from, symbols, use) }
    runUsages("css", listOf(web), usages, mapOf(CSS_ROOT to CSS_WEB), CssParser, rules) { path: String -> parserFor(path)!! }
  }

  @Test
  fun `markup holds uses, never declarations`() {
    val symbols = TsParser.parse(CSS_WEB.getValue(app), app)
    assertTrue(symbols.decls.none { it.name == "card" || it.name == "main" })
    assertEquals(listOf("main", "card", "active", "button__icon", "title", "ghost"), symbols.uses.filter { it.labels == CSS_MARKUP }.map { it.name })
  }
}
