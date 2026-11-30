package j3.actions

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Things only one thread may hold: the resources a project declares in `j3.json`. */
class ResourcesTest {
  @Test
  fun `a thread gets all it wants or nothing, and what it holds already is its own`() {
    assertEquals(Grant.Granted(mapOf("dev-app" to "a")), grant(emptyMap(), listOf("dev-app"), "a"))
    assertEquals(Grant.Waits("dev-app", "a"), grant(mapOf("dev-app" to "a"), listOf("dev-app"), "b"))
    // All or nothing: the free one is not taken while the other is held.
    assertEquals(Grant.Waits("dev-app", "a"), grant(mapOf("dev-app" to "a"), listOf("port-5173", "dev-app"), "b"))
    assertEquals(Grant.Granted(mapOf("dev-app" to "a", "port-5173" to "a")), grant(mapOf("dev-app" to "a"), listOf("dev-app", "port-5173"), "a"))
    assertEquals(Grant.Granted(mapOf("x" to "a")), grant(mapOf("x" to "a"), emptyList(), "b"))
    assertEquals(Grant.Granted(mapOf("x" to "b")), grant(emptyMap(), listOf("x", "x"), "b"))
  }

  @Test
  fun `the file declares the resources, a command names what it needs, and a name nobody declared stops that command alone`() {
    val actions = ProjectActions.parse("""{"resources": {"dev-app": {"exclusive": true}, "port-5173": {"exclusive": true}},
      "scripts": [{"name": "dev", "command": "tools/dev-app.sh", "needs": ["dev-app"]}, {"name": "test", "command": "make test"},
                  {"name": "odd", "command": "make odd", "needs": ["dev-app", "nobody"]}]}""")
    assertNull(actions.problem)
    assertEquals(listOf("dev-app", "port-5173"), actions.resources)
    assertEquals(listOf(listOf("dev-app"), emptyList(), listOf("dev-app", "nobody")), actions.scripts.map { it.needs })
    assertEquals(listOf(null, null, "odd needs \"nobody\", which \"resources\" does not declare. The command does not run."), actions.scripts.map { needsProblem(it, actions.resources) })
    // A name is letters, digits, `_`, `.` and `-`, 64 at most. Anything else is a file that is not read.
    for (bad in listOf("""{"resources": {"dev app": {"exclusive": true}}}""", """{"resources": {"${"x".repeat(65)}": {}}}""", """{"resources": ["dev-app"]}""",
                       """{"resources": {"a": {"exclusive": false}}}""", """{"resources": {"a": {"exclusive": []}}}""", """{"resources": {"a": {"exclusive": "true"}}}""", """{"scripts": [{"name": "a", "command": "b", "needs": "dev-app"}]}""",
                       """{"scripts": [{"name": "a", "command": "b", "needs": ["dev app"]}]}""")) {
      val broken = ProjectActions.parse(bad)
      assertTrue(broken.problem != null && broken.scripts.isEmpty(), bad)
    }
    assertTrue(resourceName("port-5173") && resourceName("a_b.c") && !resourceName("") && !resourceName("a/b") && !resourceName("a b"))
  }

  @Test
  fun `the dialog writes what a command needs, and declares a name that is new`() {
    val was = """{"resources": {"dev-app": {"exclusive": true}}, "scripts": [{"name": "dev", "command": "tools/dev-app.sh", "needs": ["dev-app"]}, {"name": "test", "command": "make test"}]}"""
    val rows = listOf(CommandRow("dev", "tools/dev-app.sh", was = "dev", needs = emptyList()), CommandRow("test", "make test", was = "test", needs = listOf("dev-app", "port-5173")))
    val text = (withScripts(was, rows) as AddScript.Ok).text
    val read = ProjectActions.parse(text)
    assertNull(read.problem)
    assertEquals(listOf("dev-app", "port-5173"), read.resources)
    assertEquals(listOf(emptyList(), listOf("dev-app", "port-5173")), read.scripts.map { it.needs })
    assertFalse("\"needs\": []" in text)
    assertEquals(AddScript.Refused("\"dev app\" is no name of a resource: letters, digits, _ . and -, 64 at most."), withScripts(was, listOf(CommandRow("dev", "x", needs = listOf("dev app")))))
    // A file with no resources and no needs gets no `resources` key.
    assertFalse("resources" in (withScripts(null, listOf(CommandRow("a", "b"))) as AddScript.Ok).text)
  }

