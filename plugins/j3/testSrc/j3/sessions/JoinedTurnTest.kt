package j3.sessions

import j3.agents.AgentConnection
import j3.agents.AgentDefinition
import j3.agents.AgentEvent
import j3.agents.Attachment
import j3.agents.AttachmentKind
import j3.agents.Message
import j3.agents.PromptCapabilities
import j3.agents.SessionInfo
import j3.agents.agentTest
import j3.talk.ThreadFacts
import j3.threads.DurableKind
import j3.threads.DurableMessage
import j3.threads.Scratch
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.threads.scheduleDurableMessage
import j3.ui.chat.startsTurn
import j3.withTempHome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/** The messages that wait for the end of a turn go in one turn together. */
class JoinedTurnTest {
  /** Holds the turn of "first" open until [finish]; every other prompt ends at once. It takes no message into a turn. */
  private class Agent(private val images: Boolean = true) : AgentConnection {
    val prompts = CopyOnWriteArrayList<Message>()
    val finish = CompletableDeferred<Unit>()

    override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit) =
      SessionInfo("s", emptyList(), null, prompt = PromptCapabilities(images = images))

    override fun prompt(text: String): Flow<AgentEvent> = prompt(Message(text))

    override fun prompt(message: Message): Flow<AgentEvent> = flow {
      prompts += message
      emit(AgentEvent.MessageChunk("answer ${prompts.size}"))
      if (prompts.size == 1) finish.await()
      emit(AgentEvent.TurnEnded("end_turn"))
    }

