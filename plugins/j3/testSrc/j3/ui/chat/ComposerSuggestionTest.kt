package j3.ui.chat

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.text.TextRange
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ComposerSuggestionTest {
  private val input = TextFieldState()
  private val offered = Suggesting(suggestionsFor(SuggestionInput(
    turnEnded = true, waits = false, uncommitted = true, lastMessage = "I fixed the parser. Tests not run.",
  )))

  @Test
  fun `Tab cycles in the composer and Esc clears only the untouched suggestion`() {
    assertNull(input.suggestionKey(Key.Tab, offered, press = true, menu = true))
    assertEquals(offered, input.suggestionKey(Key.Tab, offered, press = false, menu = false))
    assertEquals("", input.text.toString())
    val first = input.suggestionKey(Key.Tab, offered, press = true, menu = false)!!
    assertEquals("Run the tests", input.text.toString())
    assertEquals(TextRange(input.text.length), input.selection)
    val second = input.suggestionKey(Key.Tab, first, press = true, menu = false)!!
    assertEquals("Commit these changes", input.text.toString())
    val dismissed = input.suggestionKey(Key.Escape, second, press = true, menu = false)!!
    assertTrue(dismissed.over)
    assertEquals("", input.text.toString())
    assertNull(input.suggestionKey(Key.Tab, dismissed, press = true, menu = false))
  }

  @Test
  fun `Right accepts once and the composer leaves a draft alone`() {
    val first = input.suggestionKey(Key.DirectionRight, offered, press = true, menu = false)!!
    assertEquals("Run the tests", input.text.toString())
    assertNull(input.suggestionKey(Key.DirectionRight, first, press = true, menu = false))
    input.edit { replace(0, length, "My draft") }
    for (key in listOf(Key.Tab, Key.DirectionRight, Key.Escape, Key.Enter)) {
      assertNull(input.suggestionKey(key, first, press = true, menu = false))
      assertNull(input.suggestionKey(key, offered, press = true, menu = false))
    }
    assertEquals("My draft", input.text.toString())
  }
}
