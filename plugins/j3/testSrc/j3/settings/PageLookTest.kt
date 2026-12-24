package j3.settings

import j3.agents.AgentDefinition
import j3.agents.AgentState
import j3.agents.agentTest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Which programs a page of the settings looks for (#90, Tasks 5 and 11). */
class PageLookTest {
  private val claude = AgentDefinition("claude", "Claude Code") { error("no connection is made") }
  private val codex = AgentDefinition("codex", "Codex") { error("no connection is made") }

  /** A page that opened with nothing stored; [stored] is what the settings hold by now. */
  private inner class Page(private val scope: CoroutineScope) {
    var stored = emptyList<AgentProgram>()
    val made = ArrayList<AgentStates>()
    val look = PageLook({ stored }, { emptyList() }) { programs, before ->
      AgentStates(scope, { AgentState(true, null, null, "") }, { listOf(claude, codex) },
                  cli = { CliInfo(programOf(programs, it.id) ?: "/bin/${it.id}", "9.9.9", true) }, held = programs)
        .also { if (before != null) it.takeFrom(before, stored) }.also { made += it }
    }
    /** Where the row of [id] finds the program, once it is known. */
    suspend fun shows(id: String): String? = look.own!!.let { states ->
      states.checks.first { it[id] is AgentCheck.Known }
      states.clis.value[id]?.path
    }
  }

  private val edit = listOf(AgentProgram("codex", "/held/codex"))

  @Test
  fun `a page with an edit shows a program of another agent as another window stored it`() = agentTest { scope ->
    val page = Page(scope)
    page.look.with(edit)
    assertEquals("/bin/claude", page.shows("claude"))
    page.stored = listOf(AgentProgram("claude", "/stored/claude"))
    page.look.storedChanged()
    assertEquals("/stored/claude", page.shows("claude"))
    assertEquals("/held/codex", page.shows("codex"))
  }

  @Test
  fun `an edit that another window stored too shows the app's states, until that one is changed again`() = agentTest { scope ->
    val page = Page(scope)
    page.look.with(edit)
    page.stored = edit
    page.look.storedChanged()
    assertNull(page.look.own)
    page.stored = listOf(AgentProgram("codex", "/other/codex"))
    page.look.storedChanged()
    assertEquals("/held/codex", page.shows("codex"))
  }

  @Test
  fun `a page without an edit, or whose edit is over, stays with the app's states`() = agentTest { scope ->
    val page = Page(scope)
    page.stored = listOf(AgentProgram("claude", "/stored/claude"))
    page.look.storedChanged()
    assertTrue(page.made.isEmpty())
    page.look.with(edit)
    assertNotNull(page.look.own)
    page.look.showStored()
    page.stored = emptyList()
    page.look.storedChanged()
    assertNull(page.look.own)
    assertEquals(1, page.made.size)
  }
}
