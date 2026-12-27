package j3.agents

import j3.settings.AgentCheck
import j3.settings.AgentProgram
import j3.settings.AgentStates
import j3.settings.CliInfo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList

/** The one snapshot of what is ready (#90, Task 5). */
class ReadinessTest {
  private fun program(path: String, size: Long = 1) = InstalledProgram("claude", path, path, FileMark(path, size, 0), located = false, script = false)
  private fun there(path: String = "/bin/claude", size: Long = 1) = ProgramFound.There(program(path, size))
  private val answered = AgentState(true, "0.119.2", true, "")
  private val failed = AgentState(true, null, null, "did not answer in time")

  @Test
  fun `the states are asked in their order`() {
    fun state(found: ProgramFound?, version: String? = null, check: AgentState? = null) = Readiness("claude", found, version, "2.1.327", check).state
    assertEquals(ReadyState.NOT_CHECKED, state(null))
    assertEquals(ReadyState.NOT_INSTALLED, state(ProgramFound.Missing, check = answered), "the adapter answered, and that counts for nothing")
    assertEquals(ReadyState.LOCATED_GONE, state(ProgramFound.LocatedGone("/x/claude"), check = answered))
    assertEquals(ReadyState.TOO_OLD, state(there(), "2.1.326", failed), "too old is said before a failed handshake")
    assertEquals(ReadyState.CHECKED, state(there(), "2.1.327", failed))
    assertEquals(ReadyState.CHECKED, state(there(), null, failed), "an unreadable version goes on to the handshake")
    assertEquals(ReadyState.CHECKED, state(there(), "2.1.327"))
    // An agent with no program that j3 knows: Replay, one of the user's.
    assertEquals(ReadyState.CHECKED, state(null, check = AgentState(true, null, null, "")))
  }

  @Test
  fun `what a check said goes with its program, and a stale answer does not replace a newer one`() {
    val book = ReadinessBook()
    val old = book.ticket()
    book.found("claude", there(), "2.1.340", null, updates = true, ticket = old)
    book.checked("claude", answered, old, there())
    assertEquals(answered, book.all.value["claude"]?.check)
    // A start finds the same program: what is known of it stays.
    book.found("claude", there(), "2.1.340", null)
    assertEquals(answered to true, book.all.value["claude"]?.let { it.check to it.updates })
    // Another file: nothing of the old one counts.
    val stale = book.ticket()
    book.found("claude", there(size = 2), "2.1.350", null)
    assertNull(book.all.value["claude"]?.check)
    assertFalse(book.all.value.getValue("claude").updates)
    // An older look that ends now, of the old program.
    book.found("claude", there(), "2.1.340", null, ticket = stale)
    book.checked("claude", failed, stale, there())
    assertEquals("2.1.350" to null, book.all.value["claude"]?.let { it.version to it.check })
    // Its handshake is of the program that is there: that one counts, though it began before the start.
    book.checked("claude", answered, stale, there(size = 2))
    assertEquals(answered, book.all.value["claude"]?.check)
    // An older handshake of the same program does not replace a newer one.
    val newer = book.ticket()
    val last = book.ticket()
    book.checked("claude", failed, last, there(size = 2))
    book.checked("claude", answered, newer, there(size = 2))
    assertEquals(failed, book.all.value["claude"]?.check)
    book.forget("claude")
    assertEquals(emptyMap<String, Readiness>(), book.all.value)
  }

  @Test
  fun `a start that finds the same program does not take away what a check that began before it says of updates`() {
    val book = ReadinessBook()
    val check = book.ticket()
    book.found("claude", there(), "2.1.340", null)
    assertFalse(book.knowsUpdates("claude"))
    book.found("claude", there(), "2.1.340", null, updates = true, ticket = check)
    assertTrue(book.all.value.getValue("claude").updates)
    assertTrue(book.knowsUpdates("claude"))
    // Another file: what the check said is not of this one.
    book.found("claude", there(size = 2), "2.1.350", null)
    assertFalse(book.knowsUpdates("claude"))
    book.found("claude", there(), "2.1.340", null, updates = true, ticket = check)
    assertFalse(book.all.value.getValue("claude").updates)
  }

  private val claude = AgentDefinition("claude", "Claude Code") { error("no connection is made") }
  private val codex = AgentDefinition("codex", "Codex") { error("no connection is made") }

  private fun <T> scoped(body: suspend (CoroutineScope) -> T): T = runBlocking {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    try { withTimeout(20_000) { body(scope) } } finally { scope.cancel() }
  }

  private suspend fun AgentStates.known(id: String) = checks.first { it[id] is AgentCheck.Known }

  @Test
  fun `what the app's look found is in the book`() = scoped { scope ->
    val states = AgentStates(scope, { answered }, { listOf(claude) }, cli = { CliInfo("/bin/claude", "2.1.290", false, updates = true) })
    states.refresh()
    states.known("claude")
    val ready = states.book.all.value.getValue("claude")
    assertEquals(Triple(ReadyState.TOO_OLD, "2.1.290", "2.1.327"), Triple(ready.state, ready.version, ready.minimum))
    assertTrue(ready.updates)
  }

