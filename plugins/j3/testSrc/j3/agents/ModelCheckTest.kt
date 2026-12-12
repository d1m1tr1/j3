package j3.agents

import j3.agents.replay.ReplayAgent
import j3.agents.replay.ReplayShape
import j3.withTempHome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

/** Part 46: j3 learns an agent's models before its first thread, by a session with no prompt. */
class ModelCheckTest {
  private val day = 24 * 60 * 60 * 1000L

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
  fun `only the agents whose session with no prompt leaves no history are checked`() {
    assertTrue(checksModels("claude"))
    assertTrue(checksModels("codex"))
    assertFalse(checksModels("antigravity"))
    assertFalse(checksModels("replay"))
    assertFalse(checksModels("my-own-agent"))
    assertTrue(checkLeavesHistory("antigravity"))
    assertFalse(checkLeavesHistory("my-own-agent"))
  }

  @Test
  fun `a check opens one session with no prompt, reads the models, the efforts and the agent's own model, and closes it`() = withTempHome { home ->
    agentTest { background ->
      val folder = Files.createDirectories(home.resolve("model-check"))
      var made: AgentConnection? = null
      val prompts = AtomicInteger()
      val closes = AtomicInteger()
      val known = checkModels({ scope ->
        val inner = ReplayAgent.connect(scope, modelsAsConfigOption = true).also { made = it }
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
      // Closed once, and no prompt was sent.
      assertTrue(made != null)
      assertEquals(1, closes.get())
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
      // An agent whose check would leave history is never checked.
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
