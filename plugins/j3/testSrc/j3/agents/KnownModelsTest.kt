package j3.agents

import j3.sessions.ThreadSession
import j3.threads.ThreadStore
import j3.withTempHome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files

class KnownModelsTest {
  private val models = listOf(ModelChoice("fable-5-2", "Fable 5.2"), ModelChoice("opus-5-5", "Opus 5.5"))
  private val efforts = listOf(ModelChoice("low", "Low"), ModelChoice("xhigh", "Xhigh"))

  @Test
  fun `what an agent listed is kept by agent and read again in another run`() = withTempHome { home ->
    val file = home.resolve("agent-models.json")
    val kept = KnownModels(file)
    assertNull(kept.of("claude", null))
    kept.put("claude", null, models, efforts)
    kept.put("codex", null, listOf(ModelChoice("g", "GPT")), emptyList())
    assertEquals(Known(models, efforts), kept.of("claude", null))
    // Another run: read from the file.
    val again = KnownModels(file)
    assertEquals(Known(models, efforts), again.of("claude", null))
    assertEquals(Known(listOf(ModelChoice("g", "GPT")), emptyList()), again.of("codex", null))
    assertNull(again.of("other", null))
    // One entry per agent: a newer list replaces the one before.
    again.put("claude", null, listOf(ModelChoice("sonnet-5-5", "Sonnet 5.5")), emptyList())
    assertEquals(listOf(ModelChoice("sonnet-5-5", "Sonnet 5.5")), KnownModels(file).of("claude", null)?.models)
    assertEquals(emptyList<ModelChoice>(), KnownModels(file).of("claude", null)?.efforts)
    assertEquals(Known(listOf(ModelChoice("g", "GPT")), emptyList()), KnownModels(file).of("codex", null))
  }

  @Test
  fun `the modes that a session of an agent had are kept for its command, beside its lists`() = withTempHome { home ->
    val file = home.resolve("agent-models.json")
    val kept = KnownModels(file)
    val command = listOf("/opt/agent", "--x")
    val modes = setOf(j3.permissions.PermissionMode.SUPERVISED, j3.permissions.PermissionMode.AUTO)
    assertNull(kept.modesOf("custom:a", command))
    kept.keepModes("custom:a", command, modes)
    kept.keepModes("opencode", null, emptySet())
    // A newer list of models keeps the modes, and the modes are no list of models.
    assertNull(kept.of("custom:a", command))
    kept.put("custom:a", command, models, efforts)
    kept.put("opencode", null, models, efforts)
    val again = KnownModels(file)
    assertEquals(modes, again.modesOf("custom:a", command))
    // It said that it has none: that is not "not known".
    assertEquals(emptySet<j3.permissions.PermissionMode>(), again.modesOf("opencode", null))
    assertNull(again.modesOf("other", null))
    assertEquals(Known(models, efforts), again.of("custom:a", command))
    // Another command is another program.
    assertNull(again.modesOf("custom:a", listOf("/opt/other")))
    again.put("custom:a", listOf("/opt/other"), models, efforts)
    assertNull(again.modesOf("custom:a", command))
    assertFalse("/opt" in Files.readString(file))
  }

  @Test
  fun `a list that makes the file too large to be read is not written`() = withTempHome { home ->
    val file = home.resolve("agent-models.json")
    val kept = KnownModels(file)
    kept.put("claude", null, models, efforts)
    val many = (1..200).map { ModelChoice("m$it-" + "x".repeat(190), "y".repeat(200)) }
    for (n in 1..20) kept.put("agent$n", null, many, emptyList())
    kept.keepModes("last", null, setOf(j3.permissions.PermissionMode.SUPERVISED))
    assertTrue(Files.size(file) <= 1_000_000)
    assertEquals(Known(models, efforts), KnownModels(file).of("claude", null))
  }

  @Test
  fun `the effort that an agent chose is kept for built-in and added agents, and a list that does not name one keeps it`() = withTempHome { home ->
    val file = home.resolve("agent-models.json")
    for (command in listOf(null, listOf("/opt/agent"))) {
      val id = if (command == null) "claude" else "custom:a"
      KnownModels(file).put(id, command, models, efforts, currentEffort = "xhigh")
      assertEquals("xhigh", KnownModels(file).of(id, command)?.currentEffort)
      val kept = KnownModels(file)
      kept.put(id, command, models, efforts)
      assertEquals("xhigh", kept.of(id, command)?.currentEffort)
      // Not one that the agent lists no more.
      kept.put(id, command, models, efforts.take(1))
      assertNull(kept.of(id, command)?.currentEffort)
      assertNull(KnownModels(file).of(id, command)?.currentEffort)
    }
  }