  @Test
  fun `one thread holds a resource, the next waits and is served in the order of asking when it is free`() {
    var now = 0L
    val holders = ResourceHolders { now }
    val started = ArrayList<String>()
    val stopped = ArrayList<String>()
    fun ask(thread: String, command: String, vararg wanted: String) = holders.ask("/p", thread, command, wanted.toList(), start = { started += "$thread:$command" }, stop = { stopped += "$thread:$command" })
    assertEquals(Asked.Started, ask("a", "dev", "dev-app"))
    now = 60_000
    assertEquals(Asked.Waiting("dev-app", "a"), ask("b", "dev", "dev-app"))
    assertEquals(Asked.Waiting("dev-app", "a"), ask("c", "dev", "dev-app", "port"))
    // Free and wanted by nobody before it: taken at once, though others wait for something else.
    assertEquals(Asked.Started, ask("d", "db", "database"))
    // The same command asked again while it waits or runs is one.
    assertEquals(Asked.Waiting("dev-app", "a"), ask("b", "dev", "dev-app"))
    assertEquals(Asked.Started, ask("a", "dev", "dev-app"))
    assertEquals(listOf("a:dev", "d:db"), started)
    now = 180_000
    assertEquals(ThreadResources(holds = listOf(HoldRow("dev-app", "dev", 180_000, "/p")), waits = emptyList(), asked = emptyList()), holders.view("a"))
    assertEquals(listOf(WaitRow("dev-app", "a", "dev", 180_000, "dev", "/p")), holders.view("b").waits)
    // Another project is another set of names.
    assertEquals(Asked.Started, holders.ask("/q", "z", "dev", listOf("dev-app"), {}, {}))
    // `Ask it to release` is said in the holder, and nothing is stopped by it.
    holders.askRelease("/p", "b", "dev")
    assertEquals(listOf(AskedRow("dev-app", "b", "dev", 180_000, "/p")), holders.view("a").asked)
    assertEquals(emptyList<String>(), stopped)
    holders.notNow("/p", "a", "dev-app")
    assertEquals(emptyList<AskedRow>(), holders.view("a").asked)
    // `Stop dev` is the holder's own press: its command is stopped by who started it, and the end of the command frees the name.
    holders.askRelease("/p", "b", "dev")
    holders.stop("/p", "a", "dev")
    assertEquals(listOf("a:dev"), stopped)
    assertEquals(listOf("a:dev", "d:db"), started)
    holders.ended("/p", "a", "dev")
    // b asked before c: b is served. c waits for b now.
    assertEquals(listOf("a:dev", "d:db", "b:dev"), started)
    assertEquals(listOf(WaitRow("dev-app", "b", "dev", 0, "dev", "/p")), holders.view("c").waits.map { it.copy(sinceMs = 0) })
    assertEquals(emptyList<AskedRow>(), holders.view("b").asked)
    // `Cancel` of a waiter, and a thread that settles or is deleted: gone, with what they held.
    holders.cancel("/p", "c", "dev")
    assertEquals(emptyList<WaitRow>(), holders.view("c").waits)
    assertEquals(Asked.Waiting("dev-app", "b"), ask("c", "dev", "dev-app"))
    holders.retainThreads { it != "b" }
    // The command of b is stopped, and its name is free when its process is gone.
    assertEquals(listOf("a:dev", "b:dev"), stopped)
    assertEquals(listOf("a:dev", "d:db", "b:dev"), started)
    holders.ended("/p", "b", "dev")
    assertEquals(listOf("a:dev", "d:db", "b:dev", "c:dev"), started)
    assertEquals(listOf("dev-app"), holders.view("c").holds.map { it.name })
  }

