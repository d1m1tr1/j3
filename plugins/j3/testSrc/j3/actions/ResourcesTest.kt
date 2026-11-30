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
                       """{"resources": {"a": {"exclusive": false}}}""", """{"scripts": [{"name": "a", "command": "b", "needs": "dev-app"}]}""",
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
    assertEquals(ThreadResources(holds = listOf(HoldRow("dev-app", "dev", 180_000)), waits = emptyList(), asked = emptyList()), holders.view("a"))
    assertEquals(listOf(WaitRow("dev-app", "a", "dev", 180_000, "dev")), holders.view("b").waits)
    // Another project is another set of names.
    assertEquals(Asked.Started, holders.ask("/q", "z", "dev", listOf("dev-app"), {}, {}))
    // `Ask it to release` is said in the holder, and nothing is stopped by it.
    holders.askRelease("/p", "b", "dev")
    assertEquals(listOf(AskedRow("dev-app", "b", "dev", 180_000)), holders.view("a").asked)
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
    assertEquals(listOf(WaitRow("dev-app", "b", "dev", 0, "dev")), holders.view("c").waits.map { it.copy(sinceMs = 0) })
    assertEquals(emptyList<AskedRow>(), holders.view("b").asked)
    // `Cancel` of a waiter, and a thread that settles or is deleted: gone, with what they held.
    holders.cancel("/p", "c", "dev")
    assertEquals(emptyList<WaitRow>(), holders.view("c").waits)
    assertEquals(Asked.Waiting("dev-app", "b"), ask("c", "dev", "dev-app"))
    holders.retainThreads { it != "b" }
    assertEquals(listOf("a:dev", "d:db", "b:dev", "c:dev"), started)
    assertEquals(listOf("dev-app"), holders.view("c").holds.map { it.name })
  }

  @Test
  fun `the lines say who holds what for how long, and a click in the cell of the needs finds its chip`() {
    assertEquals("45s" to "3m", heldFor(45_000) to heldFor(180_000))
    assertEquals("2h" to "0s", heldFor(7_200_000) to heldFor(-5))
    assertEquals("Waiting for " to " · held by “Fix paste” for 3m", waitingWords("Fix paste", 180_000))
    assertEquals("“Tidy routes” waits for " to " · held here by ▶ dev-app for 3m", askedWords("Tidy routes", "dev-app", 180_000))
    assertEquals("The command ▶ dev-app starts by itself when it is free. j3 never takes it from the other thread.", waitingNote("dev-app"))
    val layout = needsLayout(listOf("dev-app", "port")) { it.length * 7 }
    assertEquals(listOf("dev-app", "port"), layout.chips.map { it.name })
    assertEquals(NeedsHit.Remove("dev-app"), needsHit(layout, layout.chips[0].crossX + 2))
    assertEquals(NeedsHit.None, needsHit(layout, layout.chips[0].x + 2))
    assertEquals(NeedsHit.Remove("port"), needsHit(layout, layout.chips[1].crossX + 2))
    assertEquals(NeedsHit.Add, needsHit(layout, layout.addX + 2))
    assertEquals(NeedsHit.None, needsHit(layout, layout.addX + layout.addWidth + 5))
  }
}
