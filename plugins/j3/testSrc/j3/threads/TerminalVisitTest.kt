package j3.threads

import j3.withTempHome
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions

/** A thread that goes on in the agent's own terminal program, in the thread's record (#30). */
class TerminalVisitTest {
  private val visit = TerminalVisit("v1", "claude", "s1", cursor = "read:v1:x", lastMessageId = "m2", checkpoint = 4, startedAt = 100, state = VisitState.IN_TERMINAL)

  private fun thread(store: ThreadStore, session: String? = "s1"): String =
    store.create("/repo", "claude", null, "First").id.also { id -> store.update(id) { it.copy(sessionId = session) } }

  private fun file(store: ThreadStore, id: String): Path = store.notesFile(id).resolveSibling("thread.json")

  private fun record(store: ThreadStore, id: String): JsonObject = Json.parseToJsonElement(Files.readString(file(store, id))).jsonObject

  @Test
  fun `a visit is on the disk when it has begun, with all that the return needs`() = withTempHome {
    val store = ThreadStore()
    val id = thread(store)
    assertTrue(store.beginVisit(id, visit))
    assertEquals(visit, store.get(id)!!.visit)
    val written = record(store, id)["visit"]!!.jsonObject
    assertEquals(mapOf("id" to "v1", "agentId" to "claude", "sessionId" to "s1", "cursor" to "read:v1:x", "lastMessageId" to "m2", "checkpoint" to "4", "startedAt" to "100", "state" to "IN_TERMINAL"),
                 written.mapValues { it.value.jsonPrimitive.content })
  }

  @Test
  fun `a visit begins in the terminal, whatever it was made with, so that its end is noted`() = withTempHome {
    val store = ThreadStore()
    val id = thread(store)
    assertTrue(store.beginVisit(id, TerminalVisit("v1", "claude", "s1", startedAt = 100, endedAt = 7)))
    assertEquals(TerminalVisit("v1", "claude", "s1", startedAt = 100, state = VisitState.IN_TERMINAL), store.get(id)!!.visit)
    assertTrue(store.visitReturns(id, "v1", 500))
    assertEquals(500, store.get(id)!!.visit!!.endedAt)
  }

  @Test
  fun `a visit begins once, and only for the session that the thread has`() = withTempHome {
    val store = ThreadStore()
    val id = thread(store)
    assertFalse(store.beginVisit(id, visit.copy(sessionId = "s2")))
    assertFalse(store.beginVisit(id, visit.copy(agentId = "codex")))
    assertNull(store.get(id)!!.visit)
    assertTrue(store.beginVisit(id, visit))
    assertFalse(store.beginVisit(id, visit.copy(id = "v2")))
    assertEquals("v1", store.get(id)!!.visit!!.id)
    assertFalse(store.beginVisit("00000000-0000-0000-0000-000000000000", visit))
  }

