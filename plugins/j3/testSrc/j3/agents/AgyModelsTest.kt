package j3.agents

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class AgyModelsTest {
  @Test
  fun `the rows of agy models are id and label`() {
    val output = "gemini-4-hydrogen-low\tGemini 4 Hydrogen (Low)\n" +
                 "gemini-4-hydrogen-medium\tGemini 4 Hydrogen (Medium)\n" +
                 "gemini-4-hydrogen-high\tGemini 4 Hydrogen (High)\n" +
                 "gemini-4-hydrogen-xhigh\tGemini 4 Hydrogen (XHigh)\n"
    assertEquals(
      listOf(
        ModelChoice("gemini-4-hydrogen-low", "Gemini 4 Hydrogen (Low)"),
        ModelChoice("gemini-4-hydrogen-medium", "Gemini 4 Hydrogen (Medium)"),
        ModelChoice("gemini-4-hydrogen-high", "Gemini 4 Hydrogen (High)"),
        ModelChoice("gemini-4-hydrogen-xhigh", "Gemini 4 Hydrogen (XHigh)"),
      ),
      parseAgyModels(output),
    )
  }

  @Test
  fun `progress, header and blank lines are no rows`() {
    for (line in listOf("Fetching models…\n", "id\tlabel\n", "ID\tLabel\n", "model\tname\n", "\n", "has space\tX\n", "\tno id\n", "no-label\t\n")) {
      assertEquals(emptyList<ModelChoice>(), parseAgyModels(line), line)
    }
    assertEquals(listOf(ModelChoice("a-low", "A (Low)"), ModelChoice("a-high", "A (High)")),
                 parseAgyModels("Fetching models…\r\nid\tlabel\r\na-low\tA (Low)\r\n\r\na-high\tA (High)\r\na-low\tA again\r\n"))
  }

  @Test
  fun `the older form without a tab is not read`() {
    assertEquals(emptyList<ModelChoice>(), parseAgyModels("Gemini 3 Pro (High)\n"))
  }
}
