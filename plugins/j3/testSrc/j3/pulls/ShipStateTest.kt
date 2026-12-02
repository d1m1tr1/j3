package j3.pulls

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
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
  fun `Codex on 7794f9a3b7 - what a reading keeps is written after the lock, and only while that reading is still the last word`() {
    val views = ShipStates<String>()
    val first = views.ask("t")!!
    val second = views.ask("t")!!
    assertEquals(false, views.read("t", first, "old"))
    assertEquals(true, views.read("t", second, "new"))
    assertEquals(true, views.stillLanded("t", second))
    assertEquals(false, views.stillLanded("t", first))
    // A new reading or a run since: what the landed one read is not written any more.
    views.ask("t")
    assertEquals(false, views.stillLanded("t", second))
    val third = views.ask("t")!!
    views.read("t", third, "x")
    views.start("t", "running")
    assertEquals(false, views.stillLanded("t", third))
  }

  @Test
  fun `Codex on 7794f9a3b7 - a press of a dev run is for the very view it was made for, and none is made for a running one`() {
    val ready = "ready"
    val running = "running"
    val press = ShipPress.of("t", ready)!!
    assertTrue(press.isFor("t", ready))
    assertEquals(false, press.isFor("t", "ended"), "an ended view is another view: the press made for the ready one is not its")
    assertEquals(false, press.isFor("u", ready))
    assertEquals(null, ShipPress.of("t", running) { it != running })
  }

  @Test
  fun `Codex on 7794f9a3b7 - a confirmation is taken once for good, so two calls of it post once`() = kotlinx.coroutines.runBlocking {
    val posts = PostTurns()
    var posted = 0
    suspend fun call() = posts.post("confirm-1", "t") { posted++ }
    assertEquals(PostTurns.Result.POSTED, call())
    assertEquals(PostTurns.Result.ALREADY, call())
    assertEquals(1, posted)
    // Another confirmation of the same thread posts again, once.
    assertEquals(PostTurns.Result.POSTED, posts.post("confirm-2", "t") { posted++ })
    assertEquals(2, posted)
    // Nothing waits: the thread holds no turn any more.
    assertEquals(0, posts.held())
  }

  @Test
  fun `Codex on 606b1aea23 - a confirmation made while another comment posts waits its turn and posts, and is not dropped`() = kotlinx.coroutines.runBlocking {
    val posts = PostTurns()
    val order = java.util.Collections.synchronizedList(ArrayList<String>())
    val inside = kotlinx.coroutines.CompletableDeferred<Unit>()
    val letGo = kotlinx.coroutines.CompletableDeferred<Unit>()
    val first = launch(kotlinx.coroutines.Dispatchers.Default) { posts.post("a", "t") { order += "a in"; inside.complete(Unit); letGo.await(); order += "a out" } }
    inside.await()
    val second = launch(kotlinx.coroutines.Dispatchers.Default) { posts.post("b", "t") { order += "b" } }
    kotlinx.coroutines.delay(200)
    assertEquals(listOf("a in"), order.toList())
    assertEquals(1, posts.held())
    letGo.complete(Unit)
    first.join(); second.join()
    assertEquals(listOf("a in", "a out", "b"), order.toList())
    assertEquals(PostTurns.Result.ALREADY, posts.post("b", "t") { order += "b again" })
    assertEquals(0, posts.held())
  }

  @Test
  fun `follow-up 2 - a post that waits its turn waits without a thread, and one cancelled while it waits never posts`() = kotlinx.coroutines.runBlocking {
    val posts = PostTurns()
    val order = java.util.Collections.synchronizedList(ArrayList<String>())
    val inside = kotlinx.coroutines.CompletableDeferred<Unit>()
    val letGo = kotlinx.coroutines.CompletableDeferred<Unit>()
    // One thread for all: a waiter that blocked it would hold the first post up for ever.
    val one = java.util.concurrent.Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    try {
      val first = launch(one) { posts.post("a", "t") { order += "a"; inside.complete(Unit); letGo.await() } }
      inside.await()
      val waiting = launch(one) { posts.post("b", "t") { order += "b" } }
      kotlinx.coroutines.delay(100)
      // The service goes away while b waits: b ends, and posts nothing after a.
      waiting.cancel()
      waiting.join()
      letGo.complete(Unit)
      first.join()
      assertEquals(listOf("a"), order.toList())
      assertEquals(0, posts.held())
      // b was never taken: its confirmation is still its own, should it come again.
      assertEquals(PostTurns.Result.POSTED, posts.post("b", "t") { order += "b" })
    }
    finally {
      one.close()
    }
  }

  @Test
  fun `Codex on 606b1aea23 - a reading that landed writes before a run that starts after it, never after, and a closed sheet's reading writes nothing`() {
    val views = ShipStates<String>()
    val asked = views.ask("t")!!
    assertTrue(views.read("t", asked, "read"))
    val order = java.util.Collections.synchronizedList(ArrayList<String>())
    val runWrote = java.util.concurrent.CountDownLatch(1)
    var runner: Thread? = null
    // The reading is in its write when the run starts and wants to write its own: the run's waits for it.
    assertTrue(views.keepRead("t", asked) {
      val run = views.start("t", "running")!!
      runner = Thread { views.keepRun { order += "run" }; runWrote.countDown() }.apply { start() }
      Thread.sleep(200)
      order += "read"
      assertTrue(run > 0)
    })
    runWrote.await(5, java.util.concurrent.TimeUnit.SECONDS)
    runner!!.join(5_000)
    assertEquals(listOf("read", "run"), order.toList())
    // A reading that lands after the run began writes nothing.
    assertEquals(false, views.keepRead("t", asked) { order += "stale" })
    // A reading that landed, then the sheet was closed: nothing written.
    val other = ShipStates<String>()
    val second = other.ask("u")!!
    assertTrue(other.read("u", second, "read"))
    other.close("u")
    assertEquals(false, other.stillLanded("u", second))
    assertEquals(false, other.keepRead("u", second) { order += "closed" })
    assertEquals(listOf("read", "run"), order.toList())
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