  @Test
  fun `an agent that listed nothing has nothing kept`() = withTempHome { home ->
    val kept = KnownModels(home.resolve("agent-models.json"))
    kept.put("claude", null, emptyList(), emptyList())
    assertNull(kept.of("claude", null))
  }

  @Test
  fun `what an agent the user added listed is kept for another run, good only for the command it was listed with, and its command is never written`() = withTempHome { home ->
    val file = home.resolve("agent-models.json")
    val kept = KnownModels(file)
    val command = listOf("/opt/agent/bin/agent", "--profile", "work-profile-name")
    kept.put("custom-1", command, models, efforts)
    assertEquals(Known(models, efforts), kept.of("custom-1", command))
    assertNull(kept.of("custom-1", null))
    // Another run of the app has the list, for the same command.
    assertEquals(Known(models, efforts), KnownModels(file).of("custom-1", command))
    // The file is the user's alone to read, as the file that holds the command is: the number says no more to anybody else than that file does.
    assertEquals("rw-------", java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(file)))
    // A file that others could read, as an earlier version wrote it, is the user's alone again when the same list is kept once more.
    Files.setPosixFilePermissions(file, java.nio.file.attribute.PosixFilePermissions.fromString("rw-r--r--"))
    KnownModels(file).put("custom-1", command, models, efforts)
    assertEquals("rw-------", java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(file)))
    // The same for the unchanged list of a built-in agent.
    KnownModels(file).put("built-in", null, efforts, emptyList())
    Files.setPosixFilePermissions(file, java.nio.file.attribute.PosixFilePermissions.fromString("rw-r--r--"))
    KnownModels(file).put("built-in", null, efforts, emptyList())
    assertEquals("rw-------", java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(file)))
    // No word of the command is in the file: only which command it was, as a number nobody reads the command from.
    val text = Files.readString(file)
    assertFalse("/opt/agent" in text || "work-profile-name" in text || "--profile" in text)
    // A built-in agent of the same id is another entry.
    assertNull(KnownModels(file).of("custom-1", null))
    // The command changed: the list is not that command's, and it is dropped for good, also for the old command.
    assertNull(KnownModels(file).of("custom-1", listOf("/opt/agent/bin/agent")))
    assertNull(KnownModels(file).of("custom-1", command))
    assertFalse("fable" in Files.readString(file))
    // A list of the new command takes the place.
    KnownModels(file).put("custom-1", listOf("/opt/agent/bin/agent"), efforts, emptyList())
    assertEquals(Known(efforts, emptyList()), KnownModels(file).of("custom-1", listOf("/opt/agent/bin/agent")))
    // The lists of the built-in agents stay beside it.
    KnownModels(file).put("claude", null, models, efforts)
    assertEquals(Known(efforts, emptyList()), KnownModels(file).of("custom-1", listOf("/opt/agent/bin/agent")))
    assertEquals(Known(models, efforts), KnownModels(file).of("claude", null))
  }

  @Test
  fun `the file holds ids and names only`() = withTempHome { home ->
    val file = home.resolve("agent-models.json")
    KnownModels(file).put("claude", null, models, efforts)
    val words = Regex("[A-Za-z][A-Za-z0-9.-]*").findAll(Files.readString(file)).map { it.value }.toSet()
    assertEquals(setOf("agents", "claude", "models", "efforts", "id", "label", "fable-5-2", "Fable", "opus-5-5", "Opus", "low", "Low", "xhigh", "Xhigh"), words - setOf("5.2", "5.5"))
  }

  @Test
  fun `a file that cannot be read is no entries, and the next list replaces it whole`() = withTempHome { home ->
    val file = home.resolve("agent-models.json")
    Files.writeString(file, "{ not json")
    val kept = KnownModels(file)
    assertNull(kept.of("claude", null))
    kept.put("claude", null, models, efforts)
    assertEquals(Known(models, efforts), KnownModels(file).of("claude", null))
    // A link in its place is not read through.
    val elsewhere = home.resolve("elsewhere.json")
    Files.move(file, elsewhere)
    Files.createSymbolicLink(file, elsewhere)
    assertNull(KnownModels(file).of("claude", null))
  }

  @Test
  fun `a name or an id that is no plain short text is not kept`() = withTempHome { home ->
    val file = home.resolve("agent-models.json")
    val kept = KnownModels(file)
    kept.put("claude", null, listOf(ModelChoice("ok", "Fine"), ModelChoice(" ", "No id"), ModelChoice("x".repeat(400), "Too long"), ModelChoice("line", "two\nlines")), emptyList())
    assertEquals(Known(listOf(ModelChoice("ok", "Fine"), ModelChoice("line", "two lines")), emptyList()), kept.of("claude", null))
  }

  @Test
  fun `a session keeps what its agent listed when it starts`() = withTempHome { home ->
    agentTest { background ->
      val kept = KnownModels(home.resolve("agent-models.json"))
      val store = ThreadStore()
      val id = store.create("/tmp", "replay", null, "New thread").id
      val session = ThreadSession(id, store, AgentDefinitions.replay, background, knownModels = kept)
      assertNull(kept.of("replay", null))
      session.send("count")
      assertTrue(session.models.value.isNotEmpty())
      assertEquals(session.models.value, kept.of("replay", null)?.models)
      assertEquals(session.efforts.value, kept.of("replay", null)?.efforts)
    }
  }

  @Test
  fun `a session keeps the list that its agent settles on after the start, with the agent's own model`() = withTempHome { home ->
    agentTest { background ->
      val kept = KnownModels(home.resolve("agent-models.json"))
      val store = ThreadStore()
      val id = store.create("/tmp", "later", null, "New thread").id
      val later = AgentDefinition("later", "Later") { scope -> j3.agents.replay.ReplayAgent.connect(scope, shape = j3.agents.replay.ReplayShape.ONE_MODEL_THEN_LIST) }
      val session = ThreadSession(id, store, later, background, knownModels = kept)
      session.send("count")
      kotlinx.coroutines.withTimeout(10_000) { while (session.models.value.size < 2) kotlinx.coroutines.delay(20) }
      assertEquals(listOf(j3.agents.replay.ReplayAgent.FAST, j3.agents.replay.ReplayAgent.SLOW), session.models.value.map { it.id })
      val known = kotlinx.coroutines.withTimeout(10_000) { var k = kept.of("later", null); while (k?.models?.size != 2) { kotlinx.coroutines.delay(20); k = kept.of("later", null) }; k }
      assertEquals(j3.agents.replay.ReplayAgent.FAST, known.current)
    }
  }

  @Test
  fun `a model that leaves the list keeps its name, and the agent's own model is kept`() = withTempHome { home ->
    val file = home.resolve("agent-models.json")
    KnownModels(file).put("codex", null, models, efforts, current = "opus-5-5")
    KnownModels(file).put("codex", null, models.drop(1), efforts, current = "opus-5-5")
    val known = KnownModels(file).of("codex", null)!!
    assertEquals("opus-5-5", known.current)
    assertEquals(listOf(ModelChoice("fable-5-2", "Fable 5.2")), known.dropped)
    // Back in the list: no longer among those that left.
    KnownModels(file).put("codex", null, models, efforts)
    assertEquals(emptyList<ModelChoice>(), KnownModels(file).of("codex", null)!!.dropped)
  }

  @Test
  fun `Codex on bcbf119 - a list that became empty keeps the names of the models that left it`() = withTempHome { home ->
    val file = home.resolve("agent-models.json")
    KnownModels(file).put("codex", null, models, efforts)
    KnownModels(file).put("codex", null, emptyList(), emptyList())
    val known = KnownModels(file).of("codex", null)!!
    assertEquals(emptyList<ModelChoice>(), known.models)
    assertEquals(models.map { it.id }.toSet(), known.dropped.map { it.id }.toSet())
  }

  @Test
  fun `a check of the models is noted with its time and the agent's version, and one that found none is told apart`() = withTempHome { home ->
    val file = home.resolve("agent-models.json")
    assertNull(KnownModels(file).lastCheck("codex"))
    KnownModels(file).put("codex", null, models, efforts)
    KnownModels(file).checked("codex", 1_000L, "0.175.0", listedNone = false)
    assertEquals(ModelCheckMark(1_000L, "0.175.0", listedNone = false), KnownModels(file).lastCheck("codex"))
    // A newer list keeps the mark of the check.
    KnownModels(file).put("codex", null, models.take(1), efforts)
    assertEquals(ModelCheckMark(1_000L, "0.175.0", listedNone = false), KnownModels(file).lastCheck("codex"))
    KnownModels(file).checked("antigravity", 2_000L, null, listedNone = true)
    assertEquals(ModelCheckMark(2_000L, null, listedNone = true), KnownModels(file).lastCheck("antigravity"))
    assertNull(KnownModels(file).of("antigravity", null))
  }

  @Test
  fun `a file that is there but cannot be read now is not written over by a list or by the mark of a check`() = withTempHome { home ->
    val file = home.resolve("agent-models.json")
    KnownModels(file).put("claude", null, models, efforts)
    val before = Files.readString(file)
    Files.setPosixFilePermissions(file, java.nio.file.attribute.PosixFilePermissions.fromString("---------"))
    try {
      KnownModels(file).put("codex", null, models, efforts)
      KnownModels(file).checked("codex", 1L, null, listedNone = false)
    }
    finally {
      Files.setPosixFilePermissions(file, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"))
    }
    assertEquals(before, Files.readString(file))
  }

  private fun row(id: String) = ModelChoice(id, id.uppercase())
  private val four = listOf(row("a-high"), row("a-low"), row("b-high"), row("b-low"))

  @Test
  fun `a listed check keeps the efforts and the agent's own model`() = withTempHome { home ->
    val kept = KnownModels(home.resolve("agent-models.json"))
    kept.put("antigravity", null, listOf(row("a-high"), row("a-low")), listOf(ModelChoice("low", "Low"), ModelChoice("high", "High")), current = "a-high")
    assertFalse(kept.putListed("antigravity", listOf(row("a-high"), row("a-low"), row("b-high"))))
    val known = kept.of("antigravity", null)!!
    assertEquals(listOf(row("a-high"), row("a-low"), row("b-high")), known.models)
    assertEquals(listOf(ModelChoice("low", "Low"), ModelChoice("high", "High")), known.efforts)
    assertEquals("a-high", known.current)
  }

  @Test
  fun `a listed check with no row that can be kept writes nothing`() = withTempHome { home ->
    val file = home.resolve("agent-models.json")
    val kept = KnownModels(file)
    kept.put("antigravity", null, listOf(row("a-high"), row("a-low")), listOf(ModelChoice("low", "Low")), current = "a-high")
    val before = Files.readString(file)
    val long = listOf(row("x".repeat(201)), row("y".repeat(201)))
    assertEquals(emptyList<ModelChoice>(), kept.keepable(long))
    assertFalse(KnownModels(file).putListed("antigravity", long))
    assertEquals(before, Files.readString(file))
  }

  @Test
  fun `a shorter list in the same run keeps the rows seen`() = withTempHome { home ->
    val file = home.resolve("agent-models.json")
    val kept = KnownModels(file)
    assertFalse(kept.putListed("antigravity", four))
    assertTrue(kept.putListed("antigravity", listOf(row("b-high"), row("a-low"))))
    assertEquals(listOf(row("b-high"), row("a-low"), row("a-high"), row("b-low")), kept.of("antigravity", null)?.models)
    // A list as long as the rows seen is taken as it is, and the file has exactly those rows.
    val again = listOf(row("c-1"), row("c-2"), row("c-3"), row("c-4"))
    assertFalse(kept.putListed("antigravity", again))
    assertEquals(again, KnownModels(file).of("antigravity", null)?.models)
  }

  @Test
  fun `rows a thread listed in this run count as seen`() = withTempHome { home ->
    val kept = KnownModels(home.resolve("agent-models.json"))
    kept.put("antigravity", null, four, emptyList())
    assertTrue(kept.putListed("antigravity", four.take(3)))
    assertEquals(four, kept.of("antigravity", null)?.models)
  }

  @Test
  fun `a new run takes the list as it is`() = withTempHome { home ->
    val file = home.resolve("agent-models.json")
    val first = KnownModels(file)
    first.putListed("antigravity", four)
    assertTrue(first.putListed("antigravity", four.take(2)))
    val next = KnownModels(file)
    assertFalse(next.putListed("antigravity", four.take(2)))
    val known = next.of("antigravity", null)!!
    assertEquals(four.take(2), known.models)
    assertEquals(four.drop(2).toSet(), known.dropped.toSet())
  }

  @Test
  fun `a model that left the list is dropped from current`() = withTempHome { home ->
    val file = home.resolve("agent-models.json")
    KnownModels(file).put("antigravity", null, four, emptyList(), current = "b-low")
    val next = KnownModels(file)
    next.putListed("antigravity", four.take(2))
    assertNull(next.of("antigravity", null)?.current)
  }

  @Test
  fun `an agent added by the user is never listed this way`() = withTempHome { home ->
    val file = home.resolve("agent-models.json")
    val kept = KnownModels(file)
    val command = listOf("/opt/agent/bin/agent")
    kept.put("custom-1", command, models, efforts)
    kept.putListed("custom-1", four)
    assertEquals(Known(models, efforts), KnownModels(file).of("custom-1", command))
    assertFalse(Files.readString(file).contains("a-high") && Files.readString(file).substringAfter("\"custom\"").contains("a-high"))
  }

  @Test
  fun `a list that could not be kept still says it was short`() = withTempHome { home ->
    val file = home.resolve("agent-models.json")
    val kept = KnownModels(file)
    kept.putListed("antigravity", four)
    val before = Files.readString(file)
    Files.setPosixFilePermissions(file, java.nio.file.attribute.PosixFilePermissions.fromString("---------"))
    try {
      assertTrue(kept.putListed("antigravity", four.take(2)))
    }
    finally {
      Files.setPosixFilePermissions(file, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"))
    }
    assertEquals(before, Files.readString(file))
    // The rows seen are left as they were: the next short list is still short.
    assertTrue(kept.putListed("antigravity", four.take(2)))
  }
}
