package j3.sessions

import j3.agents.AgentEvent
import j3.agents.agentTest
import j3.talk.TalkLink
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import kotlinx.coroutines.CoroutineScope
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** No secret that j3 knows goes with a conversation that is handed to a new agent session. Every token here is made up. */
class HandoverSecretsTest {
  private val token = "ghp_0123456789abcdefghijABCDEFGHIJ"
  private val given = HashMap<String, List<String>>()
  private val talk = object : TalkLink {
    override fun secretsOf(threadId: String): Collection<String> = given[threadId].orEmpty()
  }

  private class Fixture(val store: ThreadStore, val id: String, val session: ThreadSession, val agents: SwitchAgents) {
    fun users() = store.transcript(id).filterIsInstance<TranscriptItem.UserMessage>()
  }

  private fun fixture(scope: CoroutineScope, answer: String = "done"): Fixture {
    val store = ThreadStore()
    val agents = SwitchAgents()
    agents.next.answer = { listOf(AgentEvent.MessageChunk(answer), AgentEvent.TurnEnded("end_turn")) }
    val id = store.create("/tmp", agents.claude.id, null, "New thread").id
    return Fixture(store, id, ThreadSession(id, store, agents.claude, scope, talk = talk), agents)
  }

  @Test
  fun `after a rewind a token in a message goes out as a sign, and the thread keeps what the user wrote`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope, answer = "I used API_KEY=abc123 once.\nThe authorization check passes.")
      f.session.send("push with $token now")
      f.session.send("second")
      f.session.rewind(f.users().last().key, restoreFiles = false)
      f.session.send("go on")
      val sent = f.agents.claimed.last().second
      assertTrue("> User: push with … now\n\n> Agent: I used API_KEY=… once.\n> The authorization check passes.\n" in sent, sent)
      assertFalse(token in sent || "abc123" in sent)
      assertEquals("push with $token now", f.users().first().text)
      // The user's new message is the user's: it goes as it was typed.
      assertTrue(sent.endsWith("\n\ngo on"))
    }
  }

  @Test
  fun `the result of a command the user ran is masked`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope)
      f.session.send(j3.threads.runResultMessage("env", "/tmp", 0, "HOME=/me\nNPM_TOKEN=abc123\nPATH=/bin"))
      f.session.send("second")
      f.session.rewind(f.users().last().key, restoreFiles = false)
      f.session.send("go on")
      val sent = f.agents.claimed.last().second
      assertTrue("HOME=/me" in sent && "NPM_TOKEN=…" in sent && "PATH=/bin" in sent && "abc123" !in sent, sent)
    }
  }

  @Test
  fun `Continue in new thread masks both sides, the title and the branch, and the tool secrets of both threads`() = withTempHome { home ->
    agentTest { scope ->
      val f = fixture(scope)
      val (own, others) = "own-secret-0123456789" to "other-secret-0123456789"
      val source = f.store.create("/tmp", f.agents.claude.id, null, "Push with $token").id
      f.store.append(source, TranscriptItem.UserMessage("t1-u", "use $token and $own"))
      f.store.append(source, TranscriptItem.AgentMessage("t1-m0", "my env has $others and password=abc123 in it"))
      f.store.update(source) { it.copy(branch = "j3/$token") }
      f.store.update(f.id) { it.copy(continues = source, continuesTitle = "Push", worktreePath = home.toString(), baseBranch = "j3/$token") }
      given[f.id] = listOf(own)
      given[source] = listOf(others)
      f.session.send("go on")
      val sent = f.agents.claimed.single().second
      assertTrue("another j3 thread, “Push with …”" in sent && "on the branch j3/…, which" in sent, sent)
      assertTrue("> User: use … and …\n\n> Agent: my env has … and password=… in it\n" in sent, sent)
      assertFalse(token in sent || own in sent || others in sent || "abc123" in sent)
    }
  }

  @Test
  fun `a title that was cut inside a secret of j3's tools hands over no part of it`() = withTempHome {
    agentTest { scope ->
      val f = fixture(scope)
      val secret = "0a1b2c3d4e5f60718293a4b5c6d7e8f9"
      val source = f.store.create("/tmp", f.agents.claude.id, null, ("x".repeat(44) + " " + secret).take(60)).id
      f.store.append(source, TranscriptItem.UserMessage("t1-u", "go"))
      f.store.update(f.id) { it.copy(continues = source) }
      given[source] = listOf(secret)
      f.session.send("go on")
      val sent = f.agents.claimed.single().second
      assertTrue("“${"x".repeat(44)} …”" in sent, sent)
      assertFalse("0a1b2c3d" in sent)
    }
  }
}
