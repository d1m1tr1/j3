package j3.agents

import j3.agents.replay.ReplayAgent
import j3.agents.replay.ReplayShape
import j3.withTempHome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger

/** Part 46: j3 learns an agent's models before its first thread, by a session with no prompt. */
class ModelCheckTest {
  private val day = 24 * 60 * 60 * 1000L

  private val hooksOff = Json.parseToJsonElement("""{"claudeCode":{"options":{"settings":{"disableAllHooks":true}}}}""").jsonObject

  /** What the connections of one check did, counted. */
  private class Counts {
    val made = AtomicInteger()
    val options = AtomicInteger()
    val starts = AtomicInteger()
    val checkStarts = AtomicInteger()
    val prompts = AtomicInteger()
    val closes = AtomicInteger()
    val endWaits = AtomicInteger()
  }

  /** [inner] with each call of interest counted in [counts]; [options] stands in for its `session/options` when given. */
  private fun counted(
    inner: AgentConnection, counts: Counts, endAfterMs: Long = 0, options: (suspend (Path, JsonObject?) -> SessionOptions)? = null,
    checkStart: (suspend (Path, JsonObject?) -> SessionInfo)? = null,
  ): AgentConnection {
    counts.made.incrementAndGet()
    // The end comes [endAfterMs] after the wait for it begins, as a slow stop of a process.
    val end = object : java.util.concurrent.CompletableFuture<AgentEnd>() {
      override fun get(timeout: Long, unit: java.util.concurrent.TimeUnit): AgentEnd {
        Thread.sleep(endAfterMs)
        counts.endWaits.incrementAndGet()
        return AgentEnd()
      }
    }
    return object : AgentConnection by inner {
      override val ended: java.util.concurrent.CompletableFuture<AgentEnd> get() = end
      override suspend fun sessionOptions(cwd: Path, meta: JsonObject?): SessionOptions {
        counts.options.incrementAndGet()
        return options?.invoke(cwd, meta) ?: inner.sessionOptions(cwd, meta)
      }
      override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit) =
        inner.start(cwd, resumeSessionId, onStatus).also { counts.starts.incrementAndGet() }
      override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit, tools: AgentTools?) =
        inner.start(cwd, resumeSessionId, onStatus, tools).also { counts.starts.incrementAndGet() }
      override suspend fun startForCheck(cwd: Path, meta: JsonObject?) =
        (checkStart?.invoke(cwd, meta) ?: inner.startForCheck(cwd, meta)).also { counts.checkStarts.incrementAndGet() }
      override fun prompt(text: String) = inner.prompt(text).also { counts.prompts.incrementAndGet() }
      override fun prompt(message: Message) = inner.prompt(message).also { counts.prompts.incrementAndGet() }
      override fun close() {
        counts.closes.incrementAndGet()
        inner.close()
      }
    }
  }

  private fun replay(scope: CoroutineScope, shape: ReplayShape?, counts: Counts, endAfterMs: Long = 0) = counted(ReplayAgent.connect(scope, shape = shape), counts, endAfterMs)

  @Test
  fun `an options answer in time is kept when the close takes longer than the limit`() = withTempHome { home ->
    agentTest { background ->
      val folder = Files.createDirectories(home.resolve("model-check"))
      val counts = Counts()
      val known = checkModels({ scope -> replay(scope, ReplayShape.OPTIONS, counts, endAfterMs = 600) }, background, folder, limitMs = 300)
      assertEquals(listOf(ReplayAgent.FAST, ReplayAgent.SLOW), known?.models?.map { it.id })
      assertEquals(1, counts.made.get())
      assertEquals(1, counts.closes.get())
      assertEquals(1, counts.endWaits.get())
    }
  }

  @Test
  fun `a session answer in time is kept when the closes take longer than the limit`() = withTempHome { home ->
    agentTest { background ->
      val folder = Files.createDirectories(home.resolve("model-check"))
      val counts = Counts()
      val known = checkModels({ scope -> replay(scope, ReplayShape.OPTIONS_NO_MODELS, counts, endAfterMs = 600) }, background, folder, limitMs = 300)
      assertEquals(listOf(ReplayAgent.FAST, ReplayAgent.SLOW), known?.models?.map { it.id })
      assertEquals(2, counts.made.get())
      assertEquals(1, counts.checkStarts.get())
      assertEquals(2, counts.closes.get())
      assertEquals(2, counts.endWaits.get())
    }
  }

  @Test
  fun `a check asks session options and opens no session when they list models`() = withTempHome { home ->
    agentTest { background ->
      val folder = Files.createDirectories(home.resolve("model-check"))
      val counts = Counts()
      val said = java.util.concurrent.CopyOnWriteArrayList<String>()
      val known = checkModels({ scope -> replay(scope, ReplayShape.OPTIONS, counts) }, background, folder, said = { said.add(it) })
      assertEquals(listOf(ReplayAgent.FAST, ReplayAgent.SLOW), known?.models?.map { it.id })
      assertEquals(listOf("low", "high"), known?.efforts?.map { it.id })
      assertEquals(ReplayAgent.FAST, known?.current)
      assertEquals(1, counts.made.get())
      assertEquals(1, counts.options.get())
      assertEquals(0, counts.starts.get())
      assertEquals(0, counts.checkStarts.get())
      assertEquals(0, counts.prompts.get())
      assertEquals(1, counts.closes.get())
      assertEquals(1, counts.endWaits.get())
      assertEquals(1, said.size)
      assertTrue(said[0].matches(Regex("way=options result=listed ms=\\d+")), said[0])
    }
  }

  @Test
  fun `options without models fall back to the session check`() = withTempHome { home ->
    agentTest { background ->
      val folder = Files.createDirectories(home.resolve("model-check"))
      val counts = Counts()
      val said = java.util.concurrent.CopyOnWriteArrayList<String>()
      val known = checkModels({ scope -> replay(scope, ReplayShape.OPTIONS_NO_MODELS, counts) }, background, folder, said = { said.add(it) })
      assertEquals(listOf(ReplayAgent.FAST, ReplayAgent.SLOW), known?.models?.map { it.id })
      assertEquals(2, counts.made.get())
      assertEquals(1, counts.checkStarts.get())
      assertEquals(0, counts.starts.get())
      assertEquals(0, counts.prompts.get())
      assertEquals(2, counts.closes.get())
      assertEquals(2, counts.endWaits.get())
      assertEquals(2, said.size)
      assertTrue(said[0].matches(Regex("way=options result=$OPTIONS_NO_MODELS ms=\\d+")), said[0])
      assertTrue(said[1].matches(Regex("way=session result=listed ms=\\d+")), said[1])
    }
  }

  @Test
  fun `an agent without session options falls back to the session check`() = withTempHome { home ->
    agentTest { background ->
      val folder = Files.createDirectories(home.resolve("model-check"))
      val counts = Counts()
      val said = java.util.concurrent.CopyOnWriteArrayList<String>()
      val known = checkModels({ scope -> replay(scope, null, counts) }, background, folder, said = { said.add(it) })
      assertEquals(listOf(ReplayAgent.FAST, ReplayAgent.SLOW), known?.models?.map { it.id })
      assertEquals(2, counts.made.get())
      assertEquals(1, counts.options.get())
      assertEquals(1, counts.checkStarts.get())
      assertEquals(2, counts.closes.get())
      assertEquals(2, counts.endWaits.get())
      assertTrue(said[0].matches(Regex("way=options result=$OPTIONS_UNSUPPORTED ms=\\d+")), said[0])
    }
  }

  @Test
  fun `an options call that does not answer in time learns nothing and does not fall back`() = withTempHome { home ->
    agentTest { background ->
      val folder = Files.createDirectories(home.resolve("model-check"))
      val counts = Counts()
      val said = java.util.concurrent.CopyOnWriteArrayList<String>()
      val known = checkModels({ scope -> counted(ReplayAgent.connect(scope, shape = ReplayShape.OPTIONS), counts, options = { _, _ -> awaitCancellation() }) },
                              background, folder, limitMs = 300, said = { said.add(it) })
      assertNull(known)
      assertEquals(1, counts.made.get())
      assertEquals(0, counts.checkStarts.get())
      assertEquals(1, counts.closes.get())
      assertEquals(1, said.size)
      assertTrue(said[0].startsWith("way=options result="), said[0])
      assertFalse(said[0].startsWith("way=options result=listed"), said[0])
    }
  }

  @Test
  fun `an options call that fails to start the agent learns nothing and does not fall back`() = withTempHome { home ->
    agentTest { background ->
      val folder = Files.createDirectories(home.resolve("model-check"))
      val counts = Counts()
      val said = java.util.concurrent.CopyOnWriteArrayList<String>()
      val known = checkModels({ scope -> counted(ReplayAgent.connect(scope, shape = ReplayShape.OPTIONS), counts, options = { _, _ -> throw IllegalStateException("no such program /secret/path") }) },
                              background, folder, said = { said.add(it) })
      assertNull(known)
      assertEquals(1, counts.made.get())
      assertEquals(0, counts.checkStarts.get())
      assertEquals(0, counts.starts.get())
      assertEquals(1, counts.closes.get())
      assertEquals(1, said.size)
      assertTrue(said[0].matches(Regex("way=options result=$OPTIONS_ERROR ms=\\d+")), said[0])
    }
  }

  @Test
  fun `the Claude check sends the hooks setting with both ways`() = withTempHome { home ->
    assertEquals(hooksOff, modelCheckMeta("claude"))
    assertNull(modelCheckMeta("codex"))
    assertNull(modelCheckMeta("antigravity"))
    agentTest { background ->
      ReplayAgent.lastRequests.clear()
      val folder = Files.createDirectories(home.resolve("model-check"))
      val known = checkModels({ scope -> ReplayAgent.connect(scope, shape = ReplayShape.OPTIONS_NO_MODELS) }, background, folder, meta = modelCheckMeta("claude"))
      assertEquals(listOf(ReplayAgent.FAST, ReplayAgent.SLOW), known?.models?.map { it.id })
      assertEquals(hooksOff, ReplayAgent.lastParams("session/options")?.get("_meta"))
      assertEquals(hooksOff, ReplayAgent.lastParams("session/new")?.get("_meta"))
    }
  }

  @Test
  fun `an update cuts a check off, waits for its process, and the check runs again after it`() = withTempHome { home ->
    agentTest { background ->
      val gate = AgentGate()
      val runs = AtomicInteger()
      val started = kotlinx.coroutines.CompletableDeferred<Unit>()
      val ended = java.util.concurrent.CompletableFuture<AgentEnd>()
      val kept = KnownModels(home.resolve("agent-models.json"))
      val checks = ModelChecks(background, kept, version = { "1.0" }, now = { 5L }, folder = { home.resolve("model-check") }, gate = gate, check = { _, place ->
        if (runs.incrementAndGet() > 1) Known(listOf(ModelChoice("new", "New")), emptyList(), null)
        else checkModels({ scope ->
          val agent = ReplayAgent.connect(scope)
          object : AgentConnection by agent {
            override val ended = ended
            override suspend fun sessionOptions(cwd: Path, meta: JsonObject?): SessionOptions { started.complete(Unit); kotlinx.coroutines.awaitCancellation() }
            override fun close() { agent.close(); ended.complete(AgentEnd()) }
          }
        }, background, place)
      })
      val job = checks.request("codex")!!
      started.await()
      val hold = (gate.begin(ProgramChange.UPDATE, "codex") as Begun.Yes).hold
      assertTrue(ended.isDone, "the update began after the end of the process")
      assertEquals(1, runs.get())
      hold.end()
      job.join()
      assertEquals(listOf("new"), kept.of("codex", null)?.models?.map { it.id })
    }
  }

  @Test
  fun `a check that learned nothing writes no mark and keeps the list`() = withTempHome { home ->
    agentTest { background ->
      val kept = KnownModels(home.resolve("agent-models.json"))
      kept.put("codex", null, listOf(ModelChoice("old", "Old")), listOf(ModelChoice("low", "Low")))
      val runs = AtomicInteger()
      val checks = ModelChecks(background, kept, version = { "1.0" }, now = { 5L }, folder = { home.resolve("model-check") },
                               check = { _, _ -> runs.incrementAndGet(); null })
      checks.request("codex")?.join()
      assertEquals(1, runs.get())
      assertEquals(listOf("old"), kept.of("codex", null)?.models?.map { it.id })
      assertEquals(listOf("low"), kept.of("codex", null)?.efforts?.map { it.id })
      assertNull(kept.lastCheck("codex"))
    }
  }

  @Test
  fun `N111 - a check starts nothing while the adapter is not there, leaves no mark, and runs when it came`() = withTempHome { home ->
    agentTest { background ->
      val kept = KnownModels(home.resolve("agent-models.json"))
      kept.put("claude", null, listOf(ModelChoice("old", "Opus 5.5")), emptyList())
      kept.checked("claude", 4L, "1.0", listedNone = false, adapter = "0.112.0")
      val runs = AtomicInteger()
      var there = false
      val checks = ModelChecks(background, kept, version = { "1.0" }, now = { 5L }, folder = { home.resolve("model-check") }, adapter = { if (it == "claude") "0.119.2" else null },
                               adapterThere = { there }, check = { _, _ -> runs.incrementAndGet(); Known(listOf(ModelChoice("new", "Opus 5.6")), emptyList(), null) })
      val old = kept.lastCheck("claude")
      checks.request("claude", again = true)?.join()
      assertEquals(0 to "0.112.0", runs.get() to kept.lastCheck("claude")?.adapter)
      assertEquals(true to true, checks.isOfOtherAdapter("claude", old) to checks.waitsForAdapter("claude", old))
      assertEquals(false to false, checks.waitsForAdapter("claude", null) to checks.waitsForAdapter("antigravity", old))
      there = true
      assertEquals(false, checks.waitsForAdapter("claude", old))
      checks.requestAfter("claude").join()
      assertEquals(Triple(1, "0.119.2", listOf("new")), Triple(runs.get(), kept.lastCheck("claude")?.adapter, kept.of("claude", null)?.models?.map { it.id }))
      assertEquals(false, checks.isOfOtherAdapter("claude", kept.lastCheck("claude")))
      // One that is part of j3 is not waited for: no list says that it comes with a download.
      val ships = ModelChecks(background, kept, version = { "1.0" }, folder = { home.resolve("model-check") }, adapter = { "2.17.0" }, adapterThere = { false }, adapterFetched = { it != "codex" }, check = { _, _ -> null })
      assertEquals(Triple(false, false, true), Triple(ships.isOfOtherAdapter("codex", old), ships.waitsForAdapter("codex", old), ships.waitsForAdapter("claude", old)))
    }
  }

  @Test
  fun `Codex on 35e6eb4 - options and a session whose models cannot be kept learn nothing, and a real empty list still does`() = withTempHome { home ->
    agentTest { background ->
      val oversized = listOf(ModelChoice("x".repeat(201), "X"), ModelChoice("y".repeat(201), "Y"))
      val options = j3.agents.acp.sessionOptionsOf(Json.parseToJsonElement("""{"configOptions":[
        {"type":"select","id":"model","name":"Model","category":"model","currentValue":"${"x".repeat(201)}","options":[
          {"value":"${"x".repeat(201)}","name":"X"},{"value":"${"y".repeat(201)}","name":"Y"}]}
      ]}"""))
      // The session way: it fails, or it too lists only models that cannot be kept.
      val fallbacks = listOf<suspend (Path, JsonObject?) -> SessionInfo>(
        { _, _ -> error("no session") },
        { _, _ -> SessionInfo("s", oversized, oversized[0].id) },
      )
      for ((i, way) in fallbacks.withIndex()) {
        val asked = AtomicInteger()
        val fallback: suspend (Path, JsonObject?) -> SessionInfo = { cwd, meta -> asked.incrementAndGet(); way(cwd, meta) }
        val kept = KnownModels(home.resolve("agent-models-$i.json"))
        kept.put("codex", null, listOf(ModelChoice("old", "Old")), listOf(ModelChoice("low", "Low")), current = "old")
        kept.checked("codex", 1L, "1.0", listedNone = false)
        val counts = Counts()
        val checks = ModelChecks(background, kept, version = { "1.1" }, now = { 9L }, folder = { home.resolve("model-check") },
                                 check = { _, place ->
                                   checkModels({ scope -> counted(ReplayAgent.connect(scope, shape = null), counts, options = { _, _ -> options }, checkStart = fallback) },
                                               background, place)
                                 })
        checks.request("codex")?.join()
        // The options way did not count as a list: the session way was asked.
        assertEquals(1, counts.options.get())
        assertEquals(1, asked.get(), "fallback $i")
        val known = kept.of("codex", null)
        assertEquals(listOf("old"), known?.models?.map { it.id }, "fallback $i")
        assertEquals(listOf("low"), known?.efforts?.map { it.id }, "fallback $i")
        assertEquals("old", known?.current, "fallback $i")
        assertEquals(j3.agents.ModelCheckMark(1L, "1.0", listedNone = false), kept.lastCheck("codex"), "fallback $i")
      }
      // A session that lists no model at all is still a list of none.
      val kept = KnownModels(home.resolve("agent-models-none.json"))
      kept.put("codex", null, listOf(ModelChoice("old", "Old")), listOf(ModelChoice("low", "Low")))
      val checks = ModelChecks(background, kept, version = { "1.1" }, now = { 9L }, folder = { home.resolve("model-check") },
                               check = { _, place ->
                                 checkModels({ scope -> counted(ReplayAgent.connect(scope, shape = null), Counts(), options = { _, _ -> options },
                                                                checkStart = { _, _ -> SessionInfo("s", emptyList(), null) }) },
                                             background, place, graceMs = 10)
                               })
      checks.request("codex")?.join()
      assertEquals(j3.agents.ModelCheckMark(9L, "1.1", listedNone = true), kept.lastCheck("codex"))
      assertEquals(emptyList<ModelChoice>(), kept.of("codex", null)?.models.orEmpty())
    }
  }

  @Test
  fun `a check is due once a day, again on a new version of the agent, and at once on Check again`() {
    assertTrue(modelCheckDue(null, "1.0", now = 5, again = false))
    val mark = j3.agents.ModelCheckMark(1_000, "1.0", listedNone = false)
    assertFalse(modelCheckDue(mark, "1.0", now = 1_000 + day - 1, again = false))
    assertTrue(modelCheckDue(mark, "1.0", now = 1_000 + day, again = false))
    assertTrue(modelCheckDue(mark, "1.1", now = 2_000, again = false))
    // A version that cannot be read now says nothing new.
    assertFalse(modelCheckDue(mark, null, now = 2_000, again = false))
    assertTrue(modelCheckDue(mark, "1.0", now = 2_000, again = true))
  }

  @Test
  fun `a check is due when the adapter's version changed, also when the agent's own did not`() = withTempHome { home ->
    agentTest { background ->
      val file = home.resolve("agent-models.json")
      val runs = AtomicInteger()
      fun checks(adapter: String?) = ModelChecks(background, KnownModels(file), version = { "2.1" }, adapter = { adapter }, now = { 2_000L }, folder = { home.resolve("model-check") },
                                                 check = { _, _ -> runs.incrementAndGet(); Known(listOf(ModelChoice("new", "New")), emptyList()) })
      // A mark of an earlier j3 names no adapter: the list can be of an older one.
      KnownModels(file).checked("claude", 1_000L, "2.1", listedNone = false)
      checks("0.112.0").request("claude")?.join()
      assertEquals(1, runs.get())
      checks("0.112.0").request("claude")?.join()
      assertEquals(1, runs.get())
      checks("0.120.0").request("claude")?.join()
      assertEquals(2, runs.get())
      // An agent with no adapter: the agent's own version alone counts.
      checks(null).request("claude")?.join()
      assertEquals(2, runs.get())
    }
  }

  @Test
  fun `the adapters that j3 pins have a version`() {
    assertEquals(CLAUDE_ADAPTER_VERSION, adapterVersion("claude"))
    assertEquals(CODEX_ADAPTER_VERSION, adapterVersion("codex"))
    assertNull(adapterVersion("antigravity"))
  }

  @Test
  fun `a short list asks again after five minutes`() {
    val t = 1_000_000L
    val mark = j3.agents.ModelCheckMark(t - 1_000, "1", listedNone = false)
    assertFalse(modelCheckDue(mark, "1", now = t, again = false, relistAt = t + 1))
    assertTrue(modelCheckDue(mark, "1", now = t, again = false, relistAt = t))
    assertFalse(modelCheckDue(mark, "1", now = t, again = false, relistAt = null))
    assertEquals(5 * 60 * 1000L, MODEL_RELIST_SHORT_MS)
  }

  private val a = ModelChoice("a-low", "A (Low)")
  private val b = ModelChoice("a-high", "A (High)")
  private val c = ModelChoice("b-low", "B (Low)")
  private val d = ModelChoice("b-high", "B (High)")

  @Test
  fun `Antigravity is checked by its list command and never by a session`() = withTempHome { home ->
    agentTest { background ->
      val kept = KnownModels(home.resolve("agent-models.json"))
      kept.put("antigravity", null, listOf(ModelChoice("old", "Old")), listOf(ModelChoice("low", "Low")))
      val lists = AtomicInteger()
      val checks = ModelChecks(background, kept, version = { "1.5" }, now = { 9L }, folder = { error("no folder") },
                               check = { _, _ -> error("no session") }, list = { lists.incrementAndGet(); listOf(a, b) })
      checks.request("antigravity")?.join()
      assertEquals(1, lists.get())
      assertEquals(listOf(a, b), kept.of("antigravity", null)?.models)
      assertEquals(listOf("low"), kept.of("antigravity", null)?.efforts?.map { it.id })
      assertEquals(j3.agents.ModelCheckMark(9L, "1.5", listedNone = false), kept.lastCheck("antigravity"))
    }
  }

  @Test
  fun `an agy that prints nothing usable keeps what is kept`() = withTempHome { home ->
    agentTest { background ->
      for (answer in listOf<List<ModelChoice>?>(emptyList(), null)) {
        val kept = KnownModels(home.resolve("agent-models-${answer == null}.json"))
        kept.put("antigravity", null, listOf(a, b), listOf(ModelChoice("low", "Low")))
        kept.checked("antigravity", 1L, "1.4", listedNone = false)
        val lists = AtomicInteger()
        val checks = ModelChecks(background, kept, version = { "1.5" }, now = { 9L }, folder = { error("no folder") },
                                 check = { _, _ -> error("no session") }, list = { lists.incrementAndGet(); answer })
        checks.request("antigravity")?.join()
        assertEquals(1, lists.get())
        assertEquals(listOf(a, b), kept.of("antigravity", null)?.models)
        assertEquals(listOf("low"), kept.of("antigravity", null)?.efforts?.map { it.id })
        assertEquals(j3.agents.ModelCheckMark(1L, "1.4", listedNone = false), kept.lastCheck("antigravity"))
      }
    }
  }

  @Test
  fun `an agy whose rows cannot be kept keeps what is kept`() = withTempHome { home ->
    agentTest { background ->
      val file = home.resolve("agent-models.json")
      KnownModels(file).apply {
        put("antigravity", null, listOf(a, b), listOf(ModelChoice("low", "Low")), current = "a-high")
        checked("antigravity", 1L, "1.4", listedNone = false)
      }
      // A new run: no rows seen yet.
      val kept = KnownModels(file)
      val lists = AtomicInteger()
      val checks = ModelChecks(background, kept, version = { "1.5" }, now = { 9L }, folder = { error("no folder") },
                               check = { _, _ -> error("no session") },
                               list = { lists.incrementAndGet(); listOf(ModelChoice("x".repeat(201), "X"), ModelChoice("y".repeat(201), "Y")) })
      checks.request("antigravity")?.join()
      assertEquals(1, lists.get())
      val known = kept.of("antigravity", null)
      assertEquals(listOf(a, b), known?.models)
      assertEquals(listOf("low"), known?.efforts?.map { it.id })
      assertEquals("a-high", known?.current)
      assertEquals(j3.agents.ModelCheckMark(1L, "1.4", listedNone = false), kept.lastCheck("antigravity"))
    }
  }

  @Test
  fun `Codex on 35e6eb4 - an agy that prints a row and then fails keeps what is kept`() = withTempHome { home ->
    agentTest { background ->
      val bin = Files.createDirectories(home.resolve("bin"))
      val agy = bin.resolve("agy")
      Files.writeString(agy, "#!/bin/sh\nprintf 'b-low\\tB (Low)\\n'\nexit 1\n")
      agy.toFile().setExecutable(true)
      val kept = KnownModels(home.resolve("agent-models.json"))
      kept.put("antigravity", null, listOf(a, b), listOf(ModelChoice("low", "Low")), current = "a-high")
      kept.checked("antigravity", 1L, "1.4", listedNone = false)
      val env = mapOf("PATH" to "/usr/bin:/bin")
      val checks = ModelChecks(background, kept, version = { "1.5" }, now = { 9L }, folder = { error("no folder") },
                               check = { _, _ -> error("no session") },
                               list = { id -> AgentProbe().modelsOf(id, env, agy.toString())?.let { parseAgyModels(it) } })
      checks.request("antigravity")?.join()
      val known = kept.of("antigravity", null)
      assertEquals(listOf(a, b), known?.models)
      assertEquals(listOf("low"), known?.efforts?.map { it.id })
      assertEquals("a-high", known?.current)
      assertEquals(j3.agents.ModelCheckMark(1L, "1.4", listedNone = false), kept.lastCheck("antigravity"))
    }
  }

  @Test
  fun `a short list asks again sooner, a full one does not`() = withTempHome { home ->
    agentTest { background ->
      val kept = KnownModels(home.resolve("agent-models.json"))
      val minute = 60 * 1000L
      var now = 10_000L
      var answer = listOf(a, b, c, d)
      val lists = AtomicInteger()
      val checks = ModelChecks(background, kept, version = { "1.5" }, now = { now }, folder = { error("no folder") },
                               check = { _, _ -> error("no session") }, list = { lists.incrementAndGet(); answer })
      checks.request("antigravity")?.join()
      assertEquals(1, lists.get())
      answer = listOf(a, b)
      checks.request("antigravity", again = true)?.join()
      assertEquals(2, lists.get())
      assertEquals(listOf(a, b, c, d).map { it.id }.toSet(), kept.of("antigravity", null)?.models?.map { it.id }?.toSet())
      now += 4 * minute
      checks.request("antigravity")?.join()
      assertEquals(2, lists.get())
      now += minute
      answer = listOf(a, b, c, d)
      checks.request("antigravity")?.join()
      assertEquals(3, lists.get())
      // The full list cleared the earlier relist: the next plain request within the day runs no check.
      now += 10 * minute
      checks.request("antigravity")?.join()
      assertEquals(3, lists.get())
    }
  }

  @Test
  fun `only the agents whose check leaves no history are checked`() {
    assertTrue(checksModels("claude"))
    assertTrue(checksModels("codex"))
    assertTrue(checksModels("antigravity"))
    assertTrue(listsModelsByCommand("antigravity"))
    assertFalse(listsModelsByCommand("codex"))
    assertFalse(listsModelsByCommand("claude"))
    assertFalse(checksModels("replay"))
    assertFalse(checksModels("my-own-agent"))
    assertTrue(checkLeavesHistory("antigravity"))
    assertFalse(checkLeavesHistory("my-own-agent"))
  }

  @Test
  fun `a check opens one session with no prompt, reads the models, the efforts and the agent's own model, and closes it`() = withTempHome { home ->
    agentTest { background ->
      val folder = Files.createDirectories(home.resolve("model-check"))
      val made = AtomicInteger()
      val prompts = AtomicInteger()
      val closes = AtomicInteger()
      val known = checkModels({ scope ->
        val inner = ReplayAgent.connect(scope, modelsAsConfigOption = true).also { made.incrementAndGet() }
        // Any prompt is counted: a check must send none.
        object : AgentConnection by inner {
          override fun prompt(text: String) = inner.prompt(text).also { prompts.incrementAndGet() }
          override fun prompt(message: Message) = inner.prompt(message).also { prompts.incrementAndGet() }
          override fun close() {
            closes.incrementAndGet()
            inner.close()
          }
        }
      }, background, folder)
      assertEquals(listOf(ReplayAgent.FAST, ReplayAgent.SLOW), known?.models?.map { it.id })
      assertEquals(listOf("low", "high"), known?.efforts?.map { it.id })
      assertEquals(ReplayAgent.FAST, known?.current)
      // This Replay has no session options: the options call and the session each had a connection, each closed once. No prompt was sent.
      assertEquals(2, made.get())
      assertEquals(2, closes.get())
      assertEquals(0, prompts.get())
    }
  }

  @Test
  fun `an agent that lists one model at the start is given a moment for its whole list`() = withTempHome { home ->
    agentTest { background ->
      val folder = Files.createDirectories(home.resolve("model-check"))
      val known = checkModels({ scope -> ReplayAgent.connect(scope, shape = ReplayShape.ONE_MODEL_THEN_LIST) }, background, folder)
      assertEquals(listOf(ReplayAgent.FAST, ReplayAgent.SLOW), known?.models?.map { it.id })
    }
  }

  @Test
  fun `an agent that does not answer in time gives no list`() = withTempHome { home ->
    agentTest { background ->
      val folder = Files.createDirectories(home.resolve("model-check"))
      val started = System.nanoTime()
      val known = checkModels({ scope -> ReplayAgent.connect(scope, shape = ReplayShape.EXIT_DURING_INITIALIZE) }, background, folder, limitMs = 1_000)
      assertNull(known)
      assertTrue((System.nanoTime() - started) / 1_000_000 < 8_000)
    }
  }

  @Test
  fun `the checks keep what they found, once per agent at a time, and a failed one keeps what was kept`() = withTempHome { home ->
    agentTest { background ->
      val kept = KnownModels(home.resolve("agent-models.json"))
      kept.put("codex", null, listOf(ModelChoice("old", "Old")), emptyList())
      val runs = AtomicInteger()
      val gate = CompletableDeferred<Unit>()
      var answer: Known? = Known(listOf(ModelChoice("new", "New")), listOf(ModelChoice("low", "Low")), current = "new")
      var now = 10_000L
      val checks = ModelChecks(background, kept, version = { "1.0" }, now = { now }, folder = { home.resolve("model-check") },
                               check = { _, _ -> runs.incrementAndGet(); gate.await(); answer })
      checks.request("codex")
      checks.request("codex")
      withTimeout(10_000) { while ("codex" !in checks.running.value) delay(10) }
      gate.complete(Unit)
      withTimeout(10_000) { while ("codex" in checks.running.value) delay(10) }
      assertEquals(1, runs.get())
      assertEquals(listOf("new"), kept.of("codex", null)?.models?.map { it.id })
      assertEquals(j3.agents.ModelCheckMark(10_000L, "1.0", listedNone = false), kept.lastCheck("codex"))
      // Not due again the same day; Check again asks at once. A failed check keeps the list.
      now += 1_000
      checks.request("codex")?.join()
      assertEquals(1, runs.get())
      answer = null
      checks.request("codex", again = true)
      withTimeout(10_000) { while (runs.get() < 2 || "codex" in checks.running.value) delay(10) }
      assertEquals(2, runs.get())
      assertEquals(listOf("new"), kept.of("codex", null)?.models?.map { it.id })
      // Antigravity is never checked by a session: its session would leave history.
      checks.request("antigravity", again = true)
      delay(200)
      assertEquals(2, runs.get())
    }
  }

  @Test
  fun `the version of the agent is asked when a check is asked for, also when nothing knew it before`() = withTempHome { home ->
    agentTest { background ->
      val kept = KnownModels(home.resolve("agent-models.json"))
      kept.put("codex", null, listOf(ModelChoice("old", "Old")), emptyList())
      kept.checked("codex", 1_000L, "1.0", listedNone = false)
      val runs = AtomicInteger()
      val checks = ModelChecks(background, kept, version = { kotlinx.coroutines.delay(10); "2.0" }, now = { 2_000L }, folder = { home.resolve("model-check") },
                               check = { _, _ -> runs.incrementAndGet(); Known(listOf(ModelChoice("new", "New")), emptyList()) })
      checks.request("codex")?.join()
      assertEquals(1, runs.get())
      assertEquals("2.0", kept.lastCheck("codex")?.version)
    }
  }

  @Test
  fun `a check that found no model is noted as such, and the list kept before is gone`() = withTempHome { home ->
    agentTest { background ->
      val kept = KnownModels(home.resolve("agent-models.json"))
      kept.put("claude", null, listOf(ModelChoice("old", "Old")), listOf(ModelChoice("low", "Low")))
      val checks = ModelChecks(background, kept, version = { null }, now = { 7L }, folder = { home.resolve("model-check") },
                               check = { _, _ -> Known(emptyList(), emptyList()) })
      checks.request("claude")
      withTimeout(10_000) { while (kept.lastCheck("claude") == null) delay(10) }
      assertEquals(j3.agents.ModelCheckMark(7L, null, listedNone = true), kept.lastCheck("claude"))
      assertEquals(emptyList<ModelChoice>(), kept.of("claude", null)?.models.orEmpty())
    }
  }
}
