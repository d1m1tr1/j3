package j3.ui.chat

import j3.agents.AgentDefinitions
import j3.agents.agentTest
import j3.sessions.ThreadSession
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChatRebuildTest {
  private suspend fun ChatViewModel.await(what: (ChatState) -> Boolean): ChatState = withTimeout(10_000) { state.first(what) }

  private fun tabs(store: ThreadStore, background: kotlinx.coroutines.CoroutineScope, count: Int): List<Pair<String, ChatViewModel>> = (1..count).map { n ->
    val id = store.create("/tmp", "replay", null, "Thread $n").id
    id to ChatViewModel(id, store, ThreadSession(id, store, AgentDefinitions.replay, background), "Replay", AgentDefinitions.replay.modes, background).loaded()
  }

  /** The collectors of the revision run on their own threads: a pause that is long enough for all of them to have looked. */
  private suspend fun settle() = delay(400)

  /**
   * Waits until no tab has rebuilt for a second. Each tab reads its thread and the others' records at start, and on a slow
   * machine that is not over after the fixed [settle] pause: a count taken then is not a baseline.
   */
  private suspend fun settleStart(all: List<Pair<String, ChatViewModel>>) {
    var counts = all.map { it.second.rebuilds }
    var quietSince = System.nanoTime()
    while (System.nanoTime() - quietSince < 1_000_000_000L) {
      delay(50)
      val now = all.map { it.second.rebuilds }
      if (now != counts) { counts = now; quietSince = System.nanoTime() }
    }
  }

  @Test
  fun `a streamed chunk of one thread rebuilds that tab only, with five tabs open`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val all = tabs(store, background, 5)
      settleStart(all)
      val before = all.map { it.second.rebuilds }
      val (id, model) = all.first()
      repeat(20) { n -> store.append(id, TranscriptItem.Notice("chunk-$n", "chunk $n", isError = false)) }
      // The tab of the changed thread shows the last chunk.
      assertTrue(model.await { s -> s.items.any { it.key == "chunk-19" } }.items.isNotEmpty())
      settle()
      val after = all.map { it.second.rebuilds }
      println("rebuilds per tab for 20 chunks of the first thread: before=$before after=$after")
      assertTrue(after[0] > before[0], "the tab of the changed thread rebuilt")
      assertEquals(before.drop(1), after.drop(1), "the four other tabs did not rebuild")
    }
  }

  @Test
  fun `a change of another thread's own record rebuilds the tabs, as they may list it`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val all = tabs(store, background, 3)
      settle()
      val before = all.map { it.second.rebuilds }
      store.update(all[0].first) { it.copy(title = "Renamed") }
      all[0].second.await { it.title == "Renamed" }
      settle()
      val after = all.map { it.second.rebuilds }
      assertTrue(after.indices.all { after[it] > before[it] }, "before=$before after=$after")
    }
  }

  @Test
  fun `the last change is shown when a thread ends its turn after chunks`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val all = tabs(store, background, 2)
      val (id, model) = all.first()
      store.update(id) { it.copy(state = j3.threads.ThreadState.WORKING) }
      model.await { it.running }
      repeat(10) { n -> store.append(id, TranscriptItem.Notice("c-$n", "c $n", isError = false)) }
      store.update(id) { it.copy(state = j3.threads.ThreadState.IDLE) }
      assertTrue(!model.await { !it.running && it.items.any { i -> i.key == "c-9" } }.running)
    }
  }

  private class BreakableStore : ThreadStore() {
    @Volatile var broken = false
    override fun transcript(id: String): List<TranscriptItem> {
      if (broken) throw java.io.UncheckedIOException(java.io.IOException("the disk said no"))
      return super.transcript(id)
    }
  }

  @Test
  fun `a failed read is read again by the next change of the store, though nothing of this thread changed`() = withTempHome {
    agentTest { background ->
      val store = BreakableStore()
      val id = store.create("/tmp", "replay", null, "Mine").id
      val other = store.create("/tmp", "replay", null, "Other").id
      val model = ChatViewModel(id, store, ThreadSession(id, store, AgentDefinitions.replay, background), "Replay", AgentDefinitions.replay.modes, background).loaded()
      settle()
      store.broken = true
      // A direct refresh, as a picker that opens does: the read fails and the store is as it was.
      model.pickerOpened().join()
      assertTrue(model.await { it.readProblem != null }.readProblem != null)
      store.broken = false
      // A chunk of the other thread: nothing of this thread changed.
      store.append(other, TranscriptItem.Notice("n-1", "chunk", isError = false))
      assertEquals(null, model.await { it.readProblem == null }.readProblem)
    }
  }
}