  @Test
  fun `a command that runs when a worktree is made keeps its needs, and a waiter is told when it is cancelled`() {
    val file = ProjectActions.parse("""{"resources": {"dev-app": {"exclusive": true}}, "scripts": [
      {"name": "Setup", "command": "npm install", "runOnWorktreeCreate": true, "needs": ["dev-app"]},
      {"name": "Odd", "command": "make odd", "runOnWorktreeCreate": true, "needs": ["nobody"]},
      {"name": "Plain", "command": "make plain", "runOnWorktreeCreate": true},
      {"name": "Dev", "command": "make dev", "needs": ["dev-app"]}]}""")
    assertEquals(null, file.problem)
    assertEquals(listOf("npm install", "make odd", "make plain"), file.setupCommands)
    assertEquals(mapOf("npm install" to SetupNeed("Setup", listOf("dev-app"), null),
                       "make odd" to SetupNeed("Odd", listOf("nobody"), "Odd needs \"nobody\", which \"resources\" does not declare. The command does not run.")), file.setupNeeds)
    assertEquals("Setup: npm install — skipped: it waited for dev-app, and Cancel was pressed.", setupSkipped("npm install", "dev-app"))
    // Two scripts with the same command: the command is run with what both need.
    val twice = ProjectActions.parse("""{"resources": {"database": {"exclusive": true}, "device": {"exclusive": true}}, "scripts": [
      {"name": "Setup A", "command": "./setup", "runOnWorktreeCreate": true, "needs": ["database"]},
      {"name": "Setup B", "command": "./setup", "runOnWorktreeCreate": true, "needs": ["device"]}]}""")
    assertEquals(mapOf("./setup" to SetupNeed("Setup A", listOf("database", "device"), null)), twice.setupNeeds)
    // A command that is to be the only one of its name in its thread is told when there is one already, and neither starts nor waits.
    val one = ResourceHolders { 0 }
    assertEquals(Asked.Started, one.ask("/p", "a", "Setup (new worktree)", listOf("x"), {}, {}))
    assertEquals(Asked.Same, one.ask("/p", "a", "Setup (new worktree)", listOf("x"), { throw IllegalStateException("started twice") }, single = true))
    one.ask("/p", "b", "wait", listOf("x"), {}, {})
    assertEquals(Asked.Same, one.ask("/p", "b", "wait", listOf("x"), { throw IllegalStateException("started twice") }, single = true))
    val holders = ResourceHolders { 0 }
    val said = ArrayList<String>()
    holders.ask("/p", "a", "dev", listOf("dev-app"), {}, {})
    holders.ask("/p", "b", "Setup", listOf("dev-app"), start = { said += "b started" }, cancelled = { said += "b cancelled" })
    holders.ask("/p", "c", "Setup", listOf("dev-app"), start = { said += "c started" }, cancelled = { said += "c cancelled" })
    holders.cancel("/p", "b", "Setup")
    holders.cancel("/p", "b", "Setup")
    assertEquals(listOf("b cancelled"), said)
    // A thread that is gone waits no longer either. A command that was started is not cancelled by `Cancel`.
    holders.retainThreads { it != "c" }
    assertEquals(listOf("b cancelled", "c cancelled"), said)
    holders.cancel("/p", "a", "dev")
    assertEquals(HoldState.HELD, holders.stateOf("/p", "dev-app"))
  }

