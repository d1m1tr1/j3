package j3.threads

import j3.withTempHome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files

class ThreadListFileTest {
  private fun run(id: String) = RunRecord(id, "./bazel.cmd test", "/repo", "The tests", startedAt = 5)

  @Test
  fun `what is kept is read by another store`() = withTempHome {
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "First").id
    assertEquals(emptyList<RunRecord>(), ThreadRuns.read(store, id))
    ThreadRuns.change(store, id) { it + run("a") }
    ThreadRuns.change(store, id) { it + run("b").copy(exitCode = 1, endedAt = 9) }
    val read = ThreadRuns.read(ThreadStore(), id)
    assertEquals(listOf("a", "b"), read.map { it.id })
    assertEquals(1, read.last().exitCode)
  }

  @Test
  fun `a list with nothing in it leaves no file`() = withTempHome {
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "First").id
    ThreadRuns.change(store, id) { it + run("a") }
    val file = store.notesFile(id).resolveSibling("runs.json")
    assertTrue(Files.exists(file))
    ThreadRuns.change(store, id) { emptyList() }
    assertFalse(Files.exists(file))
  }

  @Test
  fun `a deleted thread gets no folder again`() = withTempHome {
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "First").id
    val folder = store.notesFile(id).parent
    store.delete(id)
    assertFalse(ThreadRuns.change(store, id) { it + run("a") })
    assertFalse(Files.exists(folder))
  }

  @Test
  fun `an entry of a later version is kept and the others are read`() = withTempHome {
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "First").id
    val file = store.notesFile(id).resolveSibling("runs.json")
    Files.writeString(file, """[{"later":1},{"id":"a","command":"c","folder":"/repo","title":"t","startedAt":1,"more":2}]""")
    assertEquals("a", ThreadRuns.read(store, id).single().id)
    ThreadRuns.change(store, id) { it + run("b") }
    assertEquals(listOf("a", "b"), ThreadRuns.read(store, id).map { it.id })
    assertTrue("\"later\":1" in Files.readString(file))
  }

  @Test
  fun `a file that cannot be read is put aside and not written over`() = withTempHome {
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "First").id
    val file = store.notesFile(id).resolveSibling("waiting-messages.json")
    Files.writeString(file, "[{\"id\":")
    assertEquals(emptyList<WaitingMessage>(), ThreadWaitingMessages.read(store, id))
    val message = WaitingMessage("m", "Read this.", fromId = "x", fromTitle = "Other", fromAgent = "Codex", fromProject = "/repo", queuedAt = 7)
    assertTrue(ThreadWaitingMessages.change(store, id) { it + message })
    assertEquals(listOf(message), ThreadWaitingMessages.read(store, id))
    assertEquals("[{\"id\":", Files.readString(file.resolveSibling("waiting-messages.json.unread")))
  }
}
