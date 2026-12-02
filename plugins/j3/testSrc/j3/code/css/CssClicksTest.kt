package j3.code.css

import j3.code.Click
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

  private val table = CSS_CLICKS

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
