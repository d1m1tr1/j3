package j3.palette

import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.threads.TranscriptItem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PaletteModelTest {
  private fun rows(vararg ids: String) = PaletteResults(threads = ids.map { PaletteItem.ThreadItem(it, it, "") })

  private fun withModel(search: suspend (String) -> PaletteResults, revision: MutableStateFlow<Long> = MutableStateFlow(0), test: suspend (PaletteModel) -> Unit) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    try {
      runBlocking { test(PaletteModel(scope, "", revision, search)) }
    }
    finally {
      scope.cancel()
    }
  }

  private suspend fun PaletteModel.awaitShown(query: String, rows: Int? = null) = withTimeout(10_000) {
    while (shown.value.query != query || (rows != null && shown.value.results.all.size != rows)) delay(5)
  }

  @Test
  fun `Enter runs nothing while the rows on show belong to an older query`() {
    val slow = CompletableDeferred<Unit>()
    withModel({ query -> if (query == "delete") slow.await(); if (query == "delete") rows("B") else rows("A") }) { model ->
      model.awaitShown("")
      assertEquals("thread:A", model.toRun("")?.key)
      // Typed on; the search for it has not come back.
      model.query.value = "delete"
      assertNull(model.toRun("delete"))
      slow.complete(Unit)
      model.awaitShown("delete")
      assertEquals("thread:B", model.toRun("delete")?.key)
      // The field says something else than the rows were found for.
      assertNull(model.toRun("delet"))
    }
  }

  @Test
  fun `the rows are found again when the index changes, and the selected row stays selected`() {
    var found = rows("A", "B")
    val revision = MutableStateFlow(0L)
    withModel({ found }, revision) { model ->
      model.awaitShown("", rows = 2)
      model.move(true)
      assertEquals("thread:B", model.shown.value.current?.key)
      found = rows("N", "A", "B")
      revision.value = 1
      model.awaitShown("", rows = 3)
      assertEquals("thread:B", model.shown.value.current?.key)
      // The selected row is gone: the first one.
      found = rows("N", "A")
      revision.value = 2
      model.awaitShown("", rows = 2)
      assertEquals("thread:N", model.shown.value.current?.key)
    }
  }

  @Test
  fun `a new query selects the first row, and the selection goes round`() {
    withModel({ query -> if (query == "x") rows("X", "Y") else rows("A", "B", "C") }) { model ->
      model.awaitShown("", rows = 3)
      model.move(false)
      assertEquals("thread:C", model.shown.value.current?.key)
      model.query.value = "x"
      model.awaitShown("x")
      assertEquals("thread:X", model.shown.value.current?.key)
      model.move(true); model.move(true)
      assertEquals("thread:X", model.shown.value.current?.key)
    }
  }

  @Test
  fun `nothing on show runs nothing`() {
    withModel({ PaletteResults() }) { model ->
      model.awaitShown("")
      assertNull(model.toRun(""))
      model.move(true)
      assertNull(model.shown.value.current)
    }
  }

  private fun thread(id: String, updatedAt: Long) = J3Thread(id, "Title $id", "/x", "replay", null, ThreadState.IDLE, null, 0, updatedAt)
  private fun said(text: String) = listOf<TranscriptItem>(TranscriptItem.UserMessage("t1-u", text))

  @Test
  fun `a thread whose transcript cannot be read does not stop the others from being indexed`() {
    val index = MessageIndex()
    val threads = listOf(thread("C", 3), thread("B", 2), thread("A", 1))
    val feeder = MessageIndexFeeder(index, { threads }, { id -> threads.firstOrNull { it.id == id } }, { id -> if (id == "B") throw java.io.IOException("gone") else said("needle $id") })
    feeder.build()
    assertEquals(listOf("C", "A"), index.search("needle").map { it.threadId })
  }

  @Test
  fun `the index takes the threads updated last and follows changes and deletions`() {
    val index = MessageIndex()
    var threads = (1..5).map { thread("T$it", it.toLong()) }.sortedByDescending { it.updatedAt }
    val texts = HashMap<String, String>().apply { for (thread in threads) put(thread.id, "needle") }
    val feeder = MessageIndexFeeder(index, { threads }, { id -> threads.firstOrNull { it.id == id } }, { id -> said(texts.getValue(id)) }, maxThreads = 3)
    feeder.build()
    assertEquals(listOf("T5", "T4", "T3"), index.search("needle").map { it.threadId })
    texts["T4"] = "something else"
    threads = threads.filter { it.id != "T5" }
    feeder.changed(listOf("T4", "T5", "T3"))
    assertEquals(listOf("T3"), index.search("needle").map { it.threadId })
    // One that fails is tried again with the next change, and does not keep the rest from being looked at.
    val failing = MessageIndexFeeder(index, { threads }, { id -> threads.firstOrNull { it.id == id } }, { id -> if (id == "T4") throw java.io.IOException("no") else said("needle again") })
    failing.changed(listOf("T4", "T3"))
    assertTrue(index.search("needle again").map { it.threadId } == listOf("T3"))
  }

  @Test
  fun `the index says when it changed`() {
    val index = MessageIndex()
    val before = index.revision.value
    index.put("A", "T", said("one"))
    val afterPut = index.revision.value
    assertTrue(afterPut > before)
    // Put again as it is: nothing changed.
    index.put("A", "T", said("one"))
    assertEquals(afterPut, index.revision.value)
    index.put("A", "T", said("two"))
    assertTrue(index.revision.value > afterPut)
    val afterChange = index.revision.value
    index.remove("unknown")
    assertEquals(afterChange, index.revision.value)
    index.remove("A")
    assertTrue(index.revision.value > afterChange)
  }
}