  @Test
  fun `a resource is free only when the process that held it is gone`() {
    var now = 0L
    val holders = ResourceHolders { now }
    val started = ArrayList<String>()
    val stopped = ArrayList<String>()
    fun ask(thread: String) = holders.ask("/p", thread, "dev", listOf("dev-app"), start = { started += thread }, stop = { stopped += thread })
    assertEquals(Asked.Started, ask("a"))
    assertEquals(Asked.Waiting("dev-app", "a"), ask("b"))
    assertEquals(HoldState.HELD, holders.stateOf("/p", "dev-app"))
    // The holder settles, or is deleted: its command is told to stop, once, and the name is being released, not free.
    now = 1_000
    holders.retainThreads { it != "a" }
    holders.retainThreads { it != "a" }
    assertEquals(listOf("a"), stopped)
    assertEquals(HoldState.RELEASING, holders.stateOf("/p", "dev-app"))
    assertEquals(listOf("a"), started)
    assertFalse(holders.isEmpty())
    // Who asks now waits behind it too, and nobody is told the name is theirs.
    assertEquals(Asked.Waiting("dev-app", "a"), ask("c"))
    assertEquals(listOf(WaitRow("dev-app", "a", "dev", 1_000, "dev", "/p")), holders.view("b").waits)
    // Ten seconds on the process is still there: the line of the waiter says so, and it keeps waiting.
    now = 1_000 + RELEASE_LIMIT_MS - 1
    assertFalse(holders.view("b").waits.single().stopping)
    now = 1_000 + RELEASE_LIMIT_MS
    assertTrue(holders.view("b").waits.single().stopping)
    assertEquals(listOf("a"), started)
    assertEquals("Waiting for " to " · still stopping in “Fix paste”", stoppingWords("Fix paste"))
    // The process is gone: the name is free, and the first who asked has it.
    holders.ended("/p", "a", "dev")
    assertEquals(listOf("a", "b"), started)
    assertEquals(HoldState.HELD, holders.stateOf("/p", "dev-app"))
    assertFalse(holders.view("c").waits.single().stopping)
    holders.ended("/p", "b", "dev")
    holders.ended("/p", "c", "dev")
    assertEquals(null, holders.stateOf("/p", "dev-app"))
    assertTrue(holders.isEmpty())
  }

  @Test
  fun `a command that was told to stop and is not known to be gone gives nothing on, and the waiter reads the title of who holds it`() {
    var now = 0L
    val holders = ResourceHolders { now }
    var started = 0
    holders.ask("/p", "a", "Setup (new worktree)", listOf("dev-app"), {}, title = "Fix paste")
    holders.ask("/p", "b", "dev", listOf("dev-app"), { started++ })
    // Told to stop, and the time a stop may take is over: it is being released, the waiter is not served, and its line says so at once.
    holders.releasing("/p", "a", "Setup (new worktree)", overdue = true)
    assertEquals(HoldState.RELEASING, holders.stateOf("/p", "dev-app"))
    assertEquals(0, started)
    val wait = holders.view("b").waits.single()
    assertTrue(wait.stopping)
    assertEquals("Fix paste", wait.holderTitle)
    // The line names the thread by its title: as it is now, or as it was when it took the name once the thread is gone. Never by its id.
    assertEquals("Fix the paste", holderShown(wait) { "Fix the paste" })
    assertEquals("Fix paste", holderShown(wait) { it })
    assertEquals("a", holderShown(wait.copy(holderTitle = null)) { it })
    // Not overdue: released, and the line waits for the limit.
    holders.ask("/p", "c", "Other", listOf("device"), {}, title = "C")
    holders.ask("/p", "d", "dev2", listOf("device"), {})
    holders.releasing("/p", "c", "Other")
    assertFalse(holders.view("d").waits.single().stopping)
    now += RELEASE_LIMIT_MS
    assertTrue(holders.view("d").waits.single().stopping)
    // The process is gone: the waiter is served.
    holders.ended("/p", "a", "Setup (new worktree)")
    assertEquals(1, started)
    assertEquals(HoldState.HELD, holders.stateOf("/p", "dev-app"))
  }