  @Test
  fun `a visit that the disk refuses has not begun`() = withTempHome {
    val store = ThreadStore()
    val id = thread(store)
    val folder = file(store, id).parent
    Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("r-xr-xr-x"))
    try {
      assertFalse(store.beginVisit(id, visit))
      assertNull(store.get(id)!!.visit)
    }
    finally {
      Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwx------"))
    }
    assertTrue(store.beginVisit(id, visit))
  }

  @Test
  fun `the end of the terminal is noted once, and the return can fail, be tried again and be over`() = withTempHome {
    val store = ThreadStore()
    val id = thread(store)
    store.beginVisit(id, visit)
    // Nothing failed yet, and no other visit is meant.
    assertFalse(store.visitCannotReturn(id, "v1"))
    assertFalse(store.visitBack(id, "v1"))
    assertFalse(store.visitReturns(id, "v0", 500))
    assertTrue(store.visitReturns(id, "v1", 500))
    assertEquals(visit.copy(state = VisitState.RETURNING, endedAt = 500), store.get(id)!!.visit)
    // The end is said by the program and by the closed tab: the first one counts.
    assertFalse(store.visitReturns(id, "v1", 900))
    assertTrue(store.get(id)!!.away)
    assertTrue(store.visitBack(id, "v1"))
    assertFalse(store.get(id)!!.away)
    assertFalse(store.visitReturns(id, "v1", 900))
    assertTrue(store.visitCannotReturn(id, "v1", elsewhere = true))
    assertEquals(visit.copy(state = VisitState.CANNOT_RETURN, endedAt = 500, elsewhere = true), store.get(id)!!.visit)
    assertTrue(store.get(id)!!.away)
    assertTrue(store.visitBack(id, "v1"))
    assertEquals(visit.copy(state = VisitState.BACK, endedAt = 500), store.get(id)!!.visit)
    // It is being tried again: nobody gives it up now.
    assertFalse(store.endVisit(id, "v1") { it.copy(title = "Too late") })
    assertEquals(visit.copy(state = VisitState.BACK, endedAt = 500), store.get(id)!!.visit)
    assertTrue(store.visitCannotReturn(id, "v1"))
    assertFalse(store.endVisit(id, "v0"))
    assertTrue(store.endVisit(id, "v1") { it.copy(title = "Back") })
    assertNull(store.get(id)!!.visit)
    assertEquals("Back", store.get(id)!!.title)
    assertFalse("visit" in record(store, id))
    // Over once: a second return adds nothing.
    assertFalse(store.endVisit(id, "v1") { it.copy(title = "Twice") })
    assertEquals("Back", store.get(id)!!.title)
  }

  @Test
  fun `after a restart a visit whose program ran is a return, and one that waits for the user waits on`() = withTempHome {
    val store = ThreadStore()
    val away = thread(store)
    val failed = thread(store)
    val plain = thread(store)
    store.beginVisit(away, visit)
    store.beginVisit(failed, visit)
    store.visitReturns(failed, "v1", 500)
    store.visitBack(failed, "v1")
    store.visitCannotReturn(failed, "v1", elsewhere = true)
    val back = thread(store)
    store.beginVisit(back, visit)
    store.visitReturns(back, "v1", 500)
    store.visitBack(back, "v1")
    val before = store.get(away)!!.updatedAt
    val again = ThreadStore()
    // When the terminal ended nobody saw.
    assertEquals(visit.copy(state = VisitState.RETURNING), again.get(away)!!.visit)
    assertEquals("RETURNING", record(again, away)["visit"]!!.jsonObject["state"]!!.jsonPrimitive.content)
    assertEquals(before, again.get(away)!!.updatedAt)
    assertEquals(visit.copy(state = VisitState.CANNOT_RETURN, endedAt = 500, elsewhere = true), again.get(failed)!!.visit)
    assertNull(again.get(plain)!!.visit)
    // Its line is written: only the next message is left of it.
    assertEquals(visit.copy(state = VisitState.BACK, endedAt = 500), again.get(back)!!.visit)
  }

  @Test
  fun `a thread that is back can go again, and a start that failed leaves it as it was`() = withTempHome {
    val store = ThreadStore()
    val id = thread(store)
    store.beginVisit(id, visit)
    store.visitReturns(id, "v1", 500)
    store.visitBack(id, "v1")
    val back = store.get(id)!!.visit
    assertTrue(store.beginVisit(id, visit.copy(id = "v2")))
    assertFalse(store.undoVisit(id, "v1", null))
    assertTrue(store.undoVisit(id, "v2", back))
    assertEquals(back, store.get(id)!!.visit)
  }

  @Test
  fun `a record without a visit reads and is written as before, and a state of a later version is a return`() = withTempHome {
    val store = ThreadStore()
    val id = thread(store)
    assertFalse("visit" in record(store, id))
    assertNull(ThreadStore().get(id)!!.visit)
    store.beginVisit(id, visit)
    val file = file(store, id)
    Files.writeString(file, Files.readString(file).replace("\"IN_TERMINAL\"", "\"SOMETHING_NEW\""))
    assertEquals(VisitState.RETURNING, ThreadStore().get(id)!!.visit!!.state)
  }
}