    override suspend fun answerPermission(requestId: String, choiceId: String?) {}
    override suspend fun selectModel(modelId: String) {}
    override suspend fun selectEffort(effortId: String) {}
    override suspend fun selectMode(modeId: String) = true
    override suspend fun cancel() { finish.complete(Unit) }
    override fun close() { finish.complete(Unit) }
  }

  private class Fixture(val agent: Agent, val store: ThreadStore, val id: String, val session: ThreadSession, val turn: Job) {
    val told: MutableList<String> = CopyOnWriteArrayList()

    fun fromThread(text: String, title: String = "Other") {
      val from = ThreadFacts("other", title, "Codex", store.get(id)!!.projectPath, ThreadState.IDLE, null, false)
      assertEquals(true, session.deliverFromThread(from, text, onDropped = { told += "dropped $text" }, onHeld = { told += "held $text" }, onAccepted = { told += "accepted $text" }))
    }

    fun fromUser(text: String, vararg files: Attachment) = session.queue(Message(text, files.toList()))

    suspend fun finish() {
      agent.finish.complete(Unit)
      turn.join()
      withTimeout(10_000) { while (session.busy || store.get(id)!!.state != ThreadState.IDLE) delay(10) }
    }

    fun prompts() = agent.prompts.drop(1).map { it.text }
    fun rows() = store.transcript(id).filter { it is TranscriptItem.UserMessage || it is TranscriptItem.FromThread }.drop(1)
    fun turns() = store.transcript(id).count(::startsTurn)
  }

  private fun words(item: TranscriptItem) = when (item) {
    is TranscriptItem.UserMessage -> item.text
    is TranscriptItem.FromThread -> item.text
    else -> error("no message")
  }

  private suspend fun CoroutineScope.running(background: CoroutineScope, agent: Agent = Agent()): Fixture {
    val store = ThreadStore()
    val id = store.create(Scratch.newFolder(id = UUID.randomUUID().toString()).toString(), "joins", null, "Joined").id
    val session = ThreadSession(id, store, AgentDefinition("joins", "Joiner") { agent }, background)
    val turn = launch { session.send("first") }
    withTimeout(10_000) { while (agent.prompts.isEmpty()) delay(10) }
    return Fixture(agent, store, id, session, turn)
  }

  private fun picture(name: String): Attachment {
    val file = Files.createTempFile("j3-joined", ".png")
    Files.write(file, byteArrayOf(1, 2, 3))
    return Attachment(file.toString(), name, AttachmentKind.IMAGE, "image/png")
  }

  @Test
  fun `what waits goes in one turn, the words of threads in their frames and the user's last`() = withTempHome {
    agentTest { background ->
      val f = running(background)
      f.fromThread("one from a thread")
      f.fromThread("two from a thread")
      f.fromUser("mine")
      f.fromUser("mine too")
      f.finish()
      val prompt = f.prompts().single()
      assertEquals(2, Regex("\\[j3: a message from another agent's thread").findAll(prompt).count())
      assertTrue(prompt.indexOf("> one from a thread") in 0 until prompt.indexOf("> two from a thread"), prompt)
      assertTrue(prompt.endsWith("[j3: end of that message]\n\nmine\n\nmine too"), prompt)
      assertEquals(listOf("accepted one from a thread", "accepted two from a thread"), f.told.toList())
    }
  }

  @Test
  fun `a joined turn is one turn of the conversation, with a row for each message`() = withTempHome {
    agentTest { background ->
      val f = running(background)
      f.fromThread("from a thread")
      f.fromUser("mine")
      f.finish()
      assertEquals(2, f.turns())
      assertEquals(listOf("t2-u" to "from a thread", "t2-j1" to "mine"), f.rows().map { it.key to words(it) })
      val mine = f.rows().last() as TranscriptItem.UserMessage
      assertTrue(mine.joined)
      f.session.send("next")
      assertEquals("t3-u", f.rows().last().key)
    }
  }

  @Test
  fun `a turn ends at the user's words, and what a thread wrote after them goes with the next`() = withTempHome {
    agentTest { background ->
      val f = running(background)
      f.fromUser("mine")
      f.fromThread("after it")
      f.fromUser("mine again")
      f.finish()
      assertEquals(2, f.prompts().size)
      assertEquals("mine", f.prompts()[0])
      assertTrue(f.prompts()[1].endsWith("\n\nmine again") && "> after it" in f.prompts()[1])
    }
  }

  @Test
  fun `a command goes alone`() = withTempHome {
    agentTest { background ->
      val f = running(background)
      f.fromUser("one")
      f.fromUser("/compact")
      f.fromUser("two")
      f.fromUser("three")
      f.finish()
      assertEquals(listOf("one", "/compact", "two\n\nthree"), f.prompts())
    }
  }

  @Test
  fun `what the user pressed in a card of j3 goes alone, and the end of a wait does not`() = withTempHome {
    agentTest { background ->
      for (kind in listOf(DurableKind.USER_PRESSED, DurableKind.AUTO_CONTINUATION)) {
        val f = running(background, Agent())
        f.store.update(f.id) { scheduleDurableMessage(it, DurableMessage("d-$kind", "It is over.", kind)).thread }
        assertTrue(f.session.drainDurableMessages())
        f.fromUser("mine")
        f.finish()
        assertEquals(if (kind == DurableKind.USER_PRESSED) 2 else 1, f.prompts().size, "$kind")
        assertTrue(f.prompts().first().contains("It is over."))
        assertEquals(j3.threads.DurableState.HANDED_OVER, f.store.get(f.id)!!.durableMessages.single().state)
      }
    }
  }

  @Test
  fun `of two messages the good one goes when the other is out of date`() = withTempHome {
    agentTest { background ->
      val f = running(background)
      f.store.update(f.id) { scheduleDurableMessage(it, DurableMessage("d", "It is over.", DurableKind.AUTO_CONTINUATION)).thread }
      assertTrue(f.session.drainDurableMessages())
      f.fromUser("mine")
      f.session.betweenTurns = { f.store.update(f.id) { it.copy(durableMessages = emptyList()) } }
      f.finish()
      assertEquals(listOf("mine"), f.prompts())
    }
  }

  @Test
  fun `ten messages go at most, and the rest with the next turn`() = withTempHome {
    agentTest { background ->
      val f = running(background)
      for (n in 1..12) f.fromUser("m$n")
      f.finish()
      assertEquals(listOf((1..10).joinToString("\n\n") { "m$it" }, "m11\n\nm12"), f.prompts())
    }
  }

  @Test
  fun `sixty thousand characters go at most, and a longer one alone`() = withTempHome {
    agentTest { background ->
      val f = running(background)
      f.fromUser("a".repeat(40_000))
      f.fromUser("b".repeat(30_000))
      f.fromUser("c".repeat(70_000))
      f.fromUser("d")
      f.finish()
      assertEquals(listOf(40_000, 30_000, 70_000, 1), f.prompts().map { it.length })
    }
  }

  @Test
  fun `ten pictures go at most`() = withTempHome {
    agentTest { background ->
      val f = running(background)
      f.fromUser("six", *Array(6) { picture("a$it.png") })
      f.fromUser("five", *Array(5) { picture("b$it.png") })
      f.fromUser("none")
      f.finish()
      assertEquals(listOf(6, 5), f.agent.prompts.drop(1).map { it.attachments.size })
      assertEquals(listOf("six", "five\n\nnone"), f.prompts())
    }
  }

  @Test
  fun `a file that is gone holds only its own message`() = withTempHome {
    agentTest { background ->
      val f = running(background)
      val gone = picture("gone.png")
      f.fromThread("from a thread")
      f.fromUser("bad", gone)
      f.fromUser("good")
      Files.delete(Path.of(gone.path))
      f.finish()
      assertTrue(f.prompts().single().endsWith("\n\ngood"))
      assertFalse("bad" in f.prompts().single())
      assertEquals(listOf("bad"), f.session.queued.value.map { it.text })
      assertEquals(listOf("from a thread", "good"), f.rows().map(::words))
      assertEquals(1, f.store.transcript(f.id).count { it is TranscriptItem.Notice && it.text.startsWith("Not sent: gone.png") })
    }
  }

  @Test
  fun `a picture that the agent does not take holds only its own message`() = withTempHome {
    agentTest { background ->
      val f = running(background, Agent(images = false))
      f.fromUser("look", picture("a.png"))
      f.fromUser("and this")
      f.finish()
      assertEquals(listOf("and this"), f.prompts())
      assertEquals(listOf("look"), f.session.queued.value.map { it.text })
      assertEquals(listOf("t2-u" to "and this"), f.rows().map { it.key to words(it) })
      assertEquals(2, f.turns())
    }
  }

  @Test
  fun `after a Stop everything waits, and goes together when the user goes on`() = withTempHome {
    agentTest { background ->
      val f = running(background)
      f.fromThread("one")
      f.fromUser("two")
      f.session.stop()
      f.finish()
      assertEquals(emptyList<String>(), f.prompts())
      assertEquals(2, f.session.queued.value.size)
      f.session.send("go on")
      withTimeout(10_000) { while (f.prompts().size < 2) delay(10) }
      assertEquals("go on", f.prompts()[0])
      assertTrue("> one" in f.prompts()[1] && f.prompts()[1].endsWith("\n\ntwo"))
    }
  }

  @Test
  fun `a turn whose agent changed takes the whole batch back in its order`() = withTempHome {
    agentTest { background ->
      val f = running(background)
      f.fromThread("one")
      f.fromUser("two")
      f.fromUser("three")
      var reservation: Long? = null
      f.session.sentToAgent = { reservation = f.session.beginSwitch() }
      f.finish()
      checkNotNull(reservation)
      assertEquals(emptyList<String>(), f.prompts())
      assertEquals(listOf("one", "two", "three"), f.session.queued.value.map { it.text })
      assertEquals(emptyList<TranscriptItem>(), f.rows())
      assertEquals(listOf("held one"), f.told.toList())
      f.session.endSwitch(reservation!!, changed = false)
    }
  }

  @Test
  fun `going back takes the whole joined turn and gives all words of the user back`() = withTempHome {
    agentTest { background ->
      val f = running(background)
      f.fromThread("from a thread")
      f.fromUser("mine")
      f.fromUser("mine too")
      f.finish()
      assertEquals("mine\n\nmine too", f.session.rewind("t2-j2", restoreFiles = false))
      assertEquals(listOf("first"), j3.threads.visibleItems(f.store.transcript(f.id)).filterIsInstance<TranscriptItem.UserMessage>().map { it.text })
      assertFalse(j3.threads.visibleItems(f.store.transcript(f.id)).any { it is TranscriptItem.FromThread })
    }
  }
}
