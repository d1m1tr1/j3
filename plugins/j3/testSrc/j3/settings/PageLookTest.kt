package j3.settings

import j3.agents.AgentDefinition
import j3.agents.AgentState
import j3.agents.agentTest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Which programs a page of the settings holds and looks for while another window stores some (#90, Tasks 5 and 11). */
class PageLookTest {
  private val claude = AgentDefinition("claude", "Claude Code") { error("no connection is made") }
  private val codex = AgentDefinition("codex", "Codex") { error("no connection is made") }

  /** A page that opened with nothing stored; [stored] is what the settings hold by now. */
  private inner class Page(private val scope: CoroutineScope) {
    var stored = emptyList<AgentProgram>()
    val made = ArrayList<AgentStates>()
    val model = PageModel({ stored }) { held -> stored = held }
    val look = PageLook({ stored }, { model.shown }) { programs, before ->
      AgentStates(scope, { AgentState(true, null, null, "") }, { listOf(claude, codex) },
                  cli = { CliInfo(programOf(programs, it.id) ?: "/bin/${it.id}", "9.9.9", true) }, held = programs)
        .also { if (before != null) it.takeFrom(before, stored) }.also { made += it }
    }
    /** The user locates [path] on the page. */
    fun edits(id: String, path: String?) {
      model.edited = withProgramOf(model.edited, id, path)
      look.with(model.edited)
    }
    /** Another window stores [programs]. */
    fun stores(programs: List<AgentProgram>) {
      stored = programs
      model.rebase(::editedPrograms)
      look.with(model.edited)
    }
    /** Where the row of [id] finds the program, once it is known. */
    suspend fun shows(id: String): String? = look.own!!.let { states ->
      states.checks.first { it[id] is AgentCheck.Known }
      states.clis.value[id]?.path
    }
  }

  @Test
  fun `a page with an edit shows and holds a program of another agent as another window stored it`() = agentTest { scope ->
    val page = Page(scope)
    page.edits("codex", "/held/codex")
    assertEquals("/bin/claude", page.shows("claude"))
    page.stores(listOf(AgentProgram("claude", "/stored/claude")))
    assertEquals("/stored/claude" to "/held/codex", page.shows("claude") to page.shows("codex"))
    // What Configure shows is what the row shows, and a change back to the program of before is an edit.
    assertEquals("/stored/claude", programOf(page.model.edited, "claude"))
    page.edits("claude", null)
    assertEquals("/bin/claude", page.shows("claude"))
    assertEquals(listOf(AgentProgram("codex", "/held/codex")), editedPrograms(page.stored, page.model.shown, page.model.edited))
  }

  @Test
  fun `an edit of the page stays over what another window stores for the same agent`() = agentTest { scope ->
    val page = Page(scope)
    page.edits("codex", "/held/codex")
    page.stores(listOf(AgentProgram("codex", "/other/codex")))
    assertEquals("/held/codex", page.shows("codex"))
    assertTrue(page.model.isModified)
    // Another window stores the same: nothing is left to apply, and the app's states are shown.
    page.stores(listOf(AgentProgram("codex", "/held/codex")))
    assertFalse(page.model.isModified)
    assertNull(page.look.own)
  }

  @Test
  fun `a page without an edit stays with the app's states, and holds what is stored`() = agentTest { scope ->
    val page = Page(scope)
    page.stores(listOf(AgentProgram("claude", "/stored/claude")))
    assertTrue(page.made.isEmpty())
    assertFalse(page.model.isModified)
    assertEquals("/stored/claude", programOf(page.model.edited, "claude"))
    page.edits("codex", "/held/codex")
    assertNotNull(page.look.own)
    page.look.showStored()
    assertNull(page.look.own)
  }

  @Test
  fun `what Apply changed is looked at anew by the open pages too`(@org.junit.jupiter.api.io.TempDir dir: java.nio.file.Path) = agentTest { scope ->
    // Nothing is installed for this test: no program is started.
    j3.agents.AgentPrograms.forTest = j3.agents.AgentProgramFinder({ mapOf("PATH" to "$dir") }, home = "$dir")
    try {
      val service = AgentStatesService(scope).also { it.stored = { emptyList() } }
      val page = service.forPage(listOf(AgentProgram("codex", "$dir/codex")))
      assertTrue(page.checks.value.isEmpty())
      service.programsChanged(emptyList())
      assertTrue("claude" in page.checks.value, "${page.checks.value.keys}")
      page.close()
    }
    finally { j3.agents.AgentPrograms.forTest = null }
  }

  @Test
  fun `an Apply of another window leaves a page the sign-in that it checked`(@org.junit.jupiter.api.io.TempDir dir: java.nio.file.Path) = agentTest { scope ->
    j3.agents.fakeCli(dir, "claude", "2.1.357")
    val finder = j3.agents.AgentProgramFinder({ mapOf("PATH" to "$dir") }, home = "$dir")
    j3.agents.AgentPrograms.forTest = finder
    try {
      // A press of Check Again found out that Claude Code is signed in.
      val asked = AgentStates(scope, { AgentState(true, null, true, "") }, cli = { finder.cli(it.id, null) })
      asked.refresh("claude", handshake = true)
      asked.checks.first { it["claude"] is AgentCheck.Known }
      val service = AgentStatesService(scope).also { it.stored = { emptyList() } }
      val page = service.forPage(listOf(AgentProgram("codex", "$dir/codex")), from = asked)
      fun signedIn() = (page.checks.value["claude"] as? AgentCheck.Known)?.state?.signedIn
      assertEquals(true, signedIn())
      service.programsChanged(emptyList())
      page.checks.first { it["claude"] is AgentCheck.Known }
      assertEquals(true, signedIn())
      page.close()
    }
    finally { j3.agents.AgentPrograms.forTest = null }
  }

  @Test
  fun `an Apply for one agent takes no other agent its checked sign-in, in the app's states either`(@org.junit.jupiter.api.io.TempDir dir: java.nio.file.Path) = agentTest { scope ->
    j3.agents.fakeCli(dir, "claude", "2.1.357")
    j3.agents.fakeCli(dir, "codex", "0.179.0")
    val finder = j3.agents.AgentProgramFinder({ mapOf("PATH" to "$dir") }, home = "$dir")
    j3.agents.AgentPrograms.forTest = finder
    try {
      val service = AgentStatesService(scope).also { it.stored = { emptyList() } }
      val asked = AgentStates(scope, { AgentState(true, null, true, "") }, cli = { finder.cli(it.id, null) })
      for (id in listOf("claude", "codex")) {
        asked.refresh(id, handshake = true)
        asked.checks.first { it[id] is AgentCheck.Known }
      }
      service.states.takeFrom(asked, emptyList())
      suspend fun signedIn(id: String) = (service.states.checks.first { it[id] is AgentCheck.Known }.getValue(id) as AgentCheck.Known).state.signedIn
      assertEquals(true to true, signedIn("claude") to signedIn("codex"))
      service.programsChanged(listOf("codex"))
      assertEquals(true to null, signedIn("claude") to signedIn("codex"))
    }
    finally { j3.agents.AgentPrograms.forTest = null }
  }
}
