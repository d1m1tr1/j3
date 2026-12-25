package j3.ui.chat

import j3.agents.AgentDefinition
import j3.agents.AgentDefinitions
import j3.permissions.PermissionMode
import j3.agents.agentTest
import j3.agents.replay.ReplayAgent
import j3.sessions.ThreadSession
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import j3.threads.ThreadState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChatViewModelTest {
  private class Fixture(val store: ThreadStore, val id: String, val model: ChatViewModel, val session: ThreadSession)

  private fun fixture(background: CoroutineScope): Fixture {
    val store = ThreadStore()
    val id = store.create("/tmp", "replay", null, "New thread").id
    val session = ThreadSession(id, store, AgentDefinitions.replay, background)
    return Fixture(store, id, ChatViewModel(id, store, session, AgentDefinitions.replay.name, AgentDefinitions.replay.modes, background).loaded(), session)
  }

  @Test
  fun `Send result of a card sends the run that was shown, and a result taken out of the queue is the card's again`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val cards = j3.threads.RunYourselfCards.of(f.store)
      val key = cards.offer(f.id, "echo j3", "/tmp", "why")!!
      fun state() = j3.threads.runState(f.store.transcript(f.id).filterIsInstance<TranscriptItem.RunYourself>().single())
      fun messages() = f.store.transcript(f.id).filterIsInstance<TranscriptItem.UserMessage>()
      cards.apply(f.id, key, j3.threads.RunEvent.Run(1))
      cards.apply(f.id, key, j3.threads.RunEvent.Finished(3, "first"))
      cards.apply(f.id, key, j3.threads.RunEvent.Run(2))
      cards.apply(f.id, key, j3.threads.RunEvent.Finished(0, "second"))
      // A press that saw the first run sends nothing.
      assertFalse(f.model.sendRunResult(key, 1))
      assertEquals(j3.threads.RunYourself.Ended(0, "second"), state())
      assertEquals(0, messages().size)
      // Behind a turn that waits for the user the result waits in the queue, and the card says it was sent.
      f.model.send("showcase")
      f.model.await { s -> s.items.any { it is TranscriptItem.Permission && !it.resolved } }
      assertTrue(f.model.sendRunResult(key, 2))
      val queued = f.model.await { it.queued.isNotEmpty() }.queued.single()
      assertTrue("second" in queued.text && "Exit code: 0" in queued.text)
      assertEquals(j3.threads.RunYourself.Sent, state())
      // The user takes it out of the queue: it was not sent, and the card has its result and its buttons again.
      // In a tab that was opened after the result was queued, as after the first was closed.
      val reopened = ChatViewModel(f.id, f.store, f.session, AgentDefinitions.replay.name, AgentDefinitions.replay.modes, background).loaded()
      reopened.removeQueued(queued.id)
      withTimeout(5_000) { while (state() == j3.threads.RunYourself.Sent) kotlinx.coroutines.delay(10) }
      assertEquals(j3.threads.RunYourself.Ended(0, "second"), state())
      assertEquals(emptyList<String>(), f.model.await { it.queued.isEmpty() }.queued.map { it.id })
      assertTrue(f.model.sendRunResult(key, 2))
      assertEquals(j3.threads.RunYourself.Sent, state())
    }
  }

  @Test
  fun `a queued result names its card and its run, and of two that read the same the one that leaves the queue is restored`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val cards = j3.threads.RunYourselfCards.of(f.store)
      val keys = (1..2).map { cards.offer(f.id, "echo same", "/tmp", "why")!! }
      fun state(key: String) = j3.threads.runState(f.store.transcript(f.id).filterIsInstance<TranscriptItem.RunYourself>().last { it.key == key })
      for (key in keys) {
        cards.apply(f.id, key, j3.threads.RunEvent.Run(1))
        cards.apply(f.id, key, j3.threads.RunEvent.Finished(0, "same"))
      }
      f.model.send("showcase")
      f.model.await { s -> s.items.any { it is TranscriptItem.Permission && !it.resolved } }
      for (key in keys) assertTrue(f.model.sendRunResult(key, 1))
      val queued = f.model.await { it.queued.size == 2 }.queued
      assertEquals(queued[0].text, queued[1].text)
      assertEquals(keys.map { j3.threads.RunRef(it, 1) }, queued.map { it.runCard })
      // A card whose message waits is not sent again.
      assertFalse(f.model.sendRunResult(keys[0], 1))
      assertEquals(2, f.model.state.value.queued.size)
      // The first of the two leaves the queue: its card, and not the other, has its result again.
      f.model.removeQueued(queued[0].id)
      withTimeout(5_000) { while (state(keys[0]) == j3.threads.RunYourself.Sent) kotlinx.coroutines.delay(10) }
      assertEquals(j3.threads.RunYourself.Ended(0, "same") to j3.threads.RunYourself.Sent, state(keys[0]) to state(keys[1]))
      // The session drops a message by other ways than the two buttons (a Stop before it reached the agent, a thread
      // that settles): whoever drops it, the card has its result again. Here the session is asked itself.
      assertTrue(f.model.sendRunResult(keys[0], 1))
      val again = f.model.await { it.queued.size == 2 }.queued.last()
      assertEquals(j3.threads.RunRef(keys[0], 1), again.runCard)
      assertTrue(f.session.removeQueued(again.id))
      withTimeout(5_000) { while (state(keys[0]) == j3.threads.RunYourself.Sent) kotlinx.coroutines.delay(10) }
      // Taken back for editing, the other has its result again too.
      assertEquals(queued[1].text, f.model.editQueued(queued[1].id)?.text)
      withTimeout(5_000) { while (state(keys[1]) == j3.threads.RunYourself.Sent) kotlinx.coroutines.delay(10) }
      assertEquals(j3.threads.RunYourself.Ended(0, "same"), state(keys[1]))
    }
  }

  @Test
  fun `Remove and Edit of a queued result take the row out at once and leave the card's file work to another thread`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val cards = j3.threads.RunYourselfCards.of(f.store)
      val key = cards.offer(f.id, "echo j3", "/tmp", "why")!!
      fun state() = j3.threads.runState(f.store.transcript(f.id).filterIsInstance<TranscriptItem.RunYourself>().last { it.key == key })
      cards.apply(f.id, key, j3.threads.RunEvent.Run(1))
      cards.apply(f.id, key, j3.threads.RunEvent.Finished(0, "out"))
      val later = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()
      f.model.afterDrop = { later += it }
      f.model.send("showcase")
      f.model.await { s -> s.items.any { it is TranscriptItem.Permission && !it.resolved } }
      for (press in listOf<(String) -> Unit>({ f.model.removeQueued(it) }, { f.model.editQueued(it) })) {
        assertTrue(f.model.sendRunResult(key, 1))
        val queued = f.model.await { it.queued.isNotEmpty() }.queued.single()
        val written = f.store.transcript(f.id).size
        press(queued.id)
        // When the press returns the row is gone, and nothing was written to the thread: that is left for later.
        assertEquals(emptyList<String>(), f.session.queued.value.map { it.id })
        assertEquals(written, f.store.transcript(f.id).size)
        assertEquals(j3.threads.RunYourself.Sent, state())
        assertEquals(1, later.size)
        later.removeAt(0)()
        assertEquals(j3.threads.RunYourself.Ended(0, "out"), state())
        // The view learns of the removal after the press: until it has, it still shows the row, and the next pass
        // would take that gone row for its own and press on nothing.
        f.model.await { it.queued.isEmpty() }
      }
    }
  }

  @Test
  fun `the end of a command reaches its card also when the tab that started it is closed`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val id = store.create("/tmp", "replay", null, "New thread").id
      val session = ThreadSession(id, store, AgentDefinitions.replay, background)
      class Said(val stopping: () -> Unit, val ended: (Int?, String) -> Unit)
      val said = kotlinx.coroutines.CompletableDeferred<Said>()
      val terminal = RunTerminal(run = { _, _, _, _, started, stopping, ended -> started(null); said.complete(Said(stopping, ended)) }, show = { _, _ -> })
      val tab = CoroutineScope(background.coroutineContext + kotlinx.coroutines.Job())
      val model = ChatViewModel(id, store, session, AgentDefinitions.replay.name, AgentDefinitions.replay.modes, tab, runTerminal = terminal).loaded()
      val cards = j3.threads.RunYourselfCards.of(store)
      val key = cards.offer(id, "sleep 30", "/tmp", "why")!!
      fun state() = j3.threads.runState(store.transcript(id).filterIsInstance<TranscriptItem.RunYourself>().single())
      model.runYourself(key).join()
      val terminalSays = withTimeout(5_000) { said.await() }
      // The tab is closed while the command runs. Then its terminal is closed, and later the process is gone.
      tab.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
      terminalSays.stopping()
      withTimeout(5_000) { while (state() !is j3.threads.RunYourself.Stopping) kotlinx.coroutines.delay(10) }
      terminalSays.ended(143, "")
      withTimeout(5_000) { while (state() !is j3.threads.RunYourself.Ended) kotlinx.coroutines.delay(10) }
      assertEquals(j3.threads.RunYourself.Ended(143, ""), state())
    }
  }

  @Test
  fun `a settled thread takes no message from its box, by Send or by Steer, and says so to the box`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.store.update(f.id) { it.copy(state = j3.threads.ThreadState.SETTLED) }
      assertEquals(false, f.model.send("keep these words"))
      assertEquals(false, f.model.steer("keep these words"))
      kotlinx.coroutines.delay(200)
      assertEquals(0, f.store.transcript(f.id).size)
      // Opened again, the thread takes the message.
      f.store.update(f.id) { it.copy(state = j3.threads.ThreadState.IDLE) }
      assertEquals(true, f.model.send("count"))
      kotlinx.coroutines.withTimeout(10_000) { while (f.store.get(f.id)?.state != j3.threads.ThreadState.IDLE || f.store.transcript(f.id).isEmpty()) kotlinx.coroutines.delay(20) }
    }
  }

  @Test
  fun `the selection of a thread goes with its next message once, is shown until then, and a message of another thread or a command takes none`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val heard = java.util.concurrent.CopyOnWriteArrayList<String>()
      val agent = j3.agents.AgentDefinition("fake", "Fake") {
        object : j3.agents.AgentConnection {
          override suspend fun start(cwd: java.nio.file.Path, resumeSessionId: String?, onStatus: (String) -> Unit) = j3.agents.SessionInfo("s", emptyList(), null)
          override fun prompt(text: String) = kotlinx.coroutines.flow.flow {
            heard += text
            emit(j3.agents.AgentEvent.TurnEnded("end_turn"))
          }
          override suspend fun answerPermission(requestId: String, choiceId: String?) {}
          override suspend fun selectModel(modelId: String) {}
          override suspend fun selectEffort(effortId: String) {}
          override suspend fun selectMode(modeId: String) = true
          override suspend fun cancel() {}
          override fun close() {}
        }
      }
      val held = j3.ui.files.LiveSelections()
      fun model(id: String) = ChatViewModel(id, store, ThreadSession(id, store, agent, background), "Fake", emptyList(), background, selections = held).loaded()
      val one = store.create("/tmp", "fake", null, "New thread").id
      val two = store.create("/tmp", "fake", null, "New thread").id
      val first = model(one)
      val second = model(two)
      val sel = j3.ui.files.LiveSelection(one, "src/Box.kt", 3, 5)
      held.set("editor", sel, folder = "/tmp") { "val a = 1" }
      assertEquals(sel, first.await { it.selection != null }.selection)
      assertNull(second.state.value.selection)
      suspend fun idle(id: String, messages: Int) = withTimeout(10_000) {
        while (store.get(id)?.state != j3.threads.ThreadState.IDLE || store.transcript(id).count { it is TranscriptItem.UserMessage } < messages) kotlinx.coroutines.delay(20)
      }
      // Sent from the other thread: nothing of this one goes, and the chip stays.
      assertTrue(second.send("in the other thread"))
      idle(two, 1)
      assertEquals(listOf("in the other thread"), heard.toList())
      assertEquals(sel, first.state.value.selection)
      // A command of the agent goes alone, and the selection waits for the message after it.
      assertTrue(first.send("/usage"))
      idle(one, 1)
      assertEquals("/usage", heard.last())
      assertEquals(sel, first.state.value.selection)
      // The message takes it, and the chip is gone.
      assertTrue(first.send("rename these"))
      idle(one, 2)
      assertEquals(j3.sessions.withSelections(listOf(j3.sessions.SelectionPayload("src/Box.kt", 3, 5, "val a = 1")), "rename these"), heard.last())
      assertNull(first.await { it.selection == null }.selection)
      assertEquals(listOf(j3.threads.SelectionRef("src/Box.kt", 3, 5)), store.transcript(one).filterIsInstance<TranscriptItem.UserMessage>().last().selections)
      assertTrue(first.send("and the tests"))
      idle(one, 3)
      assertEquals("and the tests", heard.last())
      // Closed with its cross, a selection does not go; a pinned one does, and can be taken out before.
      held.set("editor", sel.copy(endLine = 9), folder = "/tmp") { "more" }
      first.await { it.selection != null }
      first.dismissSelection()
      first.await { it.selection == null }
      held.pin(one, j3.sessions.SelectionPayload("src/Pinned.kt", 1, 2, "p"), "/tmp")
      held.pin(one, j3.sessions.SelectionPayload("src/Gone.kt", 1, 1, null), "/tmp")
      assertEquals(2, first.await { it.pinned.size == 2 }.pinned.size)
      first.unpinSelection(j3.sessions.SelectionPayload("src/Gone.kt", 1, 1, null).key)
      first.await { it.pinned.size == 1 }
      assertTrue(first.send("with the pinned one"))
      idle(one, 4)
      assertEquals(j3.sessions.withSelections(listOf(j3.sessions.SelectionPayload("src/Pinned.kt", 1, 2, "p")), "with the pinned one"), heard.last())
      assertTrue(first.await { it.pinned.isEmpty() }.pinned.isEmpty())
    }
  }

  @Test
  fun `a message that the thread does not take leaves the selection where it was`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val held = j3.ui.files.LiveSelections()
      val model = ChatViewModel(f.id, f.store, ThreadSession(f.id, f.store, AgentDefinitions.replay, background), "Replay", AgentDefinitions.replay.modes, background, selections = held).loaded()
      val sel = j3.ui.files.LiveSelection(f.id, "src/Box.kt", 3, 5)
      held.set("editor", sel, folder = "/tmp") { "val a = 1" }
      held.pin(f.id, j3.sessions.SelectionPayload("src/Pinned.kt", 1, 2, "p"), "/tmp")
      model.await { it.selection != null && it.pinned.size == 1 }
      f.store.update(f.id) { it.copy(state = j3.threads.ThreadState.SETTLED) }
      assertFalse(model.send("keep these words"))
      assertEquals(sel to 1, held.shown(f.id) to held.pinned(f.id).size)
      // The thread works in another folder by now: what was selected and pinned in the first is not shown for it, and does not go.
      f.store.update(f.id) { it.copy(state = j3.threads.ThreadState.IDLE, projectPath = "/tmp/elsewhere") }
      assertEquals(null to 0, model.await { it.selection == null && it.pinned.isEmpty() }.let { it.selection to it.pinned.size })
    }
  }

  @Test
  fun `a turn keeps running when the tab that started it is closed`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val id = store.create("/tmp", "replay", ReplayAgent.SLOW, "New thread").id
      val session = ThreadSession(id, store, AgentDefinitions.replay, background)
      val tab = CoroutineScope(background.coroutineContext + SupervisorJob())
      val model = ChatViewModel(id, store, session, "Replay", AgentDefinitions.replay.modes, tab)
      model.send("long")
      model.await { s -> s.items.any { it is TranscriptItem.AgentMessage } }
      tab.cancel()
      // The turn writes on with no tab: its text grows by ten chunks. It is stopped then, not waited for to its end,
      // because how long its 200 steps take depends on the machine.
      fun written() = store.transcript(id).filterIsInstance<TranscriptItem.AgentMessage>().sumOf { it.text.length }
      val atClose = written()
      withTimeout(20_000) { while (written() < atClose + 10 * 5) delay(50) }
      assertEquals(ThreadState.WORKING, store.get(id)!!.state)
      session.stop()
      withTimeout(20_000) { while (store.get(id)!!.state != ThreadState.IDLE) delay(50) }
      assertTrue(written() < 200 * 5, "the turn was stopped before its end")
    }
  }

  private suspend fun ChatViewModel.await(what: (ChatState) -> Boolean): ChatState = withTimeout(10_000) { state.first(what) }

  @Test
  fun `the view is made without waiting for the store, and shows the conversation once it is read off the caller's thread`() = withTempHome {
    agentTest { background ->
      val first = ThreadStore()
      val id = first.create("/tmp", "replay", null, "New thread").id
      first.append(id, TranscriptItem.UserMessage("u1", "hello"))
      first.flush(id)
      // A store of a new run: the transcript is not read yet, and reading it takes the store's lock.
      val store = ThreadStore()
      val session = ThreadSession(id, store, AgentDefinitions.replay, background)
      val lock = ThreadStore::class.java.getDeclaredField("lock").apply { isAccessible = true }.get(store)
      val held = java.util.concurrent.CountDownLatch(1)
      val release = java.util.concurrent.CountDownLatch(1)
      val holder = Thread { synchronized(lock) { held.countDown(); release.await() } }
      holder.start()
      held.await()
      val made = java.util.concurrent.CompletableFuture.supplyAsync {
        ChatViewModel(id, store, session, AgentDefinitions.replay.name, AgentDefinitions.replay.modes, background)
      }
      val model = try { made.get(2, java.util.concurrent.TimeUnit.SECONDS) } finally { release.countDown() }
      holder.join()
      // Before the read the view is the empty ground: loading, no text.
      val loaded = model.await { !it.loading }
      assertEquals(listOf("hello"), loaded.items.filterIsInstance<TranscriptItem.UserMessage>().map { it.text })
    }
  }

  @Test
  fun `a first read that fails ends the loading and says so`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val id = store.create("/tmp", "replay", null, "New thread").id
      val session = ThreadSession(id, store, AgentDefinitions.replay, background)
      val model = ChatViewModel(id, store, session, "Replay", AgentDefinitions.replay.modes, background, allAgents = { throw IllegalStateException("broken") })
      val shown = model.await { !it.loading }
      assertEquals(THREAD_NOT_READ, shown.readProblem)
      assertFalse(shown.canSend)
      // Nor does a press of Enter send anything: the thread could not be read.
      assertFalse(model.send("hello"))
      assertFalse(model.steer("hello"))
    }
  }

  /** A store whose reads of a transcript fail while [broken]: the disk said no. */
  private class BreakableStore : ThreadStore() {
    @Volatile var broken = false
    override fun transcript(id: String): List<TranscriptItem> {
      if (broken) throw java.io.UncheckedIOException(java.io.IOException("the disk said no"))
      return super.transcript(id)
    }
  }

  @Test
  fun `a read that fails after a good one keeps what was shown, says so, and takes no answer, no send-now and no message until a read succeeds`() = withTempHome {
    agentTest { background ->
      val store = BreakableStore()
      val id = store.create("/tmp", "replay", null, "New thread").id
      val session = ThreadSession(id, store, AgentDefinitions.replay, background)
      val model = ChatViewModel(id, store, session, "Replay", AgentDefinitions.replay.modes, background).loaded()
      model.send("showcase")
      val waiting = model.await { s -> s.items.any { it is TranscriptItem.Permission && !it.resolved } }
      val permission = waiting.items.filterIsInstance<TranscriptItem.Permission>().single()
      model.send("count")
      val queued = model.await { it.queued.isNotEmpty() }.queued.single()
      store.broken = true
      store.update(id) { it.copy(title = "read again") }
      val stale = model.await { it.readProblem != null }
      assertEquals(THREAD_NOT_READ_AGAIN, stale.readProblem)
      // What was read last is still shown; Enter approves nothing.
      assertTrue(stale.items.any { it.key == permission.key })
      assertEquals(null, stale.enter)
      assertFalse(stale.takesAnswers)
      assertEquals(null, model.answer(permission.key, "allow", permission.revision))
      assertFalse(model.sendNow(queued.id))
      assertFalse(model.answerQuestion("any", null))
      assertFalse(model.send("more"))
      assertFalse(model.continueAtReset())
      // Nor is a waiting message taken back by ⌥↑: the row is only shown.
      assertEquals(null, model.editQueued(queued.id))
      store.broken = false
      // Nothing of it reached the session: the request still waits and the message still waits behind the turn.
      assertTrue((store.transcript(id).first { it.key == permission.key } as TranscriptItem.Permission).resolved.not())
      assertEquals(listOf(queued.id), session.queued.value.map { it.id })
      // A read that succeeds gives the buttons back.
      store.update(id) { it.copy(title = "read once more") }
      val back = model.await { it.readProblem == null && it.title == "read once more" }
      assertTrue(back.takesAnswers)
      assertTrue(model.answer(permission.key, "allow", permission.revision) != null)
      model.await { s -> !s.running && s.queued.isEmpty() && s.items.count { it is TranscriptItem.UserMessage } == 2 && s.items.last() is TranscriptItem.AgentMessage }
    }
  }

  @Test
  fun `the first state is loading and holds no text`() {
    val state = loadingChatState("Replay", AgentDefinitions.replay.modes)
    assertTrue(state.loading)
    assertTrue(state.items.isEmpty())
    assertEquals("", state.title)
    assertFalse(state.canSend)
  }

  @Test
  fun `what a cut hides is not in the state, the cut has its line, and undo brings it back`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.model.send("pwd")
      f.model.await { s -> !s.running && s.items.any { it is TranscriptItem.AgentMessage } }
      f.model.send("count")
      f.model.await { s -> !s.running && s.items.count { it is TranscriptItem.UserMessage } == 2 && s.items.count { it is TranscriptItem.AgentMessage } == 2 }
      // Not a repository: the conversation can go back, the files cannot, and the offer says why.
      val offer = f.model.rewindOffer("t2-u")!!
      assertEquals(0, offer.laterTurns)
      assertFalse(offer.canRestoreFiles)
      f.model.rewind("t2-u", restoreFiles = false).join()
      val cut = f.model.await { s -> s.items.any { it is TranscriptItem.Cut } }
      assertEquals(listOf("pwd"), cut.items.filterIsInstance<TranscriptItem.UserMessage>().map { it.text })
      assertEquals(listOf("pwd"), f.model.recall())
      val key = cut.items.filterIsInstance<TranscriptItem.Cut>().single().key
      assertEquals(CutLine("Went back to before “count”. Files kept as they are.", true), cut.cuts[key])
      // Still a thread that has had messages: where it works and who answers stay as they are.
      assertTrue(f.store.transcript(f.id).any { it.key == "t2-u" })
      f.model.undoRewind(key).join()
      val back = f.model.await { s -> s.items.none { it is TranscriptItem.Cut } }
      assertEquals(listOf("pwd", "count"), back.items.filterIsInstance<TranscriptItem.UserMessage>().map { it.text })
    }
  }

  @Test
  fun `state follows the store`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      assertEquals("New thread", f.model.state.value.title)
      assertEquals("Replay", f.model.state.value.agentName)
      // Without a list of agents the picker still has the thread's own to show.
      assertEquals(listOf("Replay"), f.model.state.value.agentNames)
      f.store.append(f.id, TranscriptItem.Notice("n1", "hello", false))
      val state = f.model.await { it.items.isNotEmpty() }
      assertEquals(listOf(TranscriptItem.Notice("n1", "hello", false)), state.items)
    }
  }

  @Test
  fun `the state carries what the agent reported about the thread's context, and nothing before it has`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      assertEquals(null, f.model.state.value.usage)
      f.model.send("usage")
      val state = f.model.await { it.usage != null }
      assertEquals(ContextMeter(12, MeterLevel.NORMAL, "24k of 200k tokens · $0.42 this session"), contextMeter(state.usage))
    }
  }

  @Test
  fun `a thread a limit stopped shows the note, and the user can ask it to continue at reset, take that back, or close the note`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      assertEquals(null, f.model.state.value.limit)
      f.model.send("limit")
      val limited = f.model.await { it.limit != null }
      assertTrue(limited.limit!!.text.startsWith("Replay's 5-hour limit is reached · resets in "), limited.limit!!.text)
      assertEquals(listOf(true, false, null), listOf(limited.limit!!.canContinueAtReset, limited.limit!!.scheduled, limited.continueLabel))
      val until = f.store.get(f.id)!!.limitedUntil!!
      f.model.continueAtReset()
      val asked = f.model.await { it.limit?.scheduled == true }
      assertTrue(asked.continueLabel!!.startsWith("Will continue at "), asked.continueLabel)
      assertEquals(until, f.store.get(f.id)!!.continueAt)
      f.model.cancelContinue()
      assertEquals(null, f.model.await { it.limit?.scheduled == false }.continueLabel)
      assertEquals(null, f.store.get(f.id)!!.continueAt)
      f.model.continueAtReset()
      f.model.await { it.limit?.scheduled == true }
      f.model.dismissLimit()
      f.model.await { it.limit == null }
      assertEquals(null, f.store.get(f.id)!!.continueAt)
      // Closing the note does not change what the thread is: its last turn was still ended by the limit.
      assertEquals(j3.threads.TurnOutcome.LIMITED, f.store.get(f.id)!!.outcome)
    }
  }

  @Test
  fun `Codex on 356d6c4da2 - Cancel and Dismiss are claimed at the press, before anything is written`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.model.send("limit")
      f.model.await { it.limit != null }
      f.model.continueAtReset()
      f.model.await { it.limit?.scheduled == true }
      val asked = f.store.get(f.id)!!.continueAskedAt
      f.model.cancelContinue()
      assertTrue(f.store.continueWithdrawn(f.id, asked))
      f.model.await { it.limit?.scheduled == false }
      f.model.continueAtReset()
      // Asked again: the claim of the Cancel is gone at the press too.
      assertFalse(f.store.continueWithdrawn(f.id, asked))
      f.model.await { it.limit?.scheduled == true }
      val again = f.store.get(f.id)!!.continueAskedAt
      f.model.dismissLimit()
      assertTrue(f.store.continueWithdrawn(f.id, again))
      f.model.await { it.limit == null }
    }
  }

  @Test
  fun `continue at reset and its cancel take effect in the order they were pressed`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.model.send("limit")
      f.model.await { it.limit != null }
      repeat(30) { round ->
        f.model.continueAtReset()
        f.model.cancelContinue()
        // Both are over when a third thing, asked for after them, is.
        f.model.continueAtReset()
        f.model.await { it.limit?.scheduled == true }
        f.model.cancelContinue()
        f.model.await { it.limit?.scheduled == false }
        delay(20)
        assertEquals(null, f.store.get(f.id)!!.continueAt, "round $round")
      }
    }
  }

  @Test
  fun `X1 - a Continue at reset not yet written when its Cancel is pressed is never written`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.model.send("limit")
      f.model.await { it.limit != null && !it.running }
      delay(200)
      val before = f.store.revision.value
      // The store is busy with another write: both presses wait behind it, in the order they were made.
      val holding = java.util.concurrent.CountDownLatch(1)
      val release = java.util.concurrent.CountDownLatch(1)
      val holder = Thread { f.store.update(f.id) { holding.countDown(); release.await(); it } }.apply { start() }
      holding.await()
      f.model.continueAtReset()
      f.model.cancelContinue()
      release.countDown()
      holder.join()
      // A press after both, written after both: the two before it are over then.
      f.model.dismissLimit()
      f.model.await { it.limit == null }
      assertEquals(null, f.store.get(f.id)!!.continueAt)
      // Only the Dismiss wrote the thread: the wish was not written and taken off again in between.
      assertEquals(before + 1, f.store.revision.value)
    }
  }

  @Test
  fun `the state says when the running turn started, and stops saying so when it is over`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      assertEquals(null, f.model.state.value.turnStartedAt)
      val before = System.currentTimeMillis()
      f.model.send("showcase")
      val waiting = f.model.await { s -> s.items.any { it is TranscriptItem.Permission && !it.resolved } }
      assertTrue(waiting.turnStartedAt!! >= before)
      f.model.stop()
      assertEquals(null, f.model.await { !it.running && it.turnStartedAt == null }.turnStartedAt)
    }
  }

  @Test
  fun `a full turn through the view model`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      assertTrue(f.model.state.value.canSend)
      f.model.send("showcase")
      val waiting = f.model.await { s -> s.items.any { it is TranscriptItem.Permission && !it.resolved } }
      assertTrue(waiting.running)
      assertFalse(waiting.canSend)
      val permission = waiting.items.filterIsInstance<TranscriptItem.Permission>().single()
      f.model.answer(permission.key, "allow")
      val done = f.model.await { !it.running && it.items.lastOrNull() is TranscriptItem.AgentMessage }
      assertTrue(done.canSend)
      assertEquals("showcase", done.title)
      assertEquals(listOf(ReplayAgent.FAST, ReplayAgent.SLOW), done.models.map { it.id })
      assertEquals(ReplayAgent.FAST, done.modelId)
    }
  }

  @Test
  fun `the state carries the agent's commands once it has listed them`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      assertEquals(emptyList<String>(), f.model.state.value.commands.map { it.name })
      f.model.send("count")
      // Waits for the turn to be over as well: the test's home folder is deleted when the test ends.
      val done = f.model.await { s -> s.commands.isNotEmpty() && !s.running && s.items.any { it is TranscriptItem.AgentMessage } }
      assertEquals(listOf("compact", "clear", "usage"), done.commands.map { it.name })
    }
  }

  @Test
  fun `the thread's files are listed when a file menu opens, and again only after a turn has ended`() = withTempHome { home ->
    agentTest { background ->
      val folder = java.nio.file.Files.createDirectories(home.resolve("project"))
      java.nio.file.Files.writeString(folder.resolve("alpha.txt"), "a")
      val store = ThreadStore()
      val id = store.create(folder.toString(), "replay", null, "New thread").id
      val model = ChatViewModel(id, store, ThreadSession(id, store, AgentDefinitions.replay, background), "Replay", AgentDefinitions.replay.modes, background)
      // Nothing is listed before a menu asks.
      assertEquals(emptyList<String>(), model.files(""))
      assertFalse(model.state.value.filesListing)
      model.fileMenuOpened()
      model.await { it.filesRevision == 1 && !it.filesListing }
      assertEquals(listOf("alpha.txt"), model.files(""))
      assertEquals(listOf("alpha.txt"), model.files("alp"))
      // No turn since: the list is kept, however often the menu opens.
      java.nio.file.Files.writeString(folder.resolve("beta.txt"), "b")
      model.fileMenuOpened()
      delay(300)
      assertEquals(1, model.state.value.filesRevision)
      assertEquals(listOf("alpha.txt"), model.files(""))
      // A turn may have changed the folder: the next menu lists it again.
      model.send("count")
      model.await { s -> !s.running && s.items.any { it is TranscriptItem.AgentMessage } }
      model.fileMenuOpened()
      model.await { it.filesRevision == 2 }
      assertEquals(listOf("alpha.txt", "beta.txt"), model.files(""))
    }
  }

  @Test
  fun `the state offers the agent's modes and shows the thread's`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      assertEquals(PermissionMode.entries, f.model.state.value.permissionModes)
      assertEquals(PermissionMode.SUPERVISED, f.model.state.value.permissionMode)
    }
  }

  @Test
  fun `picking a mode updates the state`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.model.selectPermissionMode(PermissionMode.FULL_ACCESS)
      assertEquals(PermissionMode.FULL_ACCESS, f.model.await { it.permissionMode == PermissionMode.FULL_ACCESS }.permissionMode)
      assertEquals(PermissionMode.FULL_ACCESS, f.store.get(f.id)!!.permissionMode)
    }
  }

  @Test
  fun `efforts appear once the agent has started and the picked one is kept`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val id = store.create("/tmp", "replay", null, "New thread").id
      val agent = AgentDefinition("replay-config", "Replay") { ReplayAgent.connect(it, modelsAsConfigOption = true) }
      val session = ThreadSession(id, store, agent, background)
      val model = ChatViewModel(id, store, session, "Replay", agent.modes, background)
      assertTrue(model.state.value.efforts.isEmpty())
      session.send("effort")
      val started = model.await { it.efforts.isNotEmpty() }
      assertEquals(listOf("low", "high"), started.efforts.map { it.id })
      assertEquals("low", started.effortId)
      model.selectEffort("high")
      assertEquals("high", model.await { it.effortId == "high" }.effortId)
      session.send("effort")
      assertEquals("high", (store.transcript(id).last() as TranscriptItem.AgentMessage).text)
    }
  }

  private class ReviewFixture(val store: ThreadStore, val id: String, val model: ChatViewModel, val comments: j3.review.ReviewComments)

  private fun reviewFixture(background: CoroutineScope, model: String? = null): ReviewFixture {
    val store = ThreadStore()
    val id = store.create("/tmp", "replay", model, "New thread").id
    val session = ThreadSession(id, store, AgentDefinitions.replay, background)
    val comments = j3.review.ReviewComments()
    return ReviewFixture(store, id, ChatViewModel(id, store, session, "Replay", AgentDefinitions.replay.modes, background, comments), comments)
  }

  @Test
  fun `comments show in the state`() = withTempHome {
    agentTest { background ->
      val f = reviewFixture(background)
      assertTrue(f.model.state.value.comments.isEmpty())
      f.comments.add(f.id, "a.txt", 3, 3, "x", "fix this")
      assertEquals(listOf("fix this"), f.model.await { it.comments.isNotEmpty() }.comments.map { it.text })
      f.model.removeComment(f.model.state.value.comments.single().id)
      f.model.await { it.comments.isEmpty() }
    }
  }

  @Test
  fun `sending puts the formatted comments in the user message and clears them`() = withTempHome {
    agentTest { background ->
      val f = reviewFixture(background)
      f.comments.add(f.id, "a.txt", 3, 3, "x", "fix this")
      val expected = j3.review.formatReview(f.comments.list(f.id), "pwd")
      f.model.await { it.comments.isNotEmpty() }
      f.model.send("pwd")
      // The message with the comments in it starts an ordinary turn; what matters here is what was sent.
      val sent = f.model.await { s -> s.items.any { it is TranscriptItem.UserMessage } }
      assertEquals(expected, (sent.items.first() as TranscriptItem.UserMessage).text)
      f.model.await { it.comments.isEmpty() }
      // Hidden from the composer at once, deleted for good when the agent has the message.
      kotlinx.coroutines.withTimeout(10_000) { while (f.comments.list(f.id).isNotEmpty()) kotlinx.coroutines.delay(10) }
      f.model.stop()
      f.model.await { !it.running }
    }
  }

  @Test
  fun `comments alone can be sent without typing anything`() = withTempHome {
    agentTest { background ->
      val f = reviewFixture(background)
      f.comments.add(f.id, "a.txt", 3, 3, "x", "fix this")
      f.model.await { it.comments.isNotEmpty() }
      f.model.send("   ")
      val sent = f.model.await { s -> s.items.any { it is TranscriptItem.UserMessage } }
      assertTrue((sent.items.first() as TranscriptItem.UserMessage).text.startsWith("Review comments on your changes."))
      f.model.stop()
      f.model.await { !it.running }
    }
  }

  @Test
  fun `sending while a turn runs queues the message with its review comments, once`() = withTempHome {
    agentTest { background ->
      val f = reviewFixture(background, ReplayAgent.SLOW)
      f.model.send("long")
      f.model.await { s -> s.running && s.items.any { it is TranscriptItem.AgentMessage } }
      f.comments.add(f.id, "a.txt", 3, 3, "x", "added during the turn")
      f.model.await { it.comments.isNotEmpty() }
      val expected = j3.review.formatReview(f.comments.list(f.id), "also this")
      f.model.send("also this")
      val queued = f.model.await { it.queued.isNotEmpty() }.queued
      assertEquals(listOf(expected), queued.map { it.text })
      // The comments are part of the queued message now; they must not go out a second time with a later one.
      f.model.await { it.comments.isEmpty() }
      assertTrue(f.comments.list(f.id).isEmpty())
      f.model.send("and this")
      assertEquals(listOf(expected, "and this"), f.model.await { it.queued.size == 2 }.queued.map { it.text })
      assertEquals(1, f.store.transcript(f.id).count { it is TranscriptItem.UserMessage })
      f.model.stop()
      f.model.await { !it.running }
      assertEquals(2, f.model.state.value.queued.size)
    }
  }

  @Test
  fun `comments sent with one message are not picked up again by a message sent right behind it`() = withTempHome {
    agentTest { background ->
      val f = reviewFixture(background, ReplayAgent.SLOW)
      f.comments.add(f.id, "a.txt", 3, 3, "x", "only once")
      f.model.await { it.comments.isNotEmpty() }
      f.model.send("long")
      // Sent before the first message can possibly have reached the agent.
      f.model.send("second")
      val queued = f.model.await { it.queued.isNotEmpty() }.queued
      assertEquals(listOf("second"), queued.map { it.text })
      // Taken by the first message: none wait any more. The view learns of it a moment later.
      assertTrue(f.comments.pending(f.id).isEmpty())
      f.model.await { it.comments.isEmpty() }
      // The first turn has to be really under way before it is stopped; otherwise the test can end, and its folder
      // be deleted, while the turn is only just starting to write.
      f.model.await { s -> s.running && s.items.size > 1 }
      f.model.stop()
      f.model.await { !it.running }
    }
  }

  @Test
  fun `send now and remove are passed through`() = withTempHome {
    agentTest { background ->
      val f = reviewFixture(background, ReplayAgent.SLOW)
      f.model.send("long")
      f.model.await { s -> s.running && s.items.any { it is TranscriptItem.AgentMessage } }
      f.model.send("mode")
      f.model.send("count")
      val queued = f.model.await { it.queued.size == 2 }.queued
      f.model.removeQueued(queued[0].id)
      f.model.await { it.queued.size == 1 }
      f.model.sendNow(queued[1].id)
      // The second turn is over only when its answer is the last thing written: between a user message and the
      // thread being marked as working there is a moment that looks idle.
      val done = f.model.await { s ->
        !s.running && s.queued.isEmpty() && s.items.count { it is TranscriptItem.UserMessage } == 2 &&
        s.items.indexOfLast { it is TranscriptItem.AgentMessage } > s.items.indexOfLast { it is TranscriptItem.UserMessage }
      }
      assertEquals(listOf("long", "count"), done.items.filterIsInstance<TranscriptItem.UserMessage>().map { it.text })
    }
  }

  @Test
  fun `comments are kept when the agent cannot be started, because they never reached it`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val agent = AgentDefinition("broken", "Broken") { error("The agent is not installed.") }
      val id = store.create("/tmp", agent.id, null, "New thread").id
      val session = ThreadSession(id, store, agent, background)
      val comments = j3.review.ReviewComments()
      val model = ChatViewModel(id, store, session, "Broken", agent.modes, background, comments)
      comments.add(id, "a.txt", 3, 3, "x", "fix this")
      model.await { it.comments.isNotEmpty() }
      model.send("go")
      // The message is back in the box, with the reason over it.
      model.await { s -> !s.running && s.switchLine?.warns == true }
      assertEquals(1, comments.list(id).size)
      model.await { it.comments.size == 1 }
    }
  }

  @Test
  fun `a blank message is not sent`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.model.send("   ")
      delay(200)
      assertTrue(f.store.transcript(f.id).isEmpty())
      assertFalse(f.model.state.value.running)
    }
  }

  @Test
  fun `the picked model is shown and stop ends a running turn`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.model.selectModel(ReplayAgent.SLOW)
      assertEquals(ReplayAgent.SLOW, f.model.await { it.modelId == ReplayAgent.SLOW }.modelId)
      f.model.send("long")
      f.model.await { s -> s.running && s.items.any { it is TranscriptItem.AgentMessage } }
      f.model.stop()
      val stopped = f.model.await { !it.running }
      assertEquals(TranscriptItem.Notice("t1-n1", "Stopped.", false), stopped.items.last())
    }
  }

  @Test
  fun `files are attached one by one, a refused one is named and the rest stay, and they go out with the message`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background)
      val image = home.resolve("shot.png").also { java.nio.file.Files.write(it, byteArrayOf(1, 2, 3)) }
      val log = home.resolve("error.log").also { java.nio.file.Files.writeString(it, "boom") }
      // Before the agent has started nobody knows what it takes: an image is let through and judged when it is sent.
      assertEquals(j3.agents.PromptCapabilities(images = true, files = true), f.model.state.value.takes)
      val added = f.model.attach(listOf(image, home.resolve("gone.txt"), log, image), emptyList())
      assertEquals(listOf("shot.png", "error.log"), added.attachments.map { it.name })
      assertEquals("gone.txt was not found.", added.refusal)
      // What the chips say: the bytes of each, and nothing more for a picture that is none and a file that is no pasted text.
      val (shotCopy, logCopy) = added.attachments.map { java.nio.file.Path.of(it.path) }
      assertEquals(mapOf(shotCopy.toString() to AttachmentFacts(3, null, null, null, null), logCopy.toString() to AttachmentFacts(4, null, null, null, null)), added.facts)
      assertEquals(added.facts, f.model.facts(added.attachments))
      assertEquals(null, f.model.sendProblem(added.attachments))
      f.model.send("attached", added.attachments)
      val done = f.model.await { s -> !s.running && s.items.any { it is TranscriptItem.AgentMessage } }
      assertEquals("text, image image/png 3 bytes, file error.log ${logCopy.toUri()}", done.items.filterIsInstance<TranscriptItem.AgentMessage>().single().text)
      assertEquals(added.attachments, done.items.filterIsInstance<TranscriptItem.UserMessage>().single().attachments)
      // Attachments alone are a message.
      f.model.send("", added.attachments.take(1))
      f.model.await { s -> s.items.count { it is TranscriptItem.UserMessage } == 2 }
      f.model.stop()
      f.model.await { !it.running }
      java.nio.file.Files.delete(logCopy)
      assertEquals("error.log is no longer there.", f.model.sendProblem(added.attachments))
    }
  }

  @Test
  fun `an attached file is copied into the thread's own folder, and the agent gets the copy`() = withTempHome { home ->
    val outside = java.nio.file.Files.createTempDirectory("j3-outside")
    try {
      agentTest { background ->
        val f = fixture(background)
        val folder = home.resolve("threads").resolve(f.id).resolve("attachments")
        val image = outside.resolve("shot.png").also { java.nio.file.Files.write(it, byteArrayOf(1, 2, 3)) }
        val log = outside.resolve("error.log").also { java.nio.file.Files.writeString(it, "boom") }
        val added = f.model.attach(listOf(image, log), emptyList())
        assertEquals(null, added.refusal)
        for ((attachment, first) in added.attachments.zip(listOf(image, log))) {
          val copy = java.nio.file.Path.of(attachment.path)
          assertEquals(folder, copy.parent.parent)
          assertTrue(Regex("copied-\\d+-\\d+").matches(copy.parent.fileName.toString()), copy.toString())
          assertEquals(first.fileName, copy.fileName)
          assertEquals(first.toString(), attachment.source)
          assertTrue(java.nio.file.Files.readAllBytes(first).contentEquals(java.nio.file.Files.readAllBytes(copy)))
        }
        val logCopy = java.nio.file.Path.of(added.attachments[1].path)
        // The first files change or go: the copies are what is sent, with the bytes they had when they were attached.
        java.nio.file.Files.write(image, byteArrayOf(9, 9, 9, 9))
        java.nio.file.Files.delete(log)
        assertEquals(null, f.model.sendProblem(added.attachments))
        f.model.send("attached", added.attachments)
        val done = f.model.await { s -> !s.running && s.items.any { it is TranscriptItem.AgentMessage } }
        assertEquals("text, image image/png 3 bytes, file error.log ${logCopy.toUri()}", done.items.filterIsInstance<TranscriptItem.AgentMessage>().single().text)
        assertEquals(added.attachments, done.items.filterIsInstance<TranscriptItem.UserMessage>().single().attachments)
        fun copies() = java.nio.file.Files.list(folder).use { it.count() }
        assertEquals(2L, copies())
        // The same file again: refused by its first place, and no second copy is made.
        assertEquals("shot.png is already attached.", f.model.attach(listOf(image), added.attachments).refusal)
        assertEquals(2L, copies())
        // A link: what it leads to is copied, under the link's name.
        val link = java.nio.file.Files.createSymbolicLink(outside.resolve("link.png"), image)
        val linked = f.model.attach(listOf(link), emptyList()).attachments.single()
        assertEquals("link.png", java.nio.file.Path.of(linked.path).fileName.toString())
        assertTrue(byteArrayOf(9, 9, 9, 9).contentEquals(java.nio.file.Files.readAllBytes(java.nio.file.Path.of(linked.path))))
        assertTrue(!java.nio.file.Files.isSymbolicLink(java.nio.file.Path.of(linked.path)))
        // A paste lies in the thread's own folder already: it is not copied again.
        val pasted = f.model.savePastedText("line\n".repeat(30))!!
        assertEquals(pasted.toString(), f.model.attach(listOf(pasted), emptyList()).attachments.single().path)
        // A file over 50 MB goes as a link to where it is, as before: it is not copied.
        val huge = outside.resolve("trace.log").also { java.io.RandomAccessFile(it.toFile(), "rw").use { file -> file.setLength(50L * 1024 * 1024 + 1) } }
        val big = f.model.attach(listOf(huge), emptyList()).attachments.single()
        assertEquals(huge.toString(), big.path)
        assertEquals(null, big.source)
        assertEquals(4L, copies())
        // A folder that cannot be written: nothing is attached, and the user is told.
        val blocked = f.model.let { model ->
          java.nio.file.Files.walk(folder).sorted(Comparator.reverseOrder()).forEach { java.nio.file.Files.delete(it) }
          java.nio.file.Files.writeString(folder, "not a folder")
          model.attach(listOf(image), emptyList())
        }
        assertEquals(emptyList<j3.agents.Attachment>(), blocked.attachments)
        assertEquals("shot.png could not be copied into the thread, so it was not attached.", blocked.refusal)
        java.nio.file.Files.delete(folder)
        // A thread that was deleted gets no copy, and no folder back.
        f.store.delete(f.id)
        val gone = f.model.attach(listOf(image), emptyList())
        assertEquals(emptyList<j3.agents.Attachment>(), gone.attachments)
        assertEquals("shot.png was not attached: the thread was deleted.", gone.refusal)
        assertFalse(java.nio.file.Files.exists(home.resolve("threads").resolve(f.id)))
      }
    }
    finally {
      outside.toFile().deleteRecursively()
    }
  }

  @Test
  fun `a link in the thread's own folder is copied, and a thread deleted while a file is copied gets nothing`() = withTempHome { home ->
    val outside = java.nio.file.Files.createTempDirectory("j3-outside")
    try {
      agentTest { background ->
        val f = fixture(background)
        val folder = java.nio.file.Files.createDirectories(home.resolve("threads").resolve(f.id).resolve("attachments"))
        val image = outside.resolve("shot.png").also { java.nio.file.Files.write(it, byteArrayOf(1, 2, 3)) }
        // A link that lies in the thread's own folder leads out of it: what it leads to is copied, as for any link.
        val link = java.nio.file.Files.createSymbolicLink(folder.resolve("pasted-1-1.png"), image)
        val linked = f.model.attach(listOf(link), emptyList()).attachments.single()
        assertTrue(linked.path != link.toString(), linked.path)
        assertFalse(java.nio.file.Files.isSymbolicLink(java.nio.file.Path.of(linked.path)))
        // A folder of it that is a link leads out of it too.
        val sub = java.nio.file.Files.createSymbolicLink(folder.resolve("sub"), outside)
        assertTrue(f.model.attach(listOf(sub.resolve("shot.png")), emptyList()).attachments.single().path.let { java.nio.file.Path.of(it).parent.fileName.toString().startsWith("copied-") })
        // The thread is deleted after the bytes were copied: nothing is attached, and the user is told.
        f.model.afterCopy = { f.store.delete(f.id) }
        val gone = f.model.attach(listOf(image), emptyList())
        assertEquals(emptyList<j3.agents.Attachment>(), gone.attachments)
        assertEquals("shot.png was not attached: the thread was deleted.", gone.refusal)
      }
    }
    finally {
      outside.toFile().deleteRecursively()
    }
  }

  @Test
  fun `the chips of a draft from outside j3's folder are read as before, and one behind a link in j3's folder is not`() = withTempHome { home ->
    val outside = java.nio.file.Files.createTempDirectory("j3-outside")
    try {
      agentTest { background ->
        val f = fixture(background)
        val shot = outside.resolve("shot.png").also { javax.imageio.ImageIO.write(java.awt.image.BufferedImage(40, 30, java.awt.image.BufferedImage.TYPE_INT_RGB), "png", it.toFile()) }
        val old = j3.agents.Attachment(shot.toString(), "shot.png", j3.agents.AttachmentKind.IMAGE, "image/png")
        assertEquals(mapOf(shot.toString() to AttachmentFacts(java.nio.file.Files.size(shot), 40, 30, null, null)), f.model.facts(listOf(old)))
        assertTrue(f.model.thumbnail(old, 48, 34) != null)
        // An attachment elsewhere that is itself a link is not followed.
        val leaf = java.nio.file.Files.createSymbolicLink(outside.resolve("link.png"), shot)
        assertEquals(emptyMap<String, AttachmentFacts>(), f.model.facts(listOf(old.copy(path = leaf.toString()))))
        assertNull(f.model.thumbnail(old.copy(path = leaf.toString()), 48, 34))
        // A file in j3's folder behind a link that leads out is not read by itself either.
        val attachments = java.nio.file.Files.createDirectories(home.resolve("threads").resolve(f.id).resolve("attachments"))
        java.nio.file.Files.createSymbolicLink(attachments.resolve("linked"), outside)
        val behind = old.copy(path = attachments.resolve("linked").resolve("shot.png").toString())
        assertEquals(emptyMap<String, AttachmentFacts>(), f.model.facts(listOf(behind)))
        assertNull(f.model.thumbnail(behind, 48, 34))
        java.nio.file.Files.delete(shot)
        assertEquals(emptyMap<String, AttachmentFacts>(), f.model.facts(listOf(old)))
      }
    }
    finally {
      outside.toFile().deleteRecursively()
    }
  }

  @Test
  fun `a thread deleted in the middle of a batch keeps none of it, and a folder of attachments that is a link gets no copy`() = withTempHome { home ->
    val outside = java.nio.file.Files.createTempDirectory("j3-outside")
    try {
      agentTest { background ->
        val f = fixture(background)
        val image = outside.resolve("shot.png").also { java.nio.file.Files.write(it, byteArrayOf(1, 2, 3)) }
        val log = outside.resolve("error.log").also { java.nio.file.Files.writeString(it, "boom") }
        // The folder of attachments leads out of the thread: nothing is copied there.
        val elsewhere = java.nio.file.Files.createDirectories(outside.resolve("elsewhere"))
        val folder = home.resolve("threads").resolve(f.id).resolve("attachments")
        java.nio.file.Files.createSymbolicLink(folder, elsewhere)
        val linked = f.model.attach(listOf(image), emptyList())
        assertEquals(emptyList<j3.agents.Attachment>(), linked.attachments)
        assertEquals("shot.png could not be copied into the thread, so it was not attached.", linked.refusal)
        assertEquals(0L, java.nio.file.Files.list(elsewhere).use { it.count() })
        // A file picked through that folder is not taken as the thread's own.
        java.nio.file.Files.write(elsewhere.resolve("old.png"), byteArrayOf(4))
        val through = f.model.attach(listOf(folder.resolve("old.png")), emptyList())
        assertEquals(emptyList<j3.agents.Attachment>(), through.attachments)
        assertEquals("old.png could not be copied into the thread, so it was not attached.", through.refusal)
        java.nio.file.Files.delete(elsewhere.resolve("old.png"))
        java.nio.file.Files.delete(folder)
        // The thread goes after the first of two files was copied: the first is not kept either.
        var copies = 0
        f.model.afterCopy = { if (++copies == 2) f.store.delete(f.id) }
        val gone = f.model.attach(listOf(image, log), emptyList())
        assertEquals(emptyList<j3.agents.Attachment>(), gone.attachments)
        assertEquals(emptyMap<String, AttachmentFacts>(), gone.facts)
        assertEquals("error.log was not attached: the thread was deleted.", gone.refusal)
      }
    }
    finally {
      outside.toFile().deleteRecursively()
    }
  }

  @Test
  fun `a pasted image and a long pasted text are kept as files in the thread's own folder`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background)
      val image = java.awt.image.BufferedImage(4, 3, java.awt.image.BufferedImage.TYPE_INT_RGB)
      val saved = f.model.savePastedImage(image)!!
      assertEquals(home.resolve("threads").resolve(f.id).resolve("attachments"), saved.parent)
      assertEquals(4, javax.imageio.ImageIO.read(saved.toFile()).width)
      val text = f.model.savePastedText("line\n".repeat(2000))!!
      assertEquals(saved.parent, text.parent)
      assertTrue(text.fileName.toString().endsWith(".txt"))
      assertEquals(10_000L, java.nio.file.Files.size(text))
      // A second paste in the same instant gets a file of its own.
      assertTrue(f.model.savePastedImage(image) != saved)
      // A thread that was deleted gets no folder back.
      f.store.delete(f.id)
      assertEquals(null, f.model.savePastedImage(image))
      assertFalse(java.nio.file.Files.exists(home.resolve("threads").resolve(f.id)))
    }
  }

  @Test
  fun `an empty thread's project, worktree, base branch and agent are changed from its row, and not any more once it has a message`() = withTempHome { home ->
    agentTest { background ->
      val real = home.toRealPath()
      val repo = j3.worktrees.gitRepo(real.resolve("code").resolve("app"))
      j3.worktrees.git(repo, "branch", "release")
      val plain = java.nio.file.Files.createDirectories(real.resolve("plain"))
      val prompts = java.util.concurrent.CopyOnWriteArrayList<String>()
      val fake = AgentDefinition("fake", "Fake") {
        object : j3.agents.AgentConnection {
          override suspend fun start(cwd: java.nio.file.Path, resumeSessionId: String?, onStatus: (String) -> Unit) = j3.agents.SessionInfo("s", emptyList(), null)
          override fun prompt(text: String) = kotlinx.coroutines.flow.flow { prompts += text; emit(j3.agents.AgentEvent.TurnEnded("end_turn")) }
          override suspend fun answerPermission(requestId: String, choiceId: String?) {}
          override suspend fun selectModel(modelId: String) {}
          override suspend fun selectEffort(effortId: String) {}
          override suspend fun selectMode(modeId: String) = true
          override suspend fun cancel() {}
          override fun close() {}
        }
      }
      val store = ThreadStore()
      val id = store.create(plain.toString(), "replay", null, "New thread").id
      val session = ThreadSession(id, store, AgentDefinitions.replay, background)
      val synced = java.util.concurrent.atomic.AtomicInteger()
      val model = ChatViewModel(
        id, store, session, "Replay", AgentDefinitions.replay.modes, background,
        agents = listOf(AgentDefinitions.replay, fake),
        projects = { listOf(j3.ui.ProjectChoice(null, "All projects", 1), j3.ui.ProjectChoice(repo.toString(), "app", 0)) },
        projectChanged = { synced.incrementAndGet() },
      )
      fun thread() = store.get(id)!!
      val first = model.await { it.newThread != null }.newThread!!
      assertEquals(listOf("app", "plain", "No project"), first.projects.map { it.name })
      assertEquals(false to false, first.canWorktree to first.locked)
      // A worktree is not to be had in a folder that is not a repository, also when asked for directly.
      model.setWorktree(true)
      model.setProject(repo.toString())
      val inRepo = model.await { it.newThread?.project == repo.toString() && it.newThread.canWorktree }.newThread!!
      assertEquals(listOf("main", "release"), inRepo.baseBranches)
      assertEquals(repo.toString() to false, thread().projectPath to thread().wantsWorktree)
      // Told after the view shows the new project: whoever listens is called outside the session's hold.
      withTimeout(10_000) { while (synced.get() < 1) delay(10) }
      assertEquals(1, synced.get())
      model.setWorktree(true)
      model.setBaseBranch("release")
      model.await { it.newThread?.worktree == true && it.newThread.baseBranch == "release" }
      assertEquals(true to "release", thread().wantsWorktree to thread().baseBranch)
      // No project: a folder of its own, and nothing left of the worktree choice.
      model.setProject(j3.ui.SCRATCH_PROJECT)
      model.await { it.newThread?.project == j3.ui.SCRATCH_PROJECT }
      val scratch = java.nio.file.Path.of(thread().projectPath)
      assertTrue(scratch.startsWith(real.resolve("scratch")) && java.nio.file.Files.isDirectory(scratch), scratch.toString())
      assertEquals(false to null, thread().wantsWorktree to thread().baseBranch)
      // Back to a project: the scratch folder stays where it is. j3 does not delete folders it cannot prove are its own.
      model.setProject(repo.toString())
      model.await { it.newThread?.project == repo.toString() }
      assertTrue(java.nio.file.Files.isDirectory(scratch))
      // Another agent: its name and modes show at once, and it is the one that gets the message.
      model.setAgent("fake")
      val other = model.await { it.agentName == "Fake" }
      assertEquals("fake", other.newThread!!.agentId)
      assertEquals(fake.modes, other.permissionModes)
      assertEquals("fake", thread().agentId)
      model.send("hello")
      val locked = model.await { s -> !s.running && s.newThread?.locked == true && s.items.any { it is TranscriptItem.UserMessage } }
      assertEquals(listOf("hello"), prompts.toList())
      assertEquals("app · This checkout · Fake", lockedRowText(locked.newThread!!))
      model.setProject(j3.ui.SCRATCH_PROJECT)
      model.setAgent("replay")
      model.setWorktree(true)
      delay(300)
      assertEquals(Triple(repo.toString(), "fake", false), Triple(thread().projectPath, thread().agentId, thread().wantsWorktree))
    }
  }

  @Test
  fun `a first message whose worktree cannot be made comes back to the box and to the draft, and the thread is not started`() = withTempHome { home ->
    agentTest { background ->
      val real = home.toRealPath()
      val repo = j3.worktrees.gitRepo(real.resolve("code").resolve("app"))
      // A branch called exactly "j3" makes every "j3/<name>" branch impossible to create.
      j3.worktrees.git(repo, "branch", "j3")
      val store = ThreadStore()
      val id = store.create(repo.toString(), "replay", null, "New thread", true).id
      val manager = j3.worktrees.WorktreeManager(real.resolve("worktrees"))
      val session = ThreadSession(id, store, AgentDefinitions.replay, background, manager)
      val model = ChatViewModel(id, store, session, "Replay", AgentDefinitions.replay.modes, background, worktrees = manager).loaded()
      model.await { it.newThread?.worktree == true }
      val back = kotlinx.coroutines.CompletableDeferred<ComposerRequest>()
      val listening = kotlinx.coroutines.CompletableDeferred<Unit>()
      val listener = background.launch {
        ComposerRequests.requests.onSubscription { listening.complete(Unit) }.collect { if (it.threadId == id && it.back != null) back.complete(it) }
      }
      listening.await()
      assertTrue(model.send("pwd"))
      // The box is emptied for the message that left.
      model.boxEmptied()
      val shown = model.await { it.startProblem != null && it.newThread?.locked == false }
      assertTrue(shown.startProblem!!.startsWith("The worktree could not be created:"), shown.startProblem)
      assertTrue(shown.items.isEmpty(), "${shown.items}")
      val request = withTimeout(10_000) { back.await() }
      assertEquals(Draft("pwd"), request.back)
      // For the box of this view, and no other of the thread.
      assertTrue(request.owner === model)
      listener.cancel()
      DraftWrites.await(id)
      assertEquals("pwd", Drafts().readDraft(id).text)
      assertEquals(ThreadState.IDLE to "New thread", store.get(id)!!.let { it.state to it.title })
      // Try again, once the name is free: the thread starts, the message is there once, and the line is gone.
      j3.worktrees.git(repo, "branch", "-D", "j3")
      assertTrue(model.send("pwd"))
      val started = model.await { s -> !s.running && s.items.any { it is TranscriptItem.AgentMessage } }
      assertEquals(null, started.startProblem)
      assertEquals(1, started.items.count { it is TranscriptItem.UserMessage })
    }
  }

  /** A repository in which no `j3/…` branch can be made, a thread of it that asks for a worktree, and a git that waits at `worktree add` until it is let go. */
  private class Stuck(val store: ThreadStore, val id: String, val model: ChatViewModel, val comments: j3.review.ReviewComments, val entered: java.util.concurrent.CountDownLatch, val letGo: java.util.concurrent.CountDownLatch)

  private fun stuck(background: CoroutineScope, home: java.nio.file.Path): Stuck {
    val real = home.toRealPath()
    val repo = j3.worktrees.gitRepo(real.resolve("code").resolve("app"))
    j3.worktrees.git(repo, "branch", "j3")
    val store = ThreadStore()
    val id = store.create(repo.toString(), "replay", null, "New thread", true).id
    val manager = j3.worktrees.WorktreeManager(real.resolve("worktrees"))
    val entered = java.util.concurrent.CountDownLatch(1)
    val letGo = java.util.concurrent.CountDownLatch(1)
    val comments = j3.review.ReviewComments()
    val session = ThreadSession(id, store, AgentDefinitions.replay, background, manager)
    val model = ChatViewModel(id, store, session, "Replay", AgentDefinitions.replay.modes, background, comments, worktrees = manager).loaded()
    kotlinx.coroutines.runBlocking { model.await { it.newThread?.worktree == true } }
    manager.beforeGit = { _, args ->
      if (args.take(2) == listOf("worktree", "add")) {
        entered.countDown()
        letGo.await()
      }
      null
    }
    return Stuck(store, id, model, comments, entered, letGo)
  }

  @Test
  fun `a first message that waited with review comments in it comes back with them`() = withTempHome { home ->
    agentTest { background ->
      val f = stuck(background, home)
      val backs = kotlinx.coroutines.channels.Channel<ComposerRequest>(kotlinx.coroutines.channels.Channel.UNLIMITED)
      val listening = kotlinx.coroutines.CompletableDeferred<Unit>()
      val listener = background.launch {
        ComposerRequests.requests.onSubscription { listening.complete(Unit) }.collect { if (it.threadId == f.id && it.back != null) backs.send(it) }
      }
      listening.await()
      assertTrue(f.model.send("first"))
      f.model.boxEmptied()
      f.entered.await()
      // While the worktree of the first is made: a second message, with a review comment, waits behind it.
      f.comments.add(f.id, "a.txt", 3, 3, "x", "rename this")
      f.model.await { it.comments.isNotEmpty() }
      val whole = j3.review.formatReview(f.comments.list(f.id), "second")
      assertTrue(f.model.send("second"))
      f.model.boxEmptied()
      val waiting = f.model.await { it.queued.isNotEmpty() && it.comments.isEmpty() }.queued.single()
      f.letGo.countDown()
      assertEquals(Draft("first"), withTimeout(10_000) { backs.receive() }.back)
      // Sent now, it does not start the thread either: it comes back with the comments that are in it and nowhere else.
      assertTrue(f.model.sendNow(waiting.id))
      assertEquals(Draft(whole), withTimeout(10_000) { backs.receive() }.back)
      listener.cancel()
      DraftWrites.await(f.id)
      val draft = Drafts().readDraft(f.id).text
      assertTrue("rename this" in draft && "first" in draft && "second" in draft, draft)
      assertTrue(f.store.transcript(f.id).isEmpty())
    }
  }

  @Test
  fun `a first message that comes back after its tab closed is put in front of the draft that is on the disk then`() = withTempHome { home ->
    agentTest { background ->
      val f = stuck(background, home)
      val back = kotlinx.coroutines.CompletableDeferred<ComposerRequest>()
      val listening = kotlinx.coroutines.CompletableDeferred<Unit>()
      val listener = background.launch {
        ComposerRequests.requests.onSubscription { listening.complete(Unit) }.collect { if (it.threadId == f.id && it.back != null) back.complete(it) }
      }
      listening.await()
      assertTrue(f.model.send("pwd"))
      f.model.boxEmptied()
      f.entered.await()
      // The tab closes while the worktree is made. Another tab of the thread writes a newer draft.
      f.model.closed()
      DraftWrites.await(f.id)
      Drafts().write(f.id, "newer words")
      f.letGo.countDown()
      val request = withTimeout(10_000) { back.await() }
      listener.cancel()
      // For any box of the thread: the one it left is gone.
      assertEquals(Draft("pwd") to null, request.back to request.owner)
      DraftWrites.await(f.id)
      assertEquals("pwd\n\nnewer words", Drafts().readDraft(f.id).text)
    }
  }

  @Test
  fun `a message does not take a review comment that is being removed`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val order = java.util.concurrent.CopyOnWriteArrayList<String>()
      val removing = java.util.concurrent.CountDownLatch(1)
      val letGo = java.util.concurrent.CountDownLatch(1)
      f.model.removeOne = {
        removing.countDown()
        letGo.await()
        order += "removed"
      }
      val real = f.model.takeComments
      f.model.takeComments = { order += "taken"; real() }
      f.model.removeComment("c1")
      removing.await()
      val send = Thread { f.model.send("count") }
      send.start()
      // The press waits for the removal: it has not read the comments, and does not go on by itself.
      while (send.isAlive && send.state != Thread.State.WAITING && send.state != Thread.State.TIMED_WAITING) Thread.onSpinWait()
      assertTrue(send.isAlive, "the message went on while the comment was being removed: $order")
      assertEquals(emptyList<String>(), order.toList())
      letGo.countDown()
      send.join()
      assertEquals(listOf("removed", "taken"), order.toList())
    }
  }

  @Test
  fun `a review comment is removed off the caller's thread`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val ran = java.util.concurrent.CompletableFuture<Thread>()
      f.model.removeOne = { ran.complete(Thread.currentThread()) }
      f.model.removeComment("c1")
      assertTrue(ran.get(10, java.util.concurrent.TimeUnit.SECONDS) !== Thread.currentThread(), "removed on the caller's thread")
    }
  }

  @Test
  fun `a git that could not be read is not taken for no repository - the worktree choice stays and the row says so until git is read`() = withTempHome { home ->
    agentTest { background ->
      val real = home.toRealPath()
      val repo = j3.worktrees.gitRepo(real.resolve("code").resolve("app"))
      val store = ThreadStore()
      val id = store.create(repo.toString(), "replay", null, "New thread", true).id
      val manager = j3.worktrees.WorktreeManager(real.resolve("worktrees"))
      // git does not answer: the command did not end by itself.
      manager.beforeGit = { _, _ -> j3.git.GitRun(false, ByteArray(0), "", exit = null) }
      val model = ChatViewModel(id, store, ThreadSession(id, store, AgentDefinitions.replay, background, manager), "Replay", AgentDefinitions.replay.modes, background, worktrees = manager)
      model.await { it.newThread != null }
      // Read once more, to its end: the row was tidied with what was read.
      model.readRowAgain().join()
      val unread = model.await { it.newThread != null }.newThread!!
      assertTrue(unread.gitUnread)
      assertEquals(PlaceKind.UNREAD, placeParts(unread, cloning = false).kind)
      assertEquals(false, unread.canWorktree)
      assertTrue(store.get(id)!!.wantsWorktree, "the worktree choice was cleared for a git that could not be read")
      // Try again, with a git that answers.
      manager.beforeGit = null
      model.readRowAgain().join()
      val read = model.await { it.newThread?.gitUnread == false }.newThread!!
      assertEquals(true to true, read.canWorktree to read.worktree)
    }
  }

  @Test
  fun `a file menu that opens reads nothing of the thread on the caller's thread`() = withTempHome { home ->
    agentTest { background ->
      val folder = java.nio.file.Files.createDirectories(home.resolve("project"))
      java.nio.file.Files.writeString(folder.resolve("alpha.txt"), "a")
      val store = ThreadStore()
      val id = store.create(folder.toString(), "replay", null, "New thread").id
      val watched = java.util.concurrent.atomic.AtomicReference<Thread>()
      val onCaller = java.util.concurrent.atomic.AtomicBoolean(false)
      // The state is read through here: where it is read is seen.
      val model = ChatViewModel(id, store, ThreadSession(id, store, AgentDefinitions.replay, background), "Replay", AgentDefinitions.replay.modes, background,
                                allAgents = { if (Thread.currentThread() === watched.get()) onCaller.set(true); listOf(AgentDefinitions.replay) }).loaded()
      watched.set(Thread.currentThread())
      model.fileMenuOpened()
      watched.set(null)
      model.await { it.filesRevision == 1 && !it.filesListing }
      assertFalse(onCaller.get(), "the thread was read on the caller's thread")
      assertEquals(listOf("alpha.txt"), model.files(""))
    }
  }

  @Test
  fun `before its agent has started a thread shows what that agent listed last time, and after a change of agent the list of the other one`() = withTempHome { home ->
    agentTest { background ->
      val kept = j3.agents.KnownModels(home.resolve("agent-models.json"))
      kept.put("replay", null, listOf(j3.agents.ModelChoice("m1", "Model One")), listOf(j3.agents.ModelChoice("e1", "Low")))
      kept.put("fake", null, listOf(j3.agents.ModelChoice("f1", "Fake One")), emptyList())
      val fake = AgentDefinition("fake", "Fake") { error("never started") }
      val store = ThreadStore()
      val id = store.create("/tmp", "replay", null, "New thread").id
      val session = ThreadSession(id, store, AgentDefinitions.replay, background, knownModels = kept)
      val model = ChatViewModel(id, store, session, "Replay", AgentDefinitions.replay.modes, background, agents = listOf(AgentDefinitions.replay, fake), known = kept)
      val before = model.await { it.modelsKept && it.models.isNotEmpty() && it.newThread != null }
      assertEquals(listOf("Model One") to listOf("Low"), before.models.map { it.label } to before.efforts.map { it.label })
      // A choice from the kept list is the thread's, and the button says it.
      model.selectModel("m1")
      model.selectEffort("e1")
      val picked = model.await { it.modelId == "m1" && it.effortId == "e1" }
      assertEquals("Replay · Model One · Low", pickerLabel(picked.agentName, chosen(picked.models, picked.modelId), chosen(picked.efforts, picked.effortId)))
      // Another agent: its own kept list, and nothing of the choice made for the first.
      model.setAgent("fake")
      val other = model.await { it.agentName == "Fake" && it.models.map { m -> m.id } == listOf("f1") }
      assertEquals(listOf(null, null, true, emptyList<j3.agents.ModelChoice>()), listOf(other.modelId, other.effortId, other.modelsKept, other.efforts))
      // Back, and started: the session's own list, which is not said to be kept, and is the one kept from now on.
      model.setAgent("replay")
      model.await { it.agentName == "Replay" && it.models.map { m -> m.id } == listOf("m1") }
      model.send("count")
      val started = model.await { s -> !s.running && s.items.any { it is TranscriptItem.AgentMessage } && !s.modelsKept }
      assertEquals(session.models.value, started.models)
      assertTrue(started.models.isNotEmpty() && started.models.none { it.id == "m1" })
      assertEquals(session.models.value, kept.of("replay", null)?.models)
    }
  }

  @Test
  fun `before the first thread of an agent the picker looks for its models, and fills in when the check ends`() = withTempHome { home ->
    agentTest { background ->
      val kept = j3.agents.KnownModels(home.resolve("agent-models.json"))
      val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
      val checks = j3.agents.ModelChecks(background, kept, version = { null }, folder = { home.resolve("model-check") }, check = { _, _ ->
        gate.await()
        j3.agents.Known(listOf(j3.agents.ModelChoice("gpt-6.2-sol", "GPT-6.2 Sol")), listOf(j3.agents.ModelChoice("high", "High")), current = "gpt-6.2-sol")
      })
      val codex = AgentDefinition("codex", "Codex") { error("never started") }
      val store = ThreadStore()
      val id = store.create("/tmp", "codex", null, "New thread").id
      val model = ChatViewModel(id, store, ThreadSession(id, store, codex, background), "Codex", emptyList(), background, agents = listOf(codex), known = kept, checks = checks)
      val looking = model.await { it.modelsNote == ModelsNote.LOOKING }
      assertEquals(emptyList<j3.agents.ModelChoice>() to emptyList<j3.agents.ModelChoice>(), looking.models to looking.efforts)
      gate.complete(Unit)
      val filled = model.await { it.models.isNotEmpty() }
      assertEquals(listOf("GPT-6.2 Sol") to listOf("High"), filled.models.map { it.label } to filled.efforts.map { it.label })
      assertEquals(null, filled.modelsNote)
    }
  }

  @Test
  fun `N111 - a list of the adapter before says so until the new adapter came, and then fills in by itself`() = withTempHome { home ->
    agentTest { background ->
      val kept = j3.agents.KnownModels(home.resolve("agent-models.json"))
      kept.put("claude", null, listOf(j3.agents.ModelChoice("opus", "Opus 5.5")), emptyList())
      kept.checked("claude", System.currentTimeMillis(), "2.1.358", listedNone = false, adapter = "0.112.0")
      val there = java.util.concurrent.atomic.AtomicBoolean()
      val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
      val checks = j3.agents.ModelChecks(background, kept, version = { "2.1.358" }, folder = { home.resolve("model-check") }, adapter = { "0.119.2" }, adapterThere = { there.get() }, check = { _, _ ->
        gate.await()
        j3.agents.Known(listOf(j3.agents.ModelChoice("opus", "Opus 5.6")), emptyList(), current = "opus")
      })
      val claude = AgentDefinition("claude", "Claude Code") { error("never started") }
      val store = ThreadStore()
      val id = store.create("/tmp", "claude", null, "New thread").id
      val model = ChatViewModel(id, store, ThreadSession(id, store, claude, background), "Claude Code", emptyList(), background, agents = listOf(claude), known = kept, checks = checks)
      assertEquals(listOf("Opus 5.5"), model.await { it.modelsOlder }.models.map { it.label })
      there.set(true)
      checks.requestAfter("claude")
      withTimeout(10_000) { checks.running.first { "claude" in it } }
      assertTrue(model.await { it.models.isNotEmpty() }.modelsOlder, "it is read now")
      gate.complete(Unit)
      assertEquals(listOf("Opus 5.6"), model.await { !it.modelsOlder && it.models.isNotEmpty() }.models.map { it.label })
    }
  }

  @Test
  fun `Antigravity says it is looking while its list is checked`() = withTempHome { home ->
    agentTest { background ->
      val kept = j3.agents.KnownModels(home.resolve("agent-models.json"))
      val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
      val checks = j3.agents.ModelChecks(background, kept, version = { null }, folder = { home.resolve("model-check") },
                                         check = { _, _ -> error("no session") },
                                         list = { gate.await(); listOf(j3.agents.ModelChoice("a-high", "A (High)")) })
      val agy = AgentDefinition("antigravity", "Antigravity") { error("never started") }
      val store = ThreadStore()
      val id = store.create("/tmp", "antigravity", null, "New thread").id
      val model = ChatViewModel(id, store, ThreadSession(id, store, agy, background), "Antigravity", emptyList(), background, agents = listOf(agy), known = kept, checks = checks)
      val looking = model.await { it.modelsNote == ModelsNote.LOOKING }
      assertTrue("antigravity" in checks.running.value)
      assertEquals(emptyList<j3.agents.ModelChoice>(), looking.models)
      gate.complete(Unit)
      val filled = model.await { it.models.isNotEmpty() }
      assertEquals(listOf("A (High)"), filled.models.map { it.label })
      assertEquals(null, filled.modelsNote)
    }
  }

  @Test
  fun `another agent for a review that has not started is the program it was picked for, and a reviewer picked meanwhile stays`() = withTempHome {
    agentTest { background ->
      val codex = AgentDefinition("codex", "Codex", modeIds = mapOf(j3.permissions.PermissionMode.SUPERVISED to "read-only")) { error("never started") }
      val claude = AgentDefinition("claude", "Claude Code", modeIds = mapOf(j3.permissions.PermissionMode.PLAN to "plan", j3.permissions.PermissionMode.SUPERVISED to "default")) { error("never started") }
      val store = ThreadStore()
      val review = store.create("/tmp", "claude", null, "Review: T", review = j3.threads.ReviewMark(j3.review.ReviewOf("t", "T", ""), reviewer = j3.threads.AgentIdentity("claude"))).id
      val model = ChatViewModel(review, store, ThreadSession(review, store, claude, background), "Claude Code", emptyList(), background, agents = listOf(claude, codex))
      model.setAgent("codex")
      model.await { it.agentName == "Codex" }
      assertEquals("codex" to j3.threads.AgentIdentity("codex"), store.get(review)!!.let { it.agentId to it.openingAs })
      // A thread that is no review has no such program, and the pick of another window in this moment stays.
      val id = store.create("/tmp", "claude", null, "New thread").id
      val pick = j3.threads.ReviewerPick(j3.threads.AgentIdentity("codex"), "Codex")
      val session = ThreadSession(id, store, claude, background)
      val other = ChatViewModel(id, store, session, "Claude Code", emptyList(), background, agents = listOf(claude, codex))
      other.whileRowChangeIsWorkedOut = { store.setReviewer(id, pick) }
      other.setAgent("codex")
      other.await { it.agentName == "Codex" }
      assertEquals(Triple("codex", null, pick), store.get(id)!!.let { Triple(it.agentId, it.openingAs, it.reviewer) })
    }
  }

  @Test
  fun `an agent that j3 does not check says why its list comes later, and a pick that left the list is named over the box`() = withTempHome { home ->
    agentTest { background ->
      val kept = j3.agents.KnownModels(home.resolve("agent-models.json"))
      val checks = j3.agents.ModelChecks(background, kept, version = { null }, folder = { home.resolve("model-check") }, check = { _, _ -> error("never checked") })
      val gemini = AgentDefinition("gemini", "Gemini CLI") { error("never started") }
      val codex = AgentDefinition("codex", "Codex") { error("never started") }
      val store = ThreadStore()
      val id = store.create("/tmp", "gemini", null, "New thread").id
      val model = ChatViewModel(id, store, ThreadSession(id, store, gemini, background), "Gemini CLI", emptyList(), background, agents = listOf(gemini, codex), known = kept, checks = checks)
      assertEquals(ModelsNote.NOT_CHECKED, model.await { it.modelsNote == ModelsNote.NOT_CHECKED }.modelsNote)
      // A check of Gemini CLI was not seen to leave a conversation: the note says it could.
      assertFalse(model.state.value.modelsLeaveHistory)
      // Codex: a pick from its list before, and a newer list without it.
      kept.put("codex", null, listOf(j3.agents.ModelChoice("gpt-6.2-astra", "GPT-6.2 Astra"), j3.agents.ModelChoice("gpt-6.2-sol", "GPT-6.2 Sol")), emptyList(), current = "gpt-6.2-sol")
      kept.checked("codex", System.currentTimeMillis(), null, listedNone = false)
      model.setAgent("codex")
      model.await { it.agentName == "Codex" && it.models.isNotEmpty() }
      model.selectModel("gpt-6.2-astra")
      model.await { it.modelId == "gpt-6.2-astra" }
      kept.put("codex", null, listOf(j3.agents.ModelChoice("gpt-6.2-sol", "GPT-6.2 Sol")), emptyList(), current = "gpt-6.2-sol")
      model.pickerOpened()
      val gone = model.await { it.gonePick != null }
      assertEquals(GonePick("gpt-6.2-astra", "GPT-6.2 Astra", "GPT-6.2 Sol"), gone.gonePick)
      // Codex on bcbf119: a check found that Codex lists no model now. The pick is still named, and its default runs.
      kept.put("codex", null, emptyList(), emptyList())
      kept.checked("codex", System.currentTimeMillis(), null, listedNone = true)
      model.pickerOpened()
      assertEquals(GonePick("gpt-6.2-astra", "GPT-6.2 Astra", "Codex's default"), model.await { it.gonePick?.instead == "Codex's default" }.gonePick)
    }
  }

  @Test
  fun `a thread set to a full ID of Claude shows the name and ticks the row that the agent takes it for`() = withTempHome { home ->
    agentTest { background ->
      val kept = j3.agents.KnownModels(home.resolve("agent-models.json"))
      kept.put("claude", null, listOf(j3.agents.ModelChoice("opus", "Opus 5.6"), j3.agents.ModelChoice("claude-opus-5-5", "Opus 5.5")), emptyList(), current = "opus")
      val claude = AgentDefinition("claude", "Claude Code") { error("never started") }
      val store = ThreadStore()
      val id = store.create("/tmp", "claude", "claude-opus-5-6", "New thread").id
      val model = ChatViewModel(id, store, ThreadSession(id, store, claude, background, knownModels = kept), "Claude Code", emptyList(), background, agents = listOf(claude), known = kept)
      val shown = model.await { it.models.isNotEmpty() }
      assertEquals("Opus 5.6", chosen(shown.models, shown.modelId)?.label)
      assertEquals(listOf("opus", "claude-opus-5-5"), shown.models.map { it.id })
      assertEquals(null, shown.gonePick)
      // The thread keeps what the user set until the agent says what it runs.
      assertEquals("claude-opus-5-6", store.get(id)!!.modelId)
    }
  }

  @Test
  fun `a model that the agent reports and does not list is the thread's, in the picker and on the button, also after j3 starts again`() = withTempHome { home ->
    agentTest { background ->
      val kept = j3.agents.KnownModels(home.resolve("agent-models.json"))
      val replay = AgentDefinition("replay", "Replay") { ReplayAgent.connect(it, modelsAsConfigOption = true) }
      val store = ThreadStore()
      val id = store.create("/tmp", "replay", null, "New thread").id
      val session = ThreadSession(id, store, replay, background, knownModels = kept)
      val model = ChatViewModel(id, store, session, "Replay", emptyList(), background, agents = listOf(replay), known = kept)
      session.send("/model replay-next")
      val told = model.await { it.modelId == "replay-next" && it.models.any { m -> m.id == "replay-next" } }
      assertEquals("replay-next · Low", modelButtonLabel("Replay", chosen(told.models, told.modelId), chosen(told.efforts, told.effortId)))
      session.close()
      // As after a restart of j3: the agent has not started, and the list is the kept one.
      val again = ChatViewModel(id, store, ThreadSession(id, store, replay, background, knownModels = kept), "Replay", emptyList(), background, agents = listOf(replay), known = kept)
      val before = again.await { it.models.isNotEmpty() && it.modelId == "replay-next" }
      assertEquals(null, before.gonePick)
      assertEquals("replay-next", chosen(before.models, before.modelId)?.label)
    }
  }

  @Test
  fun `a kept list is of the command it was listed with - an agent set up anew under the same id has none`() = withTempHome { home ->
    agentTest { background ->
      val kept = j3.agents.KnownModels(home.resolve("agent-models.json"))
      fun custom(command: List<String>) = AgentDefinition("mine", "Mine", custom = j3.settings.CustomAgent("mine", "Mine", command)) { error("never started") }
      kept.put("mine", listOf("agent-a"), listOf(j3.agents.ModelChoice("a1", "A One")), emptyList())
      val now = java.util.concurrent.atomic.AtomicReference(listOf(custom(listOf("agent-a"))))
      val store = ThreadStore()
      val id = store.create("/tmp", "mine", null, "New thread").id
      val model = ChatViewModel(id, store, ThreadSession(id, store, now.get().single(), background), "Mine", emptyList(), background, allAgents = { now.get() }, known = kept)
      model.await { it.modelsKept && it.models.map { m -> m.id } == listOf("a1") }
      // The settings give the id another command. Whatever makes the view read next, the old list is not shown.
      now.set(listOf(custom(listOf("agent-b"))))
      store.update(id) { it.copy(title = "read again") }
      val after = model.await { it.title == "read again" }
      assertEquals(emptyList<j3.agents.ModelChoice>() to false, after.models to after.modelsKept)
    }
  }

  @Test
  fun `a model or an effort picked for the agent the thread had before is not written to the thread of another agent`() = withTempHome { home ->
    agentTest { background ->
      val fake = AgentDefinition("fake", "Fake") { error("never started") }
      val store = ThreadStore()
      val id = store.create("/tmp", "replay", null, "New thread").id
      val session = ThreadSession(id, store, AgentDefinitions.replay, background)
      val model = ChatViewModel(id, store, session, "Replay", AgentDefinitions.replay.modes, background, agents = listOf(AgentDefinitions.replay, fake))
      model.await { it.newThread != null }
      model.setAgent("fake")
      model.await { it.agentName == "Fake" }
      // Presses that were made while the thread still had Replay arrive now.
      model.selectModel("m1", forAgent = "replay").join()
      model.selectEffort("e1", forAgent = "replay").join()
      assertEquals(null to null, store.get(id)!!.let { it.modelId to it.effortId })
      // A press for the agent the thread has is taken.
      model.selectModel("f1").join()
      assertEquals("f1", store.get(id)!!.modelId)
    }
  }

  @Test
  fun `the card of another thread of the project is pressed for its conversation and its branch, and pressed again takes the conversation back`() = withTempHome { home ->
    agentTest { background ->
      val real = home.toRealPath()
      val repo = j3.worktrees.gitRepo(real.resolve("code").resolve("app"))
      j3.worktrees.git(repo, "branch", "j3/paste-fix")
      val store = ThreadStore()
      val source = store.create(repo.toString(), "replay", null, "Fix paste into composer").id
      store.update(source) { it.copy(branch = "j3/paste-fix", sessionId = "s", finishedAt = 5) }
      // A thread of the project that never began is not one to continue.
      store.create(repo.toString(), "replay", null, "Empty")
      val id = store.create(repo.toString(), "replay", null, "New thread").id
      val manager = j3.worktrees.WorktreeManager(real.resolve("worktrees"))
      val model = ChatViewModel(id, store, ThreadSession(id, store, AgentDefinitions.replay, background, manager), "Replay", AgentDefinitions.replay.modes, background, worktrees = manager)
      val offered = model.await { it.continueCard != null }.continueCard
      assertEquals(StartCard("Continue “Fix paste into composer”", "Continue with recent messages, active notes and the branch j3/paste-fix", chosen = false), offered)
      // Another thread of the project comes up after the card was drawn: the press is for the thread the card named.
      val later = store.create(repo.toString(), "replay", null, "Came up later").id
      store.update(later) { it.copy(sessionId = "s", finishedAt = 9) }
      model.toggleContinue(source)
      val chosen = model.await { it.continueCard?.chosen == true && it.newThread?.baseBranch == "j3/paste-fix" }
      assertEquals("Continue with recent messages, active notes and the branch j3/paste-fix", chosen.continueCard!!.line)
      // In This checkout the worktree does not start from that branch, and the card does not say it does.
      model.setWorktree(false)
      assertEquals("Continue with recent messages and a copy of the active notes", model.await { it.newThread?.worktree == false }.continueCard!!.line)
      model.setWorktree(true)
      model.setBaseBranch("j3/paste-fix")
      model.await { it.newThread?.baseBranch == "j3/paste-fix" }
      assertEquals(true, chosen.newThread!!.worktree)
      assertEquals(listOf(source, "Fix paste into composer", true, "j3/paste-fix"), store.get(id)!!.let { listOf(it.continues, it.continuesTitle, it.wantsWorktree, it.baseBranch) })
      // Nothing was sent, and nothing is recorded.
      assertTrue(store.transcript(id).isEmpty() && store.get(id)!!.sessionId == null)
      model.toggleContinue()
      model.await { it.continueCard?.chosen == false }
      assertEquals(listOf(null, null, true, "j3/paste-fix"), store.get(id)!!.let { listOf(it.continues, it.continuesTitle, it.wantsWorktree, it.baseBranch) })
      // Another project: the thread of this one is not continued there.
      model.toggleContinue(source)
      model.await { it.continueCard?.chosen == true }
      model.setProject(j3.ui.SCRATCH_PROJECT)
      val moved = model.await { it.newThread?.project == j3.ui.SCRATCH_PROJECT }
      assertEquals(null to null, moved.continueCard to store.get(id)!!.continues)
    }
  }

  @Test
  fun `the first prompts of the project's threads are offered again as they were typed, and not the one that is in the box`() = withTempHome { home ->
    agentTest { background ->
      val folder = java.nio.file.Files.createDirectories(home.toRealPath().resolve("code").resolve("app")).toString()
      val store = ThreadStore()
      fun started(project: String, vararg said: TranscriptItem): String {
        val id = store.create(project, "replay", null, "A thread").id
        said.forEach { store.append(id, it) }
        store.flush(id)
        store.update(id) { it.copy(sessionId = "s", finishedAt = 5) }
        return id
      }
      val comment = j3.review.ReviewComment("c1", "src/Box.kt", 3, 3, "val a = 1", "rename this")
      // Typed text only: no review comment, no attachment, and the first message, not a later or a steered one.
      started(folder, TranscriptItem.UserMessage("t1-u", j3.review.formatReview(listOf(comment), "Write the follow-ups doc"),
                                                 attachments = listOf(j3.agents.Attachment("/tmp/secret.txt", "secret.txt", j3.agents.AttachmentKind.FILE))),
              TranscriptItem.UserMessage("t2-u", "a later message"))
      val paste = started(folder, TranscriptItem.UserMessage("t1-u", "Fix the paste"))
      started(folder, TranscriptItem.UserMessage("t1-u", "/usage"))
      started("/tmp/elsewhere", TranscriptItem.UserMessage("t1-u", "of another project"))
      val id = store.create(folder, "replay", null, "New thread").id
      val model = ChatViewModel(id, store, ThreadSession(id, store, AgentDefinitions.replay, background), "Replay", AgentDefinitions.replay.modes, background)
      val offered = model.await { it.recent.size == 2 }.recent
      assertEquals(setOf("Write the follow-ups doc", "Fix the paste"), offered.map { it.second }.toSet())
      assertTrue(offered.all { it.first.title.startsWith("Recent: “") && it.first.line == "Used once this week" }, "$offered")
      assertTrue(offered.none { "rename this" in it.second || "secret" in it.second })
      // What is in the box is not offered beside it.
      model.saveDraft("Fix the paste")
      assertEquals(listOf("Write the follow-ups doc"), model.await { it.recent.size == 1 }.recent.map { it.second })
      // Nothing of this sends anything.
      assertTrue(store.transcript(id).isEmpty() && store.get(id)!!.sessionId == null)
      // A thread that is deleted takes its prompt with it, also from a form that is open.
      model.saveDraft("")
      model.await { it.recent.size == 2 }
      store.delete(paste)
      assertEquals(listOf("Write the follow-ups doc"), model.await { it.recent.size == 1 }.recent.map { it.second })
    }
  }

  @Test
  fun `a prompt kept with its thread is offered without its conversation being read, and a thread that moves to another project takes its prompt with it`() = withTempHome { home ->
    agentTest { background ->
      val folder = java.nio.file.Files.createDirectories(home.toRealPath().resolve("code").resolve("app")).toString()
      val store = ThreadStore()
      fun started(first: String?, said: String): String {
        val id = store.create(folder, "replay", null, "A thread").id
        store.append(id, TranscriptItem.UserMessage("t1-u", said))
        store.flush(id)
        store.update(id) { it.copy(sessionId = "s", finishedAt = 5, firstPrompt = first) }
        return id
      }
      // What the thread keeps wins over what its conversation says; a thread that keeps none is read.
      val kept = started("Kept with the thread", "what the conversation says")
      started(null, "Read from the conversation")
      val id = store.create(folder, "replay", null, "New thread").id
      val model = ChatViewModel(id, store, ThreadSession(id, store, AgentDefinitions.replay, background), "Replay", AgentDefinitions.replay.modes, background)
      assertEquals(setOf("Kept with the thread", "Read from the conversation"), model.await { it.recent.size == 2 }.recent.map { it.second }.toSet())
      store.update(kept) { it.copy(projectPath = "/tmp/elsewhere") }
      assertEquals(listOf("Read from the conversation"), model.await { it.recent.size == 1 }.recent.map { it.second })
    }
  }

  @Test
  fun `a worktree choice or base branch that no longer fits the folder is cleared when the empty thread is shown, not kept unseen`() = withTempHome { home ->
    agentTest { background ->
      val real = home.toRealPath()
      val repo = j3.worktrees.gitRepo(real.resolve("code").resolve("app"))
      val plain = java.nio.file.Files.createDirectories(real.resolve("plain"))
      val store = ThreadStore()
      fun model(id: String) = ChatViewModel(id, store, ThreadSession(id, store, AgentDefinitions.replay, background), "Replay", AgentDefinitions.replay.modes, background)
      // A branch that was deleted: the row would show "where the checkout is" while the thread still said otherwise.
      val gone = store.create(repo.toString(), "replay", null, "New thread", wantsWorktree = true).id
      store.update(gone) { it.copy(baseBranch = "deleted") }
      val first = model(gone)
      first.await { it.newThread != null && store.get(gone)!!.baseBranch == null }
      assertEquals(true, store.get(gone)!!.wantsWorktree)
      // A worktree asked for in a folder that is not a repository.
      val notRepo = store.create(plain.toString(), "replay", null, "New thread", wantsWorktree = true).id
      store.update(notRepo) { it.copy(baseBranch = "main") }
      val second = model(notRepo)
      second.await { it.newThread != null && !store.get(notRepo)!!.wantsWorktree }
      assertEquals(null, store.get(notRepo)!!.baseBranch)
      // A thread that has a message keeps what it has.
      val used = store.create(repo.toString(), "replay", null, "New thread").id
      store.append(used, TranscriptItem.UserMessage("t1-u", "hi"))
      store.update(used) { it.copy(wantsWorktree = true, baseBranch = "deleted") }
      model(used).await { it.newThread?.locked == true }
      delay(300)
      assertEquals(true to "deleted", store.get(used)!!.wantsWorktree to store.get(used)!!.baseBranch)
    }
  }

  @Test
  fun `a message can be sent while a row change is asking git, without waiting for it`() = withTempHome { home ->
    agentTest { background ->
      val real = home.toRealPath()
      val repo = j3.worktrees.gitRepo(real.resolve("code").resolve("app"))
      val asking = kotlinx.coroutines.CompletableDeferred<Unit>()
      val release = java.util.concurrent.CountDownLatch(1)
      val store = ThreadStore()
      val id = store.create(repo.toString(), "replay", null, "New thread").id
      val session = ThreadSession(id, store, AgentDefinitions.replay, background)
      val model = ChatViewModel(id, store, session, "Replay", AgentDefinitions.replay.modes, background)
      // Stands for git taking its time over the question a row change asks.
      model.whileRowChangeIsWorkedOut = { asking.complete(Unit); release.await() }
      model.await { it.newThread != null }
      model.setWorktree(true)
      try {
        asking.await()
        val started = System.nanoTime()
        model.send("count")
        assertTrue((System.nanoTime() - started) / 1_000_000 < 1_000, "sending waited for git")
      }
      finally {
        release.countDown()
      }
      model.await { s -> !s.running && s.items.any { it is TranscriptItem.AgentMessage } }
      // The message was on its way first: the change that was still asking is not applied.
      delay(300)
      assertEquals(false, store.get(id)!!.wantsWorktree)
    }
  }

  @Test
  fun `a queued message is taken back for editing and is then no longer waiting`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.model.send("showcase")
      f.model.await { s -> s.items.any { it is TranscriptItem.Permission && !it.resolved } }
      f.model.send("second")
      f.model.send("third")
      val queued = f.model.await { it.queued.size == 2 }.queued
      assertEquals("second", f.model.editQueued(queued[0].id)?.text)
      assertEquals(listOf("third"), f.model.await { it.queued.size == 1 }.queued.map { it.text })
      assertEquals(null, f.model.editQueued(queued[0].id))
      f.model.stop()
      f.model.await { !it.running }
    }
  }

  @Test
  fun `comments in a message that went back to the queue are part of it, and do not come back beside it when it is edited`() = withTempHome { home ->
    agentTest { background ->
      val f = reviewFixture(background)
      f.comments.add(f.id, "a.txt", 3, 3, "x", "fix this")
      f.model.await { it.comments.isNotEmpty() }
      val expected = j3.review.formatReview(f.comments.list(f.id), "look")
      // Sent with nothing running, with a file that is gone: the message is not sent and waits in the queue.
      val gone = j3.agents.Attachment(home.resolve("gone.log").toString(), "gone.log", j3.agents.AttachmentKind.FILE)
      f.model.send("look", listOf(gone))
      val waiting = f.model.await { it.queued.isNotEmpty() }.queued.single()
      assertEquals(expected, waiting.text)
      // The comments are in its text now. They are not shown, and not kept, a second time.
      f.model.await { it.comments.isEmpty() }
      kotlinx.coroutines.withTimeout(10_000) { while (f.comments.list(f.id).isNotEmpty()) kotlinx.coroutines.delay(10) }
      assertEquals(expected, f.model.editQueued(waiting.id)?.text)
      delay(200)
      assertTrue(f.model.state.value.comments.isEmpty())
      assertTrue(f.comments.list(f.id).isEmpty())
    }
  }

  @Test
  fun `review comments go with a steered message, once, and the state says when steering is on offer`() = withTempHome {
    agentTest { background ->
      val f = reviewFixture(background, ReplayAgent.SLOW)
      assertEquals(false, f.model.state.value.canSteer)
      f.model.send("long")
      f.model.await { s -> s.running && s.canSteer && s.items.any { it is TranscriptItem.AgentMessage } }
      f.comments.add(f.id, "a.txt", 3, 3, "x", "added during the turn")
      f.model.await { it.comments.isNotEmpty() }
      val expected = j3.review.formatReview(f.comments.list(f.id), "mind this")
      f.model.steer("mind this")
      val steered = f.model.await { s -> s.items.any { it is TranscriptItem.UserMessage && it.steer } }
      assertEquals(expected, steered.items.filterIsInstance<TranscriptItem.UserMessage>().last().text)
      f.model.await { it.comments.isEmpty() }
      kotlinx.coroutines.withTimeout(10_000) { while (f.comments.list(f.id).isNotEmpty()) kotlinx.coroutines.delay(10) }
      // A message right behind it does not carry them again, and nothing was left in the queue to go out later.
      f.model.steer("and this")
      // The agent has taken both into the turn. The turn is stopped then, not waited for to its end, because how long
      // its 200 steps take depends on the machine.
      f.model.await { s -> s.items.count { it is TranscriptItem.UserMessage } == 3 && s.items.filterIsInstance<TranscriptItem.AgentMessage>().joinToString("") { it.text }.contains("and this") }
      f.model.stop()
      val done = f.model.await { s -> !s.running && s.queued.isEmpty() }
      assertEquals(listOf("long", expected, "and this"), done.items.filterIsInstance<TranscriptItem.UserMessage>().map { it.text })
      assertEquals(1, done.items.filterIsInstance<TranscriptItem.AgentMessage>().joinToString("") { it.text }.split("Review comments on your changes").size - 1)
    }
  }

  @Test
  fun `the agent's open question is in the state, and the answer goes to the agent`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      assertEquals(null, f.model.state.value.question)
      f.model.send("question")
      val open = f.model.await { it.question != null }.question!!
      assertEquals(listOf("question_0"), open.fields.map { it.id })
      f.model.answerQuestion(open.key, mapOf("question_0" to listOf("joda")))
      val done = f.model.await { s -> !s.running && s.items.any { it is TranscriptItem.AgentMessage } }
      assertEquals(null, done.question)
      assertEquals("You answered: question_0 = joda", (done.items.last { it is TranscriptItem.AgentMessage } as TranscriptItem.AgentMessage).text)
    }
  }

  @Test
  fun `a question dismissed in the panel is gone from the state and the agent gets no answer`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.model.send("question")
      val open = f.model.await { it.question != null }.question!!
      f.model.answerQuestion(open.key, null)
      val done = f.model.await { s -> !s.running && s.items.any { it is TranscriptItem.AgentMessage } }
      assertEquals(null, done.question)
      assertEquals("No answer, so nothing was changed.", (done.items.last { it is TranscriptItem.AgentMessage } as TranscriptItem.AgentMessage).text)
    }
  }

  @Test
  fun `a thread whose agent is gone shows what was said, says which agent is missing, and takes no message`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val id = store.create("/tmp", "custom:gone", null, "Old thread").id
      store.append(id, TranscriptItem.UserMessage("t1-u", "What does ShareLink do?"))
      store.append(id, TranscriptItem.AgentMessage("t1-a", "It makes a link."))
      var known = listOf(AgentDefinitions.replay)
      val session = ThreadSession(id, store, j3.agents.missingAgent("custom:gone") { null }, background)
      val model = ChatViewModel(id, store, session, "custom:gone", listOf(PermissionMode.SUPERVISED), background, agents = known, allAgents = { known })
      val state = model.await { it.items.size == 2 }
      assertEquals("This thread's agent \"custom:gone\" is not set up on this machine", state.missingAgent)
      assertFalse(state.canSend)
      assertEquals("custom:gone", state.agentName)
      model.send("hello?")
      delay(300)
      assertEquals(2, store.transcript(id).size)
      // The agent is added in the settings: the thread takes messages again.
      known = known + AgentDefinition("custom:gone", "Gone") { error("not started here") }
      store.update(id) { it.copy(title = "Old thread again") }
      val back = model.await { it.title == "Old thread again" }
      assertEquals(null, back.missingAgent)
      assertTrue(back.canSend)
      assertEquals("Gone", back.agentName)
    }
  }

  @Test
  fun `a thread whose agent is known misses nothing`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      assertEquals(null, f.model.await { true }.missingAgent)
      assertTrue(f.model.await { true }.canSend)
    }
  }

  @Test
  fun `a thread that is open and idle follows a change of the agents`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val id = store.create("/tmp", "custom:gone", null, "Old thread").id
      var known = listOf(AgentDefinitions.replay)
      val changed = kotlinx.coroutines.flow.MutableStateFlow(0)
      val session = ThreadSession(id, store, j3.agents.missingAgent("custom:gone") { null }, background)
      val model = ChatViewModel(id, store, session, "custom:gone", listOf(PermissionMode.SUPERVISED), background, agents = known, allAgents = { known }, agentsChanged = changed)
      model.await { it.missingAgent != null }
      // What the view reads when it is made is over: from here only the change can tell it.
      delay(700)
      known = known + AgentDefinition("custom:gone", "Gone") { error("not started here") }
      changed.value = 1
      assertTrue(model.await { it.missingAgent == null }.canSend)
    }
  }

  @Test
  fun `the scripts of the folder's j3 json become quick actions, and an added one is there after it was written`() = withTempHome {
    agentTest { background ->
      val folder = java.nio.file.Files.createTempDirectory("j3-quick")
      java.nio.file.Files.writeString(folder.resolve("j3.json"), """{"scripts":[{"name":"test","command":"make test"}],"other":1}""")
      val store = ThreadStore()
      val id = store.create(folder.toString(), "replay", null, "New thread").id
      val model = ChatViewModel(id, store, ThreadSession(id, store, AgentDefinitions.replay, background), "Replay", AgentDefinitions.replay.modes, background)
      val shown = model.await { it.quick.canAdd }
      assertEquals(listOf("test"), shown.quick.scripts.map { it.name })
      assertEquals(0, shown.turn)
      assertEquals(listOf(folder.fileName.toString()), shown.place)
      val file = model.commandsFile()!!
      assertEquals(folder.toString(), file.folder)
      // Changed on disk after the dialog read it: nothing is written, and the buttons show what the disk has.
      java.nio.file.Files.writeString(folder.resolve("j3.json"), """{"scripts":[{"name":"lint","command":"make lint"}]}""")
      assertEquals("j3.json changed on disk. Try again.", model.addQuickAction(file, "dev", "make dev"))
      assertEquals(listOf("lint"), model.await { s -> s.quick.scripts.any { it.name == "lint" } }.quick.scripts.map { it.name })
      assertEquals(null, model.addQuickAction(model.commandsFile()!!, "dev", "make dev"))
      assertEquals(listOf("lint", "dev"), model.await { it.quick.scripts.size == 2 }.quick.scripts.map { it.name })
    }
  }

  @Test
  fun `a file with a problem gives no quick action and no way to add one, and a turn counts`() = withTempHome {
    agentTest { background ->
      val folder = java.nio.file.Files.createTempDirectory("j3-quick")
      java.nio.file.Files.writeString(folder.resolve("j3.json"), "{ not json")
      val store = ThreadStore()
      val id = store.create(folder.toString(), "replay", null, "New thread").id
      val model = ChatViewModel(id, store, ThreadSession(id, store, AgentDefinitions.replay, background), "Replay", AgentDefinitions.replay.modes, background)
      model.send("pwd")
      val after = model.await { s -> !s.running && s.items.any { it is TranscriptItem.AgentMessage } && s.place.isNotEmpty() }
      assertEquals(1, after.turn)
      assertEquals(QuickActions(emptyList(), canAdd = false), after.quick)
      assertEquals("j3.json could not be read: it is not valid JSON.", model.addQuickAction(model.commandsFile()!!, "dev", "make dev"))
      assertEquals("{ not json", java.nio.file.Files.readString(folder.resolve("j3.json")))
    }
  }

  @Test
  fun `the quick actions follow the file when it changes on disk, with nobody asking`() = withTempHome {
    agentTest { background ->
      val folder = java.nio.file.Files.createTempDirectory("j3-quick")
      java.nio.file.Files.writeString(folder.resolve("j3.json"), """{"scripts":[{"name":"test","command":"make test"}]}""")
      val store = ThreadStore()
      val id = store.create(folder.toString(), "replay", null, "New thread").id
      val model = ChatViewModel(id, store, ThreadSession(id, store, AgentDefinitions.replay, background), "Replay", AgentDefinitions.replay.modes, background)
      model.await { it.quick.scripts.size == 1 }
      // Another command under the same name, and a file of another length: a button must not run the old command.
      java.nio.file.Files.writeString(folder.resolve("j3.json"), """{"scripts":[{"name":"test","command":"rm -rf build && make test"}]}""")
      assertEquals("rm -rf build && make test", model.await { s -> s.quick.scripts.any { it.command.startsWith("rm") } }.quick.scripts.single().command)
      // A change that leaves the file's size and date as they were is seen too.
      val file = folder.resolve("j3.json")
      val date = java.nio.file.Files.getLastModifiedTime(file)
      java.nio.file.Files.writeString(file, java.nio.file.Files.readString(file).replace("rm -rf build", "rm -rf other"))
      java.nio.file.Files.setLastModifiedTime(file, date)
      assertEquals("rm -rf other && make test", model.await { s -> s.quick.scripts.any { "other" in it.command } }.quick.scripts.single().command)
      java.nio.file.Files.delete(file)
      assertEquals(QuickActions(emptyList(), canAdd = true), model.await { it.quick.scripts.isEmpty() }.quick)
      // What the watcher keeps of a file is a short mark of its text, however long the file is.
      assertEquals(64, textMark(folder.resolve("big").also { java.nio.file.Files.writeString(it, "x".repeat(300_000)) }).length)
      assertEquals(textMark(folder.resolve("big")), textMark(folder.resolve("big")))
      assertEquals(false, textMark(folder.resolve("big")) == textMark(folder.resolve("other").also { java.nio.file.Files.writeString(it, "x".repeat(299_999) + "y") }))
    }
  }

  @Test
  fun `a quote that comes into the box after the press waits for the next message`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val id = store.create("/tmp", "replay", null, "New thread").id
      val quotes = j3.sessions.ThreadQuotes()
      val session = ThreadSession(id, store, AgentDefinitions.replay, background)
      val model = ChatViewModel(id, store, session, "Replay", AgentDefinitions.replay.modes, background, quotes = quotes).loaded()
      fun quote(name: String) = j3.sessions.ThreadQuote(name, "other", "Other thread", 1, "words of $name", fromProject = "/tmp")
      for (steer in listOf(false, true)) {
        assertEquals(true, quotes.add(id, quote("before-$steer")))
        // The files of the message are looked at in this moment, and the message is on its way.
        model.beforeSubmit = { quotes.add(id, quote("after-$steer")); model.beforeSubmit = null }
        // Said at the press itself: another one comes before the work of the press begins.
        val atPress = model.quoteIds()
        quotes.add(id, quote("between-$steer"))
        assertEquals(true, model.pressFromBox("count", steer = steer, quoted = atPress).sent)
        assertEquals(listOf("between-$steer", "after-$steer"), quotes.of(id).map { it.id })
        quotes.remove(id, "between-$steer")
        fun sent() = store.transcript(id).filterIsInstance<TranscriptItem.UserMessage>()
        while (sent().size < if (steer) 2 else 1) kotlinx.coroutines.delay(10)
        assertEquals(listOf("before-$steer"), sent().last().quotes.map { it.id })
        quotes.remove(id, "after-$steer")
        while (session.busy) kotlinx.coroutines.delay(10)
      }
    }
  }

  @Test
  fun `Enter cannot approve a request while a quote waits in the composer`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val id = store.create("/tmp", "replay", null, "New thread").id
      val quotes = j3.sessions.ThreadQuotes()
      val model = ChatViewModel(
        id, store, ThreadSession(id, store, AgentDefinitions.replay, background), "Replay", AgentDefinitions.replay.modes,
        background, quotes = quotes,
      )
      model.send("two-asks")
      val waiting = model.await { it.enter != null }.enter!!
      assertEquals(true, quotes.add(id, j3.sessions.ThreadQuote("q", "other", "Other thread", 1, "Check this", fromProject = "/tmp")))
      assertEquals(false, model.approveByEnter(waiting))
      quotes.remove(id, "q")
      assertEquals(true, model.approveByEnter(waiting))
    }
  }

  @Test
  fun `Enter approves nothing while a review comment waits to go out, although the view may not have it yet`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val id = store.create("/tmp", "replay", null, "New thread").id
      val comments = j3.review.ReviewComments()
      val model = ChatViewModel(id, store, ThreadSession(id, store, AgentDefinitions.replay, background), "Replay", AgentDefinitions.replay.modes, background, comments)
      model.send("two-asks")
      val waiting = model.await { it.enter != null }
      val comment = comments.add(id, "README.md", 2, 2, "quoted", "Say why.")
      assertEquals(false, model.approveByEnter(waiting.enter!!))
      comments.remove(id, comment.id)
      // A long paste that is still on its way into the box: Enter is for the message it belongs to.
      model.pastePending("a long paste")
      assertEquals(true, model.pastePending)
      assertEquals(false, model.approveByEnter(waiting.enter!!))
      model.pasteSettled("a long paste")
      assertEquals(false, model.pastePending)
      assertEquals(true, model.approveByEnter(waiting.enter!!))
    }
  }

  @Test
  fun `a long paste that is still being made into a file when the box goes away is kept as text of the draft`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.model.pastePending("a long paste")
      f.model.pastePending("another")
      f.model.pasteSettled("another")
      f.model.closeDraft("typed", emptyList())!!.join()
      assertEquals("typed\na long paste", f.model.fullDraft().text)
      // Settled: the box holds its chip or its text, and nothing is added.
      f.model.pasteSettled("a long paste")
      f.model.closeDraft("typed again", emptyList())!!.join()
      assertEquals("typed again", f.model.fullDraft().text)
    }
  }

  @Test
  fun `the state names the request and the one-time allow that Enter approves, while the turn waits on that one request`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      assertEquals(null, f.model.state.value.enter)
      f.model.send("two-asks")
      val waiting = f.model.await { it.enter != null }
      assertEquals(1, waiting.openRequests)
      val request = waiting.items.first { it.key == waiting.enter!!.key } as TranscriptItem.Permission
      val choice = request.choices.first { it.id == waiting.enter!!.choiceId }
      // Never a choice that keeps applying.
      assertTrue(choice.allows && choice.once)
      // What the view saw is checked against the thread as it is at the press: a request that is not the open one is not answered.
      assertEquals(false, f.model.approveByEnter(waiting.enter!!.copy(key = "gone")))
      assertEquals(false, f.model.approveByEnter(waiting.enter!!.copy(choiceId = "always")))
      assertEquals(false, (f.store.transcript(f.id).first { it.key == request.key } as TranscriptItem.Permission).resolved)
      assertEquals(true, f.model.approveByEnter(waiting.enter!!))
      // The request that was answered is no longer the one Enter is for.
      f.model.await { it.enter?.key != request.key }
      assertEquals(false, f.model.approveByEnter(waiting.enter!!))
    }
  }

  // --- Task Z.9 ----------------------------------------------------------------------------------------------------

  @Test
  fun `the live selection can be sent to another thread as it would go with a message, and stays the live selection`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val held = j3.ui.files.LiveSelections()
      val model = ChatViewModel(f.id, f.store, f.session, "Replay", AgentDefinitions.replay.modes, background, selections = held).loaded()
      assertNull(model.liveSelectionText())
      val sel = j3.ui.files.LiveSelection(f.id, "src/a.kt", 3, 3)
      held.set("editor", sel, folder = "/tmp") { "val a = 1" }
      val text = model.liveSelectionText()
      assertEquals(j3.sessions.withSelections(listOf(j3.sessions.SelectionPayload("src/a.kt", 3, 3, "val a = 1")), ""), text)
      assertTrue("val a = 1" in text!!)
      // Codex on Z.9: the chip that was pressed names its selection; another selection that took its place meanwhile is not sent for it.
      assertEquals(text, model.liveSelectionText(sel.key))
      held.set("editor", sel.copy(startLine = 9, endLine = 9), folder = "/tmp") { "val other = 2" }
      assertNull(model.liveSelectionText(sel.key))
      held.set("editor", sel, folder = "/tmp") { "val a = 1" }
      // Nothing was taken: the selection is still the one that goes with the next message.
      assertEquals(sel.key, held.shown(f.id)?.key)
    }
  }

  // --- N0b.1 ------------------------------------------------------------------------------------------------------

  @Test
  fun `a thread that is read while its view is still being made is read all the same`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val id = store.create("/tmp", "replay", null, "New thread").id
      val session = ThreadSession(id, store, AgentDefinitions.replay, background)
      // What the view listens to is read in the thread that makes it, before the making has ended: as it happens
      // by chance when another thread is quick. Every reading from another thread is given up, so that only those count.
      val making = Thread.currentThread()
      val inline = CoroutineScope(SupervisorJob() + kotlinx.coroutines.Dispatchers.Unconfined)
      var readWhileMade = 0
      try {
        val model = ChatViewModel(id, store, session, AgentDefinitions.replay.name, AgentDefinitions.replay.modes, inline, allAgents = {
          if (Thread.currentThread() !== making) throw kotlinx.coroutines.CancellationException("a reading of another thread")
          readWhileMade++
          emptyList()
        })
        assertTrue(readWhileMade > 0, "nothing was read while the view was made")
        assertEquals(null to false, model.state.value.readProblem to model.state.value.loading)
        assertTrue(model.state.value.takesAnswers)
      }
      finally {
        inline.cancel()
      }
    }
  }

  /**
   * A thread whose agent starts the trial's background command in each turn, with the output file [outputPath]. Its
   * session is `s-1`.
   */
  private fun backgroundFixture(background: CoroutineScope, outputPath: String = j3.threads.TRIAL_PATH): Fixture {
    val store = ThreadStore()
    val id = store.create("/tmp", "scripted", null, "New thread").id
    val start = j3.threads.BackgroundStart("bii5195wh", outputPath)
    val agent = AgentDefinition("scripted", "Scripted") {
      j3.sessions.ScriptedAgent { j3.sessions.trialEvents(start = start) + j3.agents.AgentEvent.MessageChunk("Started.") + j3.agents.AgentEvent.TurnEnded("end_turn") }
    }
    val session = ThreadSession(id, store, agent, background, claudeConfig = { java.nio.file.Path.of("/nonexistent-j3-test-config") })
    val model = ChatViewModel(id, store, session, "Scripted", emptyList(), background)
    return Fixture(store, id, model.loaded(), session)
  }

  @Test
  fun `the state has the background commands of the whole thread, and the tasks that the session follows`() = withTempHome {
    agentTest { background ->
      val f = backgroundFixture(background)
      assertEquals(emptyList<BackgroundRow>(), f.model.state.value.background)
      assertEquals(emptySet<String>(), f.model.state.value.followed)
      f.model.send("go")
      // In the first state that has the item, the session follows its task already.
      val first = f.model.await { it.background.isNotEmpty() }
      assertEquals(setOf("bii5195wh"), first.followed)
      val state = f.model.await { s -> !s.running && s.background.isNotEmpty() }
      val row = state.background.single()
      assertEquals("bii5195wh", row.taskId)
      assertEquals(j3.threads.BackgroundState.RUNNING, row.state)
      assertEquals(j3.threads.TRIAL_PATH, row.outputPath)
      assertEquals("s-1", row.sessionId)
      assertEquals(listOf(row), backgroundRunning(state.background, state.followed))
      // The item makes no block of its own.
      assertTrue(state.blocks.none { it is ChatBlock.Single && it.item is TranscriptItem.Background })
      // Behind a cut the item is not in the conversation, and it is still a command of the thread.
      f.model.rewind("t1-u", restoreFiles = false).join()
      val cut = f.model.await { s -> s.items.any { it is TranscriptItem.Cut } }
      assertTrue(cut.items.none { it is TranscriptItem.Background })
      assertEquals(listOf("bii5195wh"), cut.background.map { it.taskId })
    }
  }

  private class StopFixture(
    val store: ThreadStore, val id: String, val model: ChatViewModel, val comments: j3.review.ReviewComments, val session: ThreadSession,
    /** Lets the turn of the message `slow` go on. */
    val gate: kotlinx.coroutines.CompletableDeferred<Unit>,
    /** Claude's record of the session `s-1`. */
    val record: java.nio.file.Path,
  )

  private val stopLine = "Stop the background command bii5195wh: ./gradlew test --tests 'app.*'"

  /**
   * A thread whose agent starts the trial's background command at `go`, waits at `slow`, and only answers each other
   * message. Its record is in [home], so a line of the record ends the task.
   */
  private fun stopFixture(background: CoroutineScope, home: java.nio.file.Path, subagent: Boolean = false): StopFixture {
    val config = home.resolve("claude-config")
    val record = java.nio.file.Files.createDirectories(config.resolve("projects").resolve("p")).resolve("s-1.jsonl")
    java.nio.file.Files.writeString(record, "{\"type\":\"user\"}\n")
    val start = j3.threads.BackgroundStart("bii5195wh", "/private/tmp/claude-501/p/s-1/tasks/bii5195wh.output")
    val agentStart = j3.threads.BackgroundStart(j3.threads.TRIAL_AGENT, "/private/tmp/claude-501/p/s-1/tasks/${j3.threads.TRIAL_AGENT}.output", j3.threads.BackgroundKind.SUBAGENT)
    val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
    val store = ThreadStore()
    val id = store.create("/tmp", "scripted", null, "New thread").id
    val agent = AgentDefinition("scripted", "Scripted") {
      object : j3.agents.AgentConnection by j3.sessions.ScriptedAgent(turn = { emptyList() }) {
        override fun prompt(message: j3.agents.Message): kotlinx.coroutines.flow.Flow<j3.agents.AgentEvent> = prompt(message.text)
        override fun prompt(message: j3.agents.Message, dispatch: j3.agents.Dispatch): kotlinx.coroutines.flow.Flow<j3.agents.AgentEvent> = kotlinx.coroutines.flow.flow { if (dispatch.claim()) prompt(message.text).collect { emit(it) } }
        // A stopped turn ends: the agent goes on to the end of its turn.
        override suspend fun cancel() { gate.complete(Unit) }
        override fun prompt(text: String): kotlinx.coroutines.flow.Flow<j3.agents.AgentEvent> = kotlinx.coroutines.flow.flow {
          if (text == "go") for (event in if (subagent) j3.sessions.subagentEvents(start = agentStart) else j3.sessions.trialEvents(start = start)) emit(event)
          emit(j3.agents.AgentEvent.MessageChunk("Heard. "))
          if (text == "slow") gate.await()
          emit(j3.agents.AgentEvent.TurnEnded("end_turn"))
        }
      }
    }
    val session = ThreadSession(id, store, agent, background, claudeConfig = { config })
    session.recordPollMs = 20
    val comments = j3.review.ReviewComments()
    return StopFixture(store, id, ChatViewModel(id, store, session, "Scripted", emptyList(), background, comments).loaded(), comments, session, gate, record)
  }

  private suspend fun StopFixture.started() {
    model.send("go")
    model.await { s -> !s.running && backgroundRunning(s.background, s.followed).size == 1 }
  }

  /** Presses `Stop` for the task until the press is taken: the session lets go of a turn a moment after the thread is idle. */
  /** The keys of the live entries of the tasks [ids]: what Running now's Stop sends. */
  private fun ChatViewModel.keysOf(vararg ids: String): List<String> = state.value.live.entries.filter { it.taskId in ids }.map { it.key }

  private suspend fun StopFixture.pressStop() = withTimeout(10_000) { while (!model.stopBackground(model.keysOf("bii5195wh"))) delay(10) }

  private fun StopFixture.userMessages() = store.transcript(id).filterIsInstance<TranscriptItem.UserMessage>().map { it.text }

  @Test
  fun `Stop in an idle thread sends the stop message as the user's, once, and the state says that the stop is under way`() = withTempHome { home ->
    agentTest { background ->
      val f = stopFixture(background, home)
      f.started()
      // What waits in the box and in the review stays there: the stop message takes nothing with it.
      f.model.saveDraft("my words")
      f.comments.add(f.id, "a.txt", 3, 3, "x", "a comment that waits")
      f.model.await { it.comments.isNotEmpty() }
      f.pressStop()
      // A second press at once sends nothing.
      assertFalse(f.model.stopBackground(f.model.keysOf("bii5195wh")))
      val state = f.model.await { s -> s.stopping.isNotEmpty() && !s.running && s.items.count { it is TranscriptItem.UserMessage } == 2 }
      assertEquals(setOf("bii5195wh"), state.stopping.keys)
      assertEquals(listOf("go", stopLine), f.userMessages())
      assertEquals(emptyList<j3.sessions.QueuedMessage>(), state.queued)
      assertFalse(f.model.stopBackground(f.model.keysOf("bii5195wh")))
      assertEquals(listOf("go", stopLine), f.userMessages())
      assertEquals("my words", f.model.draftNow().second?.text)
      assertEquals(1, f.comments.pending(f.id).size)
      // A task that the thread does not have, and no task, send nothing.
      assertFalse(f.model.stopBackground(f.model.keysOf("zzz")))
      assertFalse(f.model.stopBackground(emptyList()))
    }
  }

  @Test
  fun `Stop for a background subagent sends the message that names the agent, and sends nothing while a turn runs`() = withTempHome { home ->
    agentTest { background ->
      val f = stopFixture(background, home, subagent = true)
      f.started()
      val id = j3.threads.TRIAL_AGENT
      // While a turn runs the press is refused, and nothing waits in the queue.
      f.model.send("slow")
      f.model.await { s -> s.running && s.items.count { it is TranscriptItem.AgentMessage } == 2 }
      assertFalse(f.model.stopBackground(f.model.keysOf(id)))
      assertEquals(emptyList<j3.sessions.QueuedMessage>(), f.model.state.value.queued)
      f.gate.complete(Unit)
      f.model.await { !it.running }
      // In the idle thread the press is taken, and the next message of the user is the stop line.
      withTimeout(10_000) { while (!f.model.stopBackground(f.model.keysOf(id))) delay(10) }
      f.model.await { s -> s.stopping.isNotEmpty() && !s.running && s.items.count { it is TranscriptItem.UserMessage } == 3 }
      assertEquals(listOf("go", "slow", "Stop the background agent $id: Wait and say ok"), f.userMessages())
    }
  }

  @Test
  fun `Stop sends nothing while a turn runs, and nothing while a message waits in the queue`() = withTempHome { home ->
    agentTest { background ->
      val f = stopFixture(background, home)
      f.started()
      f.model.send("slow")
      f.model.await { s -> s.running && s.items.count { it is TranscriptItem.AgentMessage } == 2 }
      assertFalse(f.model.stopBackground(f.model.keysOf("bii5195wh")))
      assertEquals(emptyList<j3.sessions.QueuedMessage>(), f.model.state.value.queued)
      assertEquals(emptyMap<String, Long>(), f.model.state.value.stopping)
      // A message waits, and the turn is stopped: no turn runs, and the message still waits.
      f.model.send("later")
      f.model.await { it.queued.size == 1 }
      f.model.stop()
      val idle = f.model.await { !it.running }
      assertEquals(listOf("later"), idle.queued.map { it.text })
      assertEquals(1, backgroundRunning(idle.background, idle.followed).size)
      assertFalse(f.model.stopBackground(f.model.keysOf("bii5195wh")))
      assertEquals(listOf("later"), f.model.state.value.queued.map { it.text })
      assertEquals(emptyMap<String, Long>(), f.model.state.value.stopping)
      assertEquals(listOf("go", "slow"), f.userMessages())
    }
  }

  @Test
  fun `a task that was stopped is not said to be stopping any more`() = withTempHome { home ->
    agentTest { background ->
      val f = stopFixture(background, home)
      f.started()
      f.pressStop()
      f.model.await { it.stopping.isNotEmpty() }
      val killed = j3.sessions.RECORDED_END.replace("<status>completed", "<status>killed").replace(" (exit code 0)", "")
      java.nio.file.Files.writeString(f.record, killed + "\n", java.nio.file.StandardOpenOption.APPEND)
      val state = f.model.await { s -> s.background.single().state == j3.threads.BackgroundState.STOPPED && s.stopping.isEmpty() }
      assertEquals(emptyList<BackgroundRow>(), backgroundRunning(state.background, state.followed))
      // The notice is written after the item.
      f.model.await { s -> s.items.any { it is TranscriptItem.CommandEnded && it.state == "stopped" } }
    }
  }

  @Test
  fun `Codex on f4dd6c561e25 - a second view of the thread sends no second stop message`() = withTempHome { home ->
    agentTest { background ->
      val f = stopFixture(background, home)
      f.started()
      // The same thread in a second tab: another view on the same session.
      val second = ChatViewModel(f.id, f.store, f.session, "Scripted", emptyList(), background).loaded()
      second.await { s -> backgroundRunning(s.background, s.followed).size == 1 }
      f.pressStop()
      // The turn of the stop message is over, and the task still runs.
      second.await { s -> !s.running && s.items.count { it is TranscriptItem.UserMessage } == 2 }
      delay(100)
      assertFalse(second.stopBackground(second.keysOf("bii5195wh")))
      assertEquals(setOf("bii5195wh"), second.await { it.stopping.isNotEmpty() }.stopping.keys)
      assertEquals(listOf("go", stopLine), f.userMessages())
    }
  }

  @Test
  fun `Codex on e69e6e3d4455 - each view of the thread lets Stop be pressed again when a stop that could not end the task is over`() = withTempHome { home ->
    agentTest { background ->
      val f = stopFixture(background, home)
      f.started()
      val second = ChatViewModel(f.id, f.store, f.session, "Scripted", emptyList(), background).loaded()
      // #79: the steps of the stop are the session's; a command with no kept identity reads Running again after them.
      f.session.liveStop.termMs = 300
      f.session.liveStop.killMs = 200
      f.session.liveStop.lookMs = 50
      f.pressStop()
      second.await { s -> !s.running && s.stopping.isNotEmpty() }
      // Nothing changes in the thread any more. The second view forgets the press by itself, and the task still runs.
      val later = second.await { it.stopping.isEmpty() }
      assertEquals(1, backgroundRunning(later.background, later.followed).size)
      f.model.await { it.stopping.isEmpty() }
      // After the time a press sends the message again.
      withTimeout(10_000) { while (!second.stopBackground(second.keysOf("bii5195wh"))) delay(10) }
      second.await { s -> s.items.count { it is TranscriptItem.UserMessage } == 3 }
      assertEquals(listOf("go", stopLine, stopLine), f.userMessages())
    }
  }

  @Test
  fun `while the agent works in a turn of its own, the chat says that a turn runs, a message waits, and Stop reaches the agent`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val id = store.create("/tmp", "scripted", null, "New thread").id
      val made = java.util.concurrent.CopyOnWriteArrayList<j3.sessions.WakingAgent>()
      val agent = AgentDefinition("scripted", "Scripted") {
        j3.sessions.WakingAgent(false) {
          listOf(
            j3.agents.AgentEvent.ToolCallStarted("p1", "Read", "read"), j3.agents.AgentEvent.ToolCallUpdated("p1", j3.agents.ToolStatus.DONE, null, null, null),
            j3.agents.AgentEvent.MessageChunk("started"), j3.agents.AgentEvent.TurnEnded("end_turn"),
          )
        }.also { made += it }
      }
      val session = ThreadSession(id, store, agent, background, claudeConfig = { java.nio.file.Path.of("/nonexistent-j3-test-config") })
      val model = ChatViewModel(id, store, session, "Scripted", emptyList(), background).loaded()
      model.send("go")
      val idle = model.await { s -> !s.running && s.finishedAt != null && s.items.any { it.key == "t1-m1" } }
      assertTrue(idle.canSend)
      assertEquals(listOf(false), idle.blocks.filterIsInstance<ChatBlock.Activity>().map { it.continued })
      // The agent starts a turn by itself.
      val own = made.single().wake()
      own.send(*j3.sessions.wakeEvents().take(2).toTypedArray())
      val working = model.await { s -> s.running && s.blocks.any { it is ChatBlock.Activity && it.continued && it.running } }
      assertFalse(working.canSend)
      assertNull(working.finishedAt)
      val activities = working.blocks.filterIsInstance<ChatBlock.Activity>()
      assertEquals(listOf(1 to false, 1 to true), activities.map { it.turn to it.continued })
      assertEquals(listOf(false, true), activities.map { it.running })
      assertEquals("activity:t1-o1-tool-wake-1", activities.last().key)
      // A message that is sent now waits behind the own turn.
      model.send("next")
      assertEquals("next", model.await { it.queued.isNotEmpty() }.queued.single().text)
      // Stop reaches the agent, and the turn ends as stopped.
      made.single().onCancel = { own.finish(j3.agents.AgentEvent.TurnEnded("cancelled"), by = "stop") }
      model.stop()
      val stopped = model.await { s -> !s.running && s.finishedAt != null }
      assertEquals(1, made.single().cancels.get())
      assertTrue(stopped.canSend)
      assertEquals(listOf("next"), stopped.queued.map { it.text })
      assertEquals(listOf("go"), made.single().prompts.toList())
      // The thread is unread for a view that is not in front: its turn ended after it was last read.
      val thread = store.get(id)!!
      assertEquals(ThreadState.IDLE, thread.state)
      assertEquals(j3.threads.TurnOutcome.STOPPED, thread.outcome)
      assertTrue(thread.finishedAt!! > thread.readAt, "finished ${thread.finishedAt}, read ${thread.readAt}")
    }
  }

  @Test
  fun `an own turn that ends by itself leaves the chat done and unread`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val id = store.create("/tmp", "scripted", null, "New thread").id
      val made = java.util.concurrent.CopyOnWriteArrayList<j3.sessions.WakingAgent>()
      val session = ThreadSession(id, store, AgentDefinition("scripted", "Scripted") { j3.sessions.WakingAgent().also { made += it } }, background,
                                  claudeConfig = { java.nio.file.Path.of("/nonexistent-j3-test-config") })
      val model = ChatViewModel(id, store, session, "Scripted", emptyList(), background).loaded()
      model.send("go")
      val first = model.await { s -> !s.running && s.finishedAt != null }.finishedAt!!
      store.update(id) { it.copy(readAt = System.currentTimeMillis()) }
      delay(5)
      val own = made.single().wake()
      own.send(*j3.sessions.wakeEvents().toTypedArray())
      model.await { it.running }
      own.finish()
      val done = model.await { s -> !s.running && s.finishedAt != null && s.items.any { it.key == "t1-o1-m1" } }
      assertTrue(done.finishedAt!! >= first)
      assertTrue(done.canSend)
      assertEquals(listOf(false), done.blocks.filterIsInstance<ChatBlock.Activity>().map { it.running })
      val thread = store.get(id)!!
      assertEquals(j3.threads.TurnOutcome.DONE, thread.outcome)
      assertTrue(thread.finishedAt!! > thread.readAt)
    }
  }

  @Test
  fun `issue 74 - Running now, the thread's row and the work log agree that a command of Claude Code runs, and that it ended`() = withTempHome { home ->
    agentTest { background ->
      val store = ThreadStore()
      val id = store.create(home.toString(), "replay", null, "New thread").id
      val session = ThreadSession(id, store, j3.agents.AgentDefinitions.replay, background)
      val model = ChatViewModel(id, store, session, "Replay", emptyList(), background, j3.review.ReviewComments()).loaded()
      model.send("claude-command")
      val command = "npm run build -- --watch"
      val state = model.await { s -> s.running && s.items.any { it is TranscriptItem.ToolCall && it.command == command } }
      val call = state.items.filterIsInstance<TranscriptItem.ToolCall>().single()
      // As the adapter sends it: nothing says that the call is in progress.
      assertEquals(j3.agents.ToolStatus.PENDING, call.status)
      assertEquals(listOf(call.key), foregroundProcesses(state.items).map { it.key })
      assertEquals(j3.ui.ThreadNow.Running(command, call.startedAt), j3.ui.threadNow(store.get(id)!!, state.items))
      val row = workLog(state.items.filterIsInstance<TranscriptItem.ToolCall>(), home.toString(), "", 0, running = true).second.single() as WorkRow.Step
      assertTrue(stepWords(row.line).live)
      session.stop()
      val over = model.await { !it.running }
      assertEquals(emptyList<ForegroundProcess>(), foregroundProcesses(over.items))
      val ended = workLog(over.items.filterIsInstance<TranscriptItem.ToolCall>(), home.toString(), "", 0, running = false).second.single() as WorkRow.Step
      assertFalse(stepWords(ended.line).live)
      assertEquals(null, j3.ui.threadNow(store.get(id)!!, over.items))
    }
  }
}
