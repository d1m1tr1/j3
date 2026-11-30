package j3.ui.chat

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class InlineCodeGroundTest {
  private val ground = Color(0xFF2B2D30)

  @Test
  fun `the ranges of inline code are the spans with its ground`() {
    val text = buildAnnotatedString {
      append("Read (")
      pushStyle(SpanStyle(background = ground)); append("acp-jvm"); pop()
      append(", ")
      pushStyle(SpanStyle(fontWeight = FontWeight.Bold)); append("bold"); pop()
      pushStyle(SpanStyle(background = Color.Red)); append("other"); pop()
      pushStyle(SpanStyle(background = ground)); append("x"); pop()
    }
    assertEquals(listOf(6 until 13, 24 until 25), codeRanges(text, ground))
  }

  @Test
  fun `text with no code has no ranges, and an empty span none`() {
    assertEquals(emptyList<IntRange>(), codeRanges(buildAnnotatedString { append("plain") }, ground))
    assertEquals(emptyList<IntRange>(), codeRanges(buildAnnotatedString { append("ab"); addStyle(SpanStyle(background = ground), 1, 1) }, ground))
  }

  @Test
  fun `code over two lines has a piece on each`() {
    // Lines of 0..10 and 10..20; code from 7 to 14.
    assertEquals(listOf(7 until 10, 10 until 14), linePieces(7 until 14, listOf(0 until 10, 10 until 20)))
    assertEquals(listOf(12 until 14), linePieces(12 until 14, listOf(0 until 10, 10 until 20)))
    assertEquals(emptyList<IntRange>(), linePieces(30 until 34, listOf(0 until 10, 10 until 20)))
  }

  @Test
  fun `the ground of inline code is opaque in both themes, so two layers of it look like one`() {
    for (dark in listOf(false, true)) assertEquals(1f, inlineCodeGround(dark).alpha)
    assertEquals(Color(0xFF2B2D30), inlineCodeGround(dark = true))
  }
}
