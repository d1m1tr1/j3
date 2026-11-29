package j3.ui.chat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ShowsWholeTest {
  @Test
  fun `text of letters, marks, plain spaces and line breaks is drawn whole`() {
    for (text in listOf("", "rm -rf build", "git commit -m \"é ü ñ 你好 😀\"", "make test\nmake lint", "a/b_c-d.kt", "naïve café"))
      assertTrue(showsWhole(text), text)
  }

  @Test
  fun `a soft hyphen is not drawn`() {
    assertFalse(showsWhole("A­B"))
    assertEquals("A⟨U+00AD⟩B", visible("A­B"))
  }

  @Test
  fun `a character of no width is not drawn`() {
    for (ch in listOf('​', '‌', '‍', '⁠', '﻿')) assertFalse(showsWhole("a${ch}b"), "U+%04X".format(ch.code))
    assertEquals("a⟨U+200B⟩b", visible("a​b"))
  }

  @Test
  fun `a control of the direction of writing is not drawn`() {
    for (ch in listOf('؜', '‎', '‏', '‪', '‫', '‬', '‭', '‮', '⁦', '⁧', '⁨', '⁩'))
      assertFalse(showsWhole("a${ch}b"), "U+%04X".format(ch.code))
    assertEquals("x⟨U+202E⟩txt.exe", visible("x‮txt.exe"))
  }

  @Test
  fun `any other format or control character is not drawn, a tab and a carriage return among them`() {
    for (ch in listOf('\t', '\r', '\u0000', '\u001B', '\u007F', '\u0085', '᠎', '￹', ' ', ' '))
      assertFalse(showsWhole("a${ch}b"), "U+%04X".format(ch.code))
    // A tag character, above the first plane.
    assertFalse(showsWhole("a" + String(Character.toChars(0xE0041)) + "b"))
    assertEquals("a⟨U+E0041⟩b", visible("a" + String(Character.toChars(0xE0041)) + "b"))
    assertEquals("a⟨U+0009⟩b", visible("a\tb"))
  }

  @Test
  fun `a space that is not the plain one, and a letter that is drawn as nothing, are not drawn`() {
    for (ch in listOf(' ', ' ', '　', 'ㅤ', '⠀', 'ᅟ', '️', '͏')) assertFalse(showsWhole("a${ch}b"), "U+%04X".format(ch.code))
  }

  @Test
  fun `a surrogate without its pair, and a code point that names no character, are not drawn`() {
    assertFalse(showsWhole("a\uD83Db"))
    assertFalse(showsWhole("a\uDE00"))
    assertEquals("a⟨U+D83D⟩b", visible("a\uD83Db"))
    assertFalse(showsWhole("a￿b"))
    assertFalse(showsWhole("ab"))
  }

  @Test
  fun `the runs of a text say which of them stand for a character that is not drawn`() {
    assertEquals(listOf(Piece("A", false), Piece("⟨U+00AD⟩", true), Piece("B", false)), visiblePieces("A­B"))
    assertEquals(listOf(Piece("plain", false)), visiblePieces("plain"))
    // The same letters typed out are text, not the name of a character.
    assertEquals(listOf(Piece("A⟨U+00AD⟩B", false)), visiblePieces("A⟨U+00AD⟩B"))
    assertEquals(emptyList<Piece>(), visiblePieces(""))
  }
}
