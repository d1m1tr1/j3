package j3.pulls

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The sheet's states, changed one at a time (Codex on 789f8c2eda). */
class ShipStateTest {
  @Test
  fun `a run starts once, its own progress and end land, and nothing stale overwrites it`() {
    val views = ShipStates<String>()
    val read = views.ask("t")!!
    assertEquals("reading", views.put("t", "reading").let { views.of("t") })
    val run = views.start("t", "running 0")!!
    // A second press while it runs: refused.
    assertNull(views.start("t", "running again"))
    // A reading asked before the run lands nowhere, and asks no more while it runs.
    assertEquals(false, views.read("t", read, "ready"))
    assertNull(views.ask("t"))
    assertEquals("running 0", views.of("t"))
    views.progress("t", run, "running 1")
    assertEquals("running 1", views.of("t"))
    // Closing the sheet while it runs keeps the run.
    views.close("t")
    assertEquals("running 1", views.of("t"))
    views.end("t", run, "ended")
    assertEquals("ended", views.of("t"))
    // A progress of that run that comes late does not bring it back.
    views.progress("t", run, "running 2")
    assertEquals("ended", views.of("t"))
    // A new run, and the old one's end that comes late: the new one stands.
    val second = views.start("t", "running B")!!
    views.end("t", run, "old end")
    assertEquals("running B", views.of("t"))
    views.end("t", second, "B ended")
    assertEquals("B ended", views.of("t"))
  }

  @Test
  fun `only the last reading lands, and only on its own reading`() {
    val views = ShipStates<String>()
    val first = views.ask("t")!!
    views.put("t", "reading")
    val second = views.ask("t")!!
    views.put("t", "reading")
    assertEquals(false, views.read("t", first, "old"))
    assertEquals(true, views.read("t", second, "new"))
    assertEquals("new", views.of("t"))
    // Many threads at once from many threads: each start once.
    val started = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()
    val pool = java.util.concurrent.Executors.newFixedThreadPool(8)
    repeat(200) { pool.submit { views.start("x", "run")?.let { started += it } } }
    pool.shutdown()
    assertTrue(pool.awaitTermination(10, java.util.concurrent.TimeUnit.SECONDS))
    assertEquals(1, started.size)
  }

  @Test
  fun `in a dev home git pushes with no configuration of the user's and no transport but files`() {
    assertEquals(mapOf("GIT_CONFIG_GLOBAL" to "/dev/null", "GIT_CONFIG_NOSYSTEM" to "1", "GIT_ALLOW_PROTOCOL" to "file"), shipGitEnvironment(devHome = true))
    assertEquals(emptyMap<String, String>(), shipGitEnvironment(devHome = false))
  }

  @Test
  fun `a dev home never reaches the user's gh, also where there is no project`() = j3.withTempHome { home ->
    // A gh on the login PATH that would answer.
    val bin = java.nio.file.Files.createDirectories(home.resolve("bin"))
    val gh = bin.resolve("gh")
    java.nio.file.Files.writeString(gh, "#!/bin/sh\necho 'gh version 9.9.9'\n")
    gh.toFile().setExecutable(true)
    val env = mapOf("PATH" to bin.toString())
    assertEquals(GhResult.Problem(GhProblem.NotInstalled), ghRunnerFor(devHome = true, devGh = null) { env }.found(home.toString()))
    assertTrue(ghRunnerFor(devHome = false, devGh = null) { env }.found(home.toString()) is GhResult.Done)
  }

  @Test
  fun `Codex r2 - what a reading keeps is kept in the same step it lands, and never for one that does not`() {
    val views = ShipStates<String>()
    val kept = ArrayList<String>()
    val first = views.ask("t")!!
    val second = views.ask("t")!!
    assertEquals(false, views.read("t", first, "old") { kept += "old" })
    assertEquals(true, views.read("t", second, "new") { kept += "new" })
    assertEquals(listOf("new"), kept)
  }

  @Test
  fun `Codex r2 - a gate lets one in at a time for a key, under any race`() {
    val gate = OnceGate()
    val entered = java.util.concurrent.atomic.AtomicInteger()
    val pool = java.util.concurrent.Executors.newFixedThreadPool(16)
    val start = java.util.concurrent.CountDownLatch(1)
    repeat(500) { pool.submit { start.await(); if (gate.enter("t")) entered.incrementAndGet() } }
    start.countDown()
    pool.shutdown()
    assertTrue(pool.awaitTermination(10, java.util.concurrent.TimeUnit.SECONDS))
    assertEquals(1, entered.get())
    gate.leave("t")
    assertTrue(gate.enter("t"))
    assertTrue(gate.enter("u"))
  }
}
