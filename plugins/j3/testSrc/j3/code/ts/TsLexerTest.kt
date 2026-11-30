package j3.code.ts

import j3.code.TokKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TsLexerTest {
  private fun kinds(text: String, jsx: Boolean = false) = tsTokens(text, jsx).map { it.kind to text.substring(it.start, it.end) }
  private fun of(kind: TokKind, text: String, jsx: Boolean = false) = kinds(text, jsx).filter { it.first == kind }.map { it.second }

  @Test
  fun `a slash is a division or a regular expression`() {
    assertEquals(emptyList<String>(), of(TokKind.REGEX, "a / b / c"))
    assertEquals(listOf("/ab+c/gi"), of(TokKind.REGEX, "x = /ab+c/gi.test(s)"))
    assertEquals(emptyList<String>(), of(TokKind.REGEX, "</div>", jsx = true))
    assertEquals(emptyList<String>(), of(TokKind.REGEX, "const a = <div>x / y</div> / 2", jsx = true))
    assertEquals(listOf("/[/]\\//"), of(TokKind.REGEX, "a = b / c; d = /[/]\\//.source"))
    assertEquals(emptyList<String>(), of(TokKind.REGEX, "(a + b) / 2 / c; x++ / 2 / y; z[0] / 2 / w"))
    assertEquals(listOf("/x/", "/y/g"), of(TokKind.REGEX, "return /x/.test(y) || [/y/g]"))
    assertEquals(emptyList<String>(), of(TokKind.REGEX, "a = b / c\nd = e / f"), "a slash that finds no end on its line divides")
    assertEquals(listOf("// c", "/* d */"), of(TokKind.COMMENT, "a // c\n/* d */ b"))
  }

  @Test
  fun `a template string nests`() {
    val text = "`a \${ b ? `c \${d}` : \"}\" } e` + after"
    assertEquals(listOf("b", "d", "after"), of(TokKind.IDENT, text))
    assertEquals(listOf("`a ", "`c ", "`", " e`"), of(TokKind.TEMPLATE, text))
    assertFalse(tsLex(text, false).open)
    assertTrue(tsLex("`open \${a", false).open)
    assertTrue(tsLex("`open", false).open)
    assertTrue(tsLex("'open", false).open)
    assertTrue(tsLex("/* open", false).open)
    assertFalse(tsLex("`closed \${ {a: 1}.a }`", false).open)
  }

  @Test
  fun `a statement ends at the end of a line where JavaScript ends it`() {
    fun ends(text: String) = tsTokens(text, false).count { it.kind == TokKind.SEMI }
    assertEquals(1, ends("const a = 1\nconst b = 2\n"))
    assertEquals(1, ends("const a = 1;\nconst b = 2\n"), "a written one is one, and none is added to it")
    assertEquals(0, ends("const a = b\n  .c()\n  + d\n"))
    assertEquals(0, ends("foo(\n  a,\n  b\n)\n"))
    assertEquals(0, ends("if (x) {\n}\nelse {\n}\n"))
    assertEquals(0, ends("import {\n  a\n} from 'x'\n"))
    assertEquals(1, ends("type A = {\n  a: string\n  b: number\n}\n"))
    assertEquals(0, ends("class A\n  extends B {}\n"))
    assertEquals(1, ends("class A {\n  a = 1\n  b() {}\n}\n"))
    assertEquals(0, ends("const f = (a) =>\n  a\n"))
    assertEquals(0, ends("function f()\n{\n}\n"))
  }

  @Test
  fun `JSX is tags, text and code in braces`() {
    val text = "const a = <Card title=\"t\" on={() => b}>hi {c} <b.D/></Card>;"
    assertEquals(listOf("const", "a", "Card", "title", "on", "b", "c", "b", "D", "Card"), of(TokKind.IDENT, text, jsx = true))
    assertEquals(listOf("hi ", " "), of(TokKind.TEXT, text, jsx = true))
    assertEquals(listOf("\"t\""), of(TokKind.STRING, text, jsx = true))
    assertFalse(tsLex(text, true).open)
    assertEquals(emptyList<String>(), of(TokKind.TEXT, "const f = <T,>(x: T) => x; const g = <T extends U>(x: T) => x; a < b > c; f<T>(x)", jsx = true))
    assertEquals(listOf("(x: T) => x"), of(TokKind.TEXT, "const f = <T>(x: T) => x", jsx = true), "which is why a .tsx file writes <T,>")
    assertEquals(emptyList<String>(), of(TokKind.TEXT, "const f = <T>(x: T) => x", jsx = false))
    assertTrue(tsLex("const a = <div>", true).open)
    assertEquals(listOf("a", "data-id", "aria-label"), of(TokKind.IDENT, "<a data-id={1} aria-label='x' />", jsx = true))
    assertEquals(listOf("frag"), of(TokKind.TEXT, "x = <>frag</>", jsx = true))
  }

  @Test
  fun `a regular expression longer than is looked for is not read as code`() {
    val text = "const x = 0; const re = /" + "a".repeat(600) + ";var y=1;/; x;\nconst after = 2\n"
    val names = of(TokKind.IDENT, text)
    assertTrue("y" !in names, "what stands in it is no code")
    assertTrue("after" in names, "and the next line is")
  }
}
