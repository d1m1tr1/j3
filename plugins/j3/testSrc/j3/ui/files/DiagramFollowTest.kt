package j3.ui.files

import j3.diagram.DiagramKind
import j3.diagram.DiagramResult
import j3.diagram.Drawing
import j3.diagram.FILE_LEFT_OUT
import j3.diagram.FILE_TOO_LARGE
import j3.diagram.TEXT_MAX
import j3.diagram.TOO_LARGE
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DiagramFollowTest {
  private val good = DiagramResult.Drawn(DiagramKind.FLOWCHART, Drawing(100f, 50f, emptyList()), "Flowchart")
  private val mistake = DiagramResult.Mistaken("Flowchart", listOf("Line 7: missing bracket.", "Another mistake."))

  @Test
  fun `ten edits settle into one reading half a second after the last key`() = runTest {
    val edits = MutableStateFlow("0")
    val reads = mutableListOf<String>()
    val job = launch {
      fileShown(edits) {
        reads.add(it)
        good
      }.collect {}
    }
    repeat(10) {
      advanceTimeBy(40)
      edits.value = (it + 1).toString()
    }
    advanceTimeBy(500)
    assertTrue(reads.isEmpty())
    runCurrent()
    assertEquals(listOf("10"), reads)
    job.cancelAndJoin()
  }

  @Test
  fun `a key cancels the ongoing read immediately and its late result never appears`() = runTest {
    val edits = MutableStateFlow("old")
    val seen = mutableListOf<FileShown>()
    var cancelled = false
    val job = launch {
      fileShown(edits) {
        if (it == "old") {
          try {
            awaitCancellation()
          }
          catch (_: kotlinx.coroutines.CancellationException) {
            cancelled = true
            withContext(NonCancellable) { delay(50) }
            mistake
          }
        }
        else good
      }.toList(seen)
    }
    advanceTimeBy(501)
    edits.value = "new"
    runCurrent()
    assertTrue(cancelled)
    advanceTimeBy(600)
    assertSame(good.drawing, seen.single().drawing)
    job.cancelAndJoin()
  }

  private fun settledEdits(results: List<DiagramResult>) = fileShown(flow {
    for (i in results.indices) {
      emit(i.toString())
      delay(501)
    }
  }) { results[it.toInt()] }

  @Test
  fun `mistakes keep this pane's drawing until a new one replaces it`() = runTest {
    val other = good.copy(drawing = Drawing(120f, 70f, emptyList()), leftOut = true)
    val results = listOf(good, mistake, mistake, other)
    val states = settledEdits(results).toList()
    assertEquals(FileShown("Flowchart", good.drawing, null, false), states.first())
    assertSame(good.drawing, states[1].drawing)
    assertEquals("Line 7: missing bracket. The drawing is the last one that was read.", states[1].line)
    assertTrue(states[1].red)
    assertEquals(states[1], states[2])
    assertEquals(FileShown("Flowchart", other.drawing, FILE_LEFT_OUT, false), states.last())
    assertEquals(FileShown("Flowchart", null, mistake.lines.first(), true), fileShown(flowOf("bad")) { mistake }.first())
  }

  @Test
  fun `an unsupported or timed out drawing clears the last good diagram`() = runTest {
    val words = "j3 draws flowcharts and sequence diagrams. This is a class diagram."
    for ((result, line) in listOf(DiagramResult.NotDrawn(words) to words, DiagramResult.TooLarge("Flowchart") to TOO_LARGE)) {
      val results = listOf(good, result, mistake)
      val states = settledEdits(results).toList()
      assertNull(states[1].drawing)
      assertFalse(states[1].red)
      assertEquals(line, states[1].line)
      assertNull(states[2].drawing)
    }
  }

  @Test
  fun `oversized files open in Text without reading or changing the next file's layout`() = runTest {
    val source = "a".repeat(TEXT_MAX)
    assertSame(good.drawing, fileShown(flowOf(source)) { good }.first().drawing)
    val state = fileShown(flowOf(source + "a")) { error("oversized file was read") }.first()
    assertNull(state.drawing)
    assertEquals(FILE_TOO_LARGE, state.line)
    assertFalse(state.red)
    for (saved in DiagramLayout.entries) {
      assertEquals(DiagramLayout.TEXT, openingLayout(saved, TEXT_MAX + 1))
      assertEquals(saved, openingLayout(saved, TEXT_MAX))
    }
  }

  @Test
  fun `the same follow starts with no last drawing for each collector`() = runTest {
    val follow = settledEdits(listOf(mistake, good))
    assertSame(good.drawing, follow.toList().last().drawing)
    assertNull(follow.first().drawing)
  }

  @Test
  fun `closing a pane cancels its reader`() = runTest {
    var stopped = false
    val job = launch {
      fileShown(flowOf("reading")) {
        try {
          awaitCancellation()
        }
        finally {
          stopped = true
        }
      }.collect {}
    }
    advanceTimeBy(501)
    job.cancelAndJoin()
    assertTrue(stopped)
  }
}