  /** The states of the app, and of pages on them: each look answers with the program that it was given. */
  private class Pages(scope: CoroutineScope, agents: List<AgentDefinition>, private val stored: () -> List<AgentProgram>, wait: suspend (String?) -> Unit = {}) {
    val asked = CopyOnWriteArrayList<Pair<String, String?>>()
    private val make: (List<AgentProgram>?) -> AgentStates = { held ->
      fun path(id: String) = j3.settings.programOf(held ?: stored(), id)
      AgentStates(scope, { asked += it.id to path(it.id); wait(path(it.id)); AgentState(true, null, path(it.id) == "/held/claude", "") }, { agents },
                  cli = { CliInfo(path(it.id) ?: "/bin/${it.id}", "9.9.9", path(it.id) != null) }, held = held)
    }
    val app = make(null)
    fun page(held: List<AgentProgram>): AgentStates = make(held).also { it.takeFrom(app, stored()) }
  }

  @Test
  fun `a page with a program of its own gets its own answer, and nobody else sees it`() = scoped { scope ->
    val pages = Pages(scope, listOf(claude, codex), { emptyList() })
    pages.app.refresh()
    pages.app.known("claude"); pages.app.known("codex")
    val one = pages.page(listOf(AgentProgram("claude", "/held/claude")))
    val two = pages.page(listOf(AgentProgram("claude", "/other/claude")))
    // What the app knows of an agent whose program is the same is there at once; the other one is asked.
    assertEquals(setOf("codex"), one.checks.value.keys)
    one.refresh("claude", handshake = true)
    two.refresh("claude", handshake = true)
    one.known("claude"); two.known("claude")
    // The book hears of an answer a moment after [checks].
    for (page in listOf(one, two)) page.book.all.first { it["claude"]?.check != null }
    assertEquals("/held/claude", one.clis.value["claude"]?.path)
    assertEquals("/other/claude", two.clis.value["claude"]?.path)
    assertEquals(true to false, one.book.all.value["claude"]?.check?.signedIn to two.book.all.value["claude"]?.check?.signedIn)
    assertEquals("/bin/claude", pages.app.clis.value["claude"]?.path)
    assertEquals("/bin/claude", (pages.app.book.all.value["claude"]?.found as ProgramFound.There).program.path)
  }

  @Test
  fun `an answer that comes after Cancel changes nothing`() = scoped { scope ->
    val answer = CompletableDeferred<Unit>()
    val pages = Pages(scope, listOf(claude), { emptyList() }) { if (it == "/held/claude") answer.await() }
    pages.app.refresh()
    // The book hears of an answer a moment after [checks].
    val before = pages.app.book.all.first { it["claude"]?.check != null }
    val page = pages.page(listOf(AgentProgram("claude", "/held/claude")))
    page.refresh("claude", handshake = true)
    while (pages.asked.none { it.second == "/held/claude" }) delay(5)
    page.close()
    answer.complete(Unit)
    delay(200)
    assertEquals(before, pages.app.book.all.value)
    assertTrue(page.checks.value["claude"] !is AgentCheck.Known)
    // A closed page asks nothing more.
    val count = pages.asked.size
    page.refresh(handshake = true)
    delay(100)
    assertEquals(count, pages.asked.size)
  }

  @Test
  fun `a check of the program before does not come back once another one was located`() = scoped { scope ->
    val slow = CompletableDeferred<Unit>()
    var located = "/old/claude"
    val states = AgentStates(scope, { answered }, { listOf(claude) }, cli = {
      val path = located
      if (path == "/old/claude") slow.await()
      CliInfo(path, "2.1.357", true, gone = path == "/new/claude")
    })
    states.refresh()
    delay(50)
    // Apply stores another program, which is gone.
    located = "/new/claude"
    states.book.forget("claude")
    states.refresh(anew = true)
    val seen = CopyOnWriteArrayList<ProgramFound?>()
    val watch = scope.launch { states.book.all.collect { seen += it["claude"]?.found } }
    slow.complete(Unit)
    states.book.all.first { it["claude"]?.state == ReadyState.LOCATED_GONE }
    states.known("claude")
    watch.cancel()
    assertTrue(seen.none { it is ProgramFound.There }, "$seen")
  }

  @Test
  fun `what a handshake said of the sign-in is not said of another file at the same path`() = scoped { scope ->
    var size = 1L
    val states = AgentStates(scope, { answered }, { listOf(claude) }, look = { AgentState(true, null, null, SIGN_IN_NOT_CHECKED) },
                             cli = { CliInfo("/bin/claude", "2.1.357", false, program = program("/bin/claude", size)) })
    states.refresh(handshake = true)
    states.book.all.first { it["claude"]?.check?.signedIn == true }
    states.known("claude")
    states.refresh()
    states.known("claude")
    assertEquals(true, states.book.all.value["claude"]?.check?.signedIn, "the same file")
    size = 2
    states.refresh()
    states.book.all.first { it["claude"]?.check?.signedIn == null && it["claude"]?.check != null }
    states.known("claude")
    assertNull(states.book.all.value["claude"]?.check?.signedIn)
  }
}
