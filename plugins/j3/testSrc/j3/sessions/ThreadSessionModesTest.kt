package j3.sessions

import j3.agents.AgentDefinitions
import j3.agents.agentTest
import j3.permissions.PermissionMode
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList

class ThreadSessionModesTest {
  private class Fixture(val store: ThreadStore, val id: String, val session: ThreadSession) {
    fun permissions() = store.transcript(id).filterIsInstance<TranscriptItem.Permission>()
    fun lastMessage() = (store.transcript(id).last { it is TranscriptItem.AgentMessage } as TranscriptItem.AgentMessage).text
    suspend fun awaitOpenPermission(): TranscriptItem.Permission =
      withTimeout(10_000) { var p: TranscriptItem.Permission?; do { p = permissions().firstOrNull { !it.resolved }; if (p == null) delay(20) } while (p == null); p }
  }

  private fun fixture(background: CoroutineScope, mode: PermissionMode? = null): Fixture {
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "New thread").id
    if (mode != null) store.update(id) { it.copy(permissionMode = mode) }
    return Fixture(store, id, ThreadSession(id, store, AgentDefinitions.replay, background))
  }

  /** Records every state the thread passes through. */
  private fun states(background: CoroutineScope, f: Fixture): MutableList<ThreadState> {
    val states = CopyOnWriteArrayList<ThreadState>()
    // In the background scope: a collector started in the test's own scope would keep the test from ever finishing.
    background.launch { f.store.revision.collect { f.store.get(f.id)?.state?.let { s -> if (states.lastOrNull() != s) states += s } } }
    return states
  }

  @Test
  fun `a new thread is supervised and asks`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      assertEquals(PermissionMode.SUPERVISED, f.store.get(f.id)!!.permissionMode)
      val turn = launch { f.session.send("showcase") }
      val open = f.awaitOpenPermission()
      assertFalse(open.automatic)
      assertEquals(ThreadState.WAITING, f.store.get(f.id)!!.state)
      f.session.answer(open.key, "allow")
      turn.join()
      assertEquals(listOf(false), f.permissions().map { it.automatic })
    }
  }

  @Test
  fun `auto accept edits answers an inside edit by itself and still asks for the command`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, PermissionMode.AUTO_ACCEPT_EDITS)
      val turn = launch { f.session.send("two-asks") }
      val open = f.awaitOpenPermission()
      assertEquals("Run `make test`?", open.title)
      val first = f.permissions().first()
      assertEquals("Edit `src/notes.txt`?", first.title)
      assertTrue(first.resolved)
      assertTrue(first.automatic)
      assertEquals("allow", first.chosenId)
      f.session.answer(open.key, "allow")
      turn.join()
      assertEquals(listOf(true, false), f.permissions().map { it.automatic })
      assertEquals("Both done.", f.lastMessage())
    }
  }

  @Test
  fun `auto accept edits asks for an edit outside the folder`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, PermissionMode.AUTO_ACCEPT_EDITS)
      val turn = launch { f.session.send("edit-outside") }
      val open = f.awaitOpenPermission()
      assertEquals("Edit `/tmp/j3-outside.txt`?", open.title)
      f.session.answer(open.key, "reject")
      turn.join()
      assertEquals("Left it alone.", f.lastMessage())
    }
  }

  @Test
  fun `full access answers everything by itself and never waits`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, PermissionMode.FULL_ACCESS)
      val states = states(background, f)
      f.session.send("two-asks")
      delay(100)
      assertEquals(listOf(true, true), f.permissions().map { it.automatic })
      assertEquals(listOf(true, true), f.permissions().map { it.resolved })
      assertEquals("Both done.", f.lastMessage())
      assertFalse(ThreadState.WAITING in states, "states were $states")
      assertEquals(ThreadState.IDLE, f.store.get(f.id)!!.state)
    }
  }

  @Test
  fun `the agent is put in its own matching mode`() = withTempHome {
    agentTest { background ->
      val supervised = fixture(background, PermissionMode.SUPERVISED)
      supervised.session.send("mode")
      assertEquals("ask", supervised.lastMessage())
      val auto = fixture(background, PermissionMode.AUTO)
      auto.session.send("mode")
      assertEquals("auto", auto.lastMessage())
    }
  }

  @Test
  fun `a mode the agent has no equivalent for leaves the agent's mode alone`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, PermissionMode.FULL_ACCESS)
      f.session.send("mode")
      assertEquals("auto", f.lastMessage())
    }
  }

  @Test
  fun `changing the mode is remembered and reaches a running agent`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, PermissionMode.AUTO)
      f.session.send("mode")
      assertEquals("auto", f.lastMessage())
      f.session.selectPermissionMode(PermissionMode.SUPERVISED)
      assertEquals(PermissionMode.SUPERVISED, f.store.get(f.id)!!.permissionMode)
      f.session.send("mode")
      assertEquals("ask", f.lastMessage())
    }
  }

  @Test
  fun `switching to full access answers a request that is already open`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val turn = launch { f.session.send("showcase") }
      val open = f.awaitOpenPermission()
      f.session.selectPermissionMode(PermissionMode.FULL_ACCESS)
      turn.join()
      val permission = f.permissions().single()
      assertEquals(open.key, permission.key)
      assertTrue(permission.resolved)
      assertTrue(permission.automatic)
      assertEquals("allow", permission.chosenId)
      assertEquals("Done. **hello.txt** now says hello.", f.lastMessage())
      assertEquals(ThreadState.IDLE, f.store.get(f.id)!!.state)
    }
  }

  @Test
  fun `switching to supervised leaves answered requests as they are`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, PermissionMode.FULL_ACCESS)
      f.session.send("two-asks")
      val before = f.permissions()
      f.session.selectPermissionMode(PermissionMode.SUPERVISED)
      assertEquals(before, f.permissions())
    }
  }

  @Test
  fun `agents offer auto only when they have a mode for it`() {
    assertEquals(PermissionMode.entries, AgentDefinitions.replay.modes)
    assertEquals(PermissionMode.entries, AgentDefinitions.claude.modes)
    val plain = j3.agents.AgentDefinition("plain", "Plain") { error("not used") }
    assertEquals(listOf(PermissionMode.SUPERVISED, PermissionMode.AUTO_ACCEPT_EDITS, PermissionMode.FULL_ACCESS), plain.modes)
  }
}
