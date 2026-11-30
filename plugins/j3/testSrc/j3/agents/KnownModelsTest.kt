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
    assertEquals(Known(listOf(ModelChoice("sonnet-5-5", "Sonnet 5.5")), emptyList()), KnownModels(file).of("claude", null))
    assertEquals(Known(listOf(ModelChoice("g", "GPT")), emptyList()), KnownModels(file).of("codex", null))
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
      assertEquals(Known(session.models.value, session.efforts.value), kept.of("replay", null))
    }
  }
}
