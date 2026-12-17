package j3.diagram

import java.time.Duration
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertTimeout
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ReaderTortureTest {
  @Test
  fun flowcharts() {
    assertTimeout(Duration.ofSeconds(5)) {
      val random = Random(20261210)
      fun check(text: String) {
        val result = readFlowchart(text)
        if (result is Read.Bad) {
          assertTrue(result.mistakes.size in 1..3)
          assertTrue(result.mistakes.all { it.text.length <= 120 })
        }
      }
      val head = "flowchart TD\n"
      repeat(300) { check(head + random.nextBytes(500).decodeToString()) }
      val parts = listOf("A", "-->", "-.", "==", "|", "[", "((", "\"", "&", ";", "subgraph", "end", "<br>", "\n", "%%")
      repeat(500) { check(head + buildString { repeat(100) { append(parts.random(random)) } }) }
      val sample = head + "A[Paste] --> B{Has pictures?}\nB -->|yes| C[Attach pictures]\nB -->|no| D(Has text?)\nC --> E[Insert text]\nD -->|yes| E"
      for (length in 0..sample.length) check(sample.take(length))
      check(head + "subgraph x\n".repeat(10000))
      check(head + "[".repeat(60000))
    }
  }
}
