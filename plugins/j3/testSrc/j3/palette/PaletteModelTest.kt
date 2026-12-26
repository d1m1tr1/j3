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

  private fun withModel(search: suspend (String) -> PaletteResults, revision: MutableStateFlow<Long> = MutableStateFlow(0), test: suspend (PaletteModel) -> Unit) =
    withAsks({ search(it.query) }, revision, test)

  private fun withAsks(search: suspend (PaletteAsk) -> PaletteResults, revision: MutableStateFlow<Long> = MutableStateFlow(0), test: suspend (PaletteModel) -> Unit) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    try {
      runBlocking { test(PaletteModel(scope, PaletteAsk(""), revision, search)) }
    }
    finally {
      scope.cancel()
    }
  }

  private suspend fun PaletteModel.awaitShown(query: String, rows: Int? = null) = withTimeout(10_000) {
    while (shown.value.asked?.query != query || (rows != null && shown.value.results.all.size != rows)) delay(5)
  }

  private suspend fun PaletteModel.awaitAsked(ask: PaletteAsk) = withTimeout(10_000) { while (shown.value.asked != ask) delay(5) }

  @Test
  fun `Enter runs nothing while the rows on show belong to an older query`() {
    val slow = CompletableDeferred<Unit>()
    withModel({ query -> if (query == "delete") slow.await(); if (query == "delete") rows("B") else rows("A") }) { model ->
      model.awaitShown("")
      assertEquals("thread:A", model.toRun(PaletteAsk(""))?.key)
      // Typed on; the search for it has not come back.
      model.type("delete")
      assertNull(model.toRun(PaletteAsk("delete")))
      slow.complete(Unit)
      model.awaitShown("delete")
      assertEquals("thread:B", model.toRun(PaletteAsk("delete"))?.key)
      // The field says something else than the rows were found for.
      assertNull(model.toRun(PaletteAsk("delet")))
    }
  }

  @Test
  fun `another scope or the box ends the search before it, and Enter runs nothing until the rows for what the palette says have come`() {
    val gates = java.util.concurrent.ConcurrentHashMap<PaletteAsk, CompletableDeferred<Unit>>()
    val ended = java.util.concurrent.CopyOnWriteArrayList<PaletteAsk>()
    val begun = java.util.concurrent.CopyOnWriteArrayList<PaletteAsk>()
    withAsks({ ask ->
      begun += ask
      try { gates[ask]?.await() } catch (e: kotlinx.coroutines.CancellationException) { ended += ask; throw e }
      rows(ask.scope.name + (if (ask.allProjects) "+all" else ""))
    }) { model ->
      val first = PaletteAsk("")
      model.awaitAsked(first)
      assertEquals("thread:ALL", model.toRun(first)?.key)
      // The scope tab is changed: the rows on show are of All still, and Enter runs none of them for Files.
      val files = PaletteAsk("", PaletteScope.FILES)
      gates[files] = CompletableDeferred()
      model.scope(PaletteScope.FILES)
      assertNull(model.toRun(files))
      withTimeout(10_000) { while (files !in begun) delay(5) }
      // The box is ticked while Files is searched: that search is ended, not waited for.
      val boxed = files.copy(allProjects = true)
      gates[boxed] = CompletableDeferred()
      model.allProjects(true)
      withTimeout(10_000) { while (files !in ended) delay(5) }
      assertNull(model.toRun(boxed))
      assertNull(model.toRun(files))
      gates.getValue(boxed).complete(Unit)
      model.awaitAsked(boxed)
      assertEquals("thread:FILES+all", model.toRun(boxed)?.key)
      // What the palette says now is not what the rows were found for.
      assertNull(model.toRun(files))
      assertNull(model.toRun(boxed.copy(scope = PaletteScope.TEXT)))
      assertNull(model.toRun(boxed.copy(query = "x")))
    }
  }

  @Test
  fun `what the last line says of a row that did not open stays until the palette is asked something else`() {
    withModel({ rows("A") }) { model ->
      model.awaitShown("")
      assertNull(model.said.value)
      model.say("a.kt cannot be opened")
      assertEquals("a.kt cannot be opened", model.said.value)
      model.move(true)
      assertEquals("a.kt cannot be opened", model.said.value)
      model.type("x")
      assertNull(model.said.value)
      model.say("again")
      model.scope(PaletteScope.FILES)
      assertNull(model.said.value)
      model.say("again")
      model.allProjects(true)
      assertNull(model.said.value)
      // The same words typed again are no other ask: the line stays.
      model.say("again")
      model.type("x")
      assertEquals("again", model.said.value)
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
      model.type("x")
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
      assertNull(model.toRun(PaletteAsk("")))
      model.move(true)
      assertNull(model.shown.value.current)
    }
  }

  private fun thread(id: String, updatedAt: Long) = J3Thread(id, "Title $id", "/x", "replay", null, ThreadState.IDLE, null, 0, updatedAt)
  private fun said(text: String) = listOf<TranscriptItem>(TranscriptItem.UserMessage("t1-u", text))

  @Test
  fun `an archived thread's messages are not in the index, and leave it when it is archived`() {
    val index = MessageIndex()
    var threads = listOf(thread("B", 2), thread("A", 1).copy(state = ThreadState.SETTLED, archivedAt = 5))
    val feeder = MessageIndexFeeder(index, { threads }, { id -> threads.firstOrNull { it.id == id } }, { id -> said("needle $id") })
    feeder.build()
    assertEquals(listOf("B"), index.search("needle").map { it.threadId })
    threads = listOf(thread("B", 2).copy(state = ThreadState.SETTLED, archivedAt = 6), thread("A", 1).copy(state = ThreadState.SETTLED))
    feeder.changed(listOf("A", "B"))
    assertEquals(listOf("A"), index.search("needle").map { it.threadId })
  }

  @Test
  fun `Codex on 921dc87710 - archived threads take no room of the index`() {
    val index = MessageIndex()
    val threads = listOf(thread("C", 3).copy(state = ThreadState.SETTLED, archivedAt = 9), thread("B", 2).copy(state = ThreadState.SETTLED, archivedAt = 9), thread("A", 1))
    MessageIndexFeeder(index, { threads }, { id -> threads.firstOrNull { it.id == id } }, { id -> said("needle $id") }, maxThreads = 2).build()
    assertEquals(listOf("A"), index.search("needle").map { it.threadId })
  }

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

  @Test
  fun `open beside has the key of the system`() {
    assertEquals(PaletteKey.BESIDE, enterKey(meta = true, ctrl = false, alt = false, mac = true))
    assertEquals(PaletteKey.BESIDE, enterKey(meta = false, ctrl = true, alt = false, mac = false))
    assertEquals(PaletteKey.OPEN, enterKey(meta = false, ctrl = true, alt = false, mac = true))
    assertEquals(PaletteKey.ADD, enterKey(meta = false, ctrl = false, alt = true, mac = false))
  }
}