  @Test
  fun `a command that cannot start gives back what it was given, and one that only asks does not wait`() {
    val holders = ResourceHolders { 0 }
    val started = ArrayList<String>()
    assertEquals(Asked.Started, holders.ask("/p", "a", "both", listOf("x", "y"), { started += "a" }, {}))
    assertEquals(Asked.Waiting("x", "a"), holders.ask("/p", "b", "one", listOf("x"), { throw IllegalStateException("no terminal") }, {}))
    assertEquals(Asked.Waiting("y", "a"), holders.ask("/p", "c", "two", listOf("y"), { started += "c" }, {}))
    assertEquals(Asked.Waiting("x", "a"), holders.ask("/p", "d", "one", listOf("x"), { started += "d" }, {}))
    holders.ended("/p", "a", "both")
    // b could not start: what it was given is free again, and d, who asked after it, has it. c started all the same.
    assertEquals(setOf("a", "c", "d"), started.toSet())
    assertEquals(emptyList<HoldRow>(), holders.view("b").holds)
    assertEquals(listOf("x"), holders.view("d").holds.map { it.name })
    // A start that fails at once holds nothing either.
    assertEquals(Asked.Started, holders.ask("/q", "e", "one", listOf("z"), start = { throw IllegalStateException("no") }))
    assertEquals(emptyList<HoldRow>(), holders.view("e").holds)
    // Asked without waiting: what is held is said, and nothing is queued.
    assertEquals(Asked.Waiting("x", "d"), holders.ask("/p", "f", "one", listOf("x"), { started += "f" }, {}, wait = false))
    holders.ended("/p", "d", "one")
    assertFalse("f" in started)
    // The same name of a command in two projects is two commands: each line knows its project.
    assertEquals(Asked.Started, holders.ask("/q", "d", "one", listOf("x"), {}, {}))
    assertEquals(listOf("/q"), holders.view("d").holds.map { it.project })
  }

  @Test
  fun `the command that runs is the one the file names now - of the worktree, else of the main checkout - and none when no file names it`() {
    val own = ProjectActions(listOf(ProjectScript("dev", "make dev", needs = listOf("dev-app"))), null, resources = listOf("dev-app"))
    val main = ProjectActions(listOf(ProjectScript("dev", "make dev"), ProjectScript("test", "make test", needs = listOf("db"))), null, resources = listOf("db"))
    assertEquals(own.scripts[0] to own.resources, scriptNow(listOf(own, main), "dev", "make dev"))
    assertEquals(main.scripts[1] to main.resources, scriptNow(listOf(own, main), "test", "make test"))
    assertEquals(main.scripts[0] to main.resources, scriptNow(listOf(null, main), "dev", "make dev"))
    // The file changed under a button, or cannot be read: nothing is run on a guess.
    assertNull(scriptNow(listOf(own, main), "dev", "make other"))
    assertNull(scriptNow(listOf(ProjectActions(emptyList(), "broken"), main), "dev", "make dev"))
    assertNull(scriptNow(listOf(null, null), "dev", "make dev"))
  }

  @Test
  fun `the lines say who holds what for how long, and a click in the cell of the needs finds its chip`() {
    assertEquals("45s" to "3m", heldFor(45_000) to heldFor(180_000))
    assertEquals("2h" to "0s", heldFor(7_200_000) to heldFor(-5))
    assertEquals("Waiting for " to " · held by “Fix paste” for 3m", waitingWords("Fix paste", 180_000))
    assertEquals("“Tidy routes” waits for " to " · held here by ▶ dev-app for 3m", askedWords("Tidy routes", "dev-app", 180_000))
    assertEquals("The command ▶ dev-app starts by itself when it is free. j3 never takes it from the other thread.", waitingNote("dev-app"))
    // The header row of the table of commands.
    assertEquals(listOf("Name", "Command", "Needs", "In a new worktree"), listOf("Name", "Command", "Needs", RUN_COLUMN).map(::headerWords))
    // What the renderer of the header row draws for a column: the short words, and the whole name as the tip.
    assertEquals(HeaderCell("In a new worktree", RUN_COLUMN), headerCell(RUN_COLUMN))
    assertEquals(HeaderCell("Needs", "Needs"), headerCell("Needs"))
    assertEquals(HeaderCell("", ""), headerCell(null))
    val layout = needsLayout(listOf("dev-app", "port")) { it.length * 7 }
    assertEquals(listOf("dev-app", "port"), layout.chips.map { it.name })
    assertEquals(NeedsHit.Remove("dev-app"), needsHit(layout, layout.chips[0].crossX + 2))
    assertEquals(NeedsHit.None, needsHit(layout, layout.chips[0].x + 2))
    assertEquals(NeedsHit.Remove("port"), needsHit(layout, layout.chips[1].crossX + 2))
    assertEquals(NeedsHit.Add, needsHit(layout, layout.addX + 2))
    assertEquals(NeedsHit.None, needsHit(layout, layout.addX + layout.addWidth + 5))
  }
}
