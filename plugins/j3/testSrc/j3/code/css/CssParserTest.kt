package j3.code.css

import j3.code.SymbolKind
import j3.code.outline
import j3.code.torture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CssParserTest {
  private val d = "$"

  @Test
  fun `declarations of a stylesheet, each in its own kind`() {
    val file = CssParser.parse(CSS_WEB.getValue("styles/base.css"), "base.css")
    assertFalse(file.broken)
    fun names(kind: SymbolKind) = file.decls.filter { it.kind == kind && it.scope == null }.map { it.name }
    assertEquals(listOf("dark", "card", "card", "card", "active", "card", "title", "card"), names(SymbolKind.TYPE), "a class in every selector that names it, a pseudo-class none")
    assertEquals(listOf("Inter", "main"), names(SymbolKind.CONSTANT), "a font of @font-face and an id")
    assertEquals(listOf("--brand", "--gap", "--brand"), names(SymbolKind.VARIABLE))
    assertEquals(listOf("spin"), names(SymbolKind.FUNCTION))
    assertTrue(file.decls.none { it.name == "ghost" || it.name == "hover" || it.name == "from" }, "nothing of a comment, a pseudo-class or a keyframe's step")
  }

  @Test
  fun `SCSS and Less - variables with their scope, mixins, placeholders, names made with an ampersand`() {
    val scss = CssParser.parse(CSS_WEB.getValue("styles/theme.scss"), "theme.scss")
    assertEquals(listOf("${d}radius"), scss.decls.filter { it.kind == SymbolKind.VARIABLE && it.scope == null }.map { it.name })
    assertTrue(scss.decls.single { it.name == "${d}local" }.scope != null, "a variable of a block is the block's")
    assertEquals(listOf("%panel"), scss.decls.filter { it.kind == SymbolKind.INTERFACE }.map { it.name })
    assertEquals(listOf("button", "button__icon", "button--primary"), scss.decls.filter { it.kind == SymbolKind.TYPE }.map { it.name })
    assertEquals(listOf("sass:math", "mixins", "./vars"), scss.imports.map { it.target })
    val mixin = CssParser.parse(CSS_WEB.getValue("styles/_mixins.scss"), "_mixins.scss")
    assertEquals(SymbolKind.METHOD, mixin.decls.single { it.name == "rounded" }.kind)
    val less = CssParser.parse(CSS_WEB.getValue("styles/legacy.less"), "legacy.less")
    assertEquals(listOf("@accent"), less.decls.filter { it.kind == SymbolKind.VARIABLE }.map { it.name })
    assertEquals(listOf("bordered", "box"), less.decls.filter { it.kind == SymbolKind.TYPE }.map { it.name })
  }

  @Test
  fun `the structure - rule sets, at-rules and variables, nested as written`() {
    val rows = outline(CssParser.parse(CSS_WEB.getValue("styles/theme.scss"), "theme.scss")).map { "${"  ".repeat(it.depth)}${it.label} ${it.text} ${it.line}" }
    assertEquals(listOf("var ${d}radius 5", "rule %panel 7", "rule .button 11", "  rule &__icon 16", "  rule &--primary 19"), rows)
    val css = outline(CssParser.parse(CSS_WEB.getValue("styles/base.css"), "base.css")).map { "${"  ".repeat(it.depth)}${it.label} ${it.text}" }
    assertEquals(
      listOf("rule :root", "  var --brand", "  var --gap", "rule .dark", "  var --brand", "font-face Inter", "keyframes spin", "rule .card", "rule .card:hover, .card.active",
             "rule #main > .card .title", "media (max-width: 600px)", "  rule .card"),
      css,
    )
  }

  @Test
  fun `markup gives the classes and ids its attributes name`() {
    val html = MarkupParser.parse(CSS_WEB.getValue("public/index.html"), "index.html")
    assertEquals(listOf("main", "card", "button", "button--primary"), html.uses.map { it.name })
    assertEquals(listOf(SymbolKind.CONSTANT, SymbolKind.TYPE, SymbolKind.TYPE, SymbolKind.TYPE), html.uses.map { it.role })
    val svelte = MarkupParser.parse("<div class:active={on} class='a b'></div>\n<style>.x { color: red }</style>", "A.svelte")
    assertEquals(listOf("active", "a", "b"), svelte.uses.map { it.name })
  }

  @Test
  fun `nothing makes the parsers fall over`() {
    val samples = CSS_WEB.filterKeys { it.endsWith("css") || it.endsWith(".less") }.values.toList()
    val pieces = listOf("{", "}", ";", ":", ".a", "#b", "--c", "$d", "@e", "%f", "&-g", "(", ")", "[", "]", "\"", "'", "/*", "*/", "//", "#{", "var(", "@media ", "@mixin m", "@include m", "\n", " ", "url(", "\\")
    torture({ CssParser.parse(it, "a.scss") }, samples, pieces)
    torture({ CssParser.parse(it, "a.less") }, samples, pieces)
    val markup = CSS_WEB.filterKeys { it.endsWith(".html") || it.endsWith(".vue") }.values.toList()
    torture({ MarkupParser.parse(it, "a.html") }, markup, listOf("<", ">", "<div ", "class=", "id=", "\"", "'", "<!--", "-->", "<script>", "</script>", "<style>", "a b", " ", "\n"))
  }
}
