package j3.talk

import j3.checkpoints.jdkFileSystem
import j3.permissions.PermissionMode
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.threads.notesChangedIn
import j3.withHome
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

@OptIn(ExperimentalPathApi::class)
class NotesToolsTest {
  private val home = Files.createTempDirectory(Path.of("/tmp"), "j3t")
  private val initial = "## Decisions\n- First\n## Rules given\n- Local only\n## Open\n- Check\n## Done\n- Started\n"
  private var busy = false
  private var approve: () -> Boolean = { true }

  @AfterEach
  fun after() {
    home.deleteRecursively()
  }

  private fun success(reply: JsonObject): JsonObject {
    assertEquals(JsonPrimitive(false), reply["isError"], reply.toString())
    val text = reply.getValue("content").jsonArray.single().jsonObject.getValue("text").jsonPrimitive.content
    return Json.parseToJsonElement(text).jsonObject
  }

  private fun denied(reply: JsonObject) {
    assertEquals(JsonPrimitive(true), reply["isError"], reply.toString())
  }

  private inner class Fixture(val store: ThreadStore, val talk: TalkService) {
    val id = store.create("/p", "worker", null, "Current").id
    val file = store.notesFile(id)
    val generation: Long

    init {
      val thread = store.update(id) { it.copy(state = ThreadState.WORKING, turnStartedAt = 10L) }
      store.append(id, TranscriptItem.UserMessage("t1-u", "Check the picker"))
      check(store.makeNotes(id, initial))
      checkNotNull(talk.toolsFor(thread))
      generation = talk.generationOf(id)!!
    }

    fun read(args: JsonObject = JsonObject(emptyMap())) = talk.notes(talk.facts(id)!!, TOOL_READ_NOTES, args, generation)

    fun revision() = success(read()).getValue("revision").jsonPrimitive.content

    fun update(revision: String, text: String, append: Boolean = false): JsonObject {
      val args = buildJsonObject {
        put("section", "Open")
        put("expected_revision", revision)
        put("text", text)
        if (append) put("append", true)
      }
      return talk.notes(talk.facts(id)!!, TOOL_UPDATE_NOTES, args, generation)
    }

    fun lastEdit() = notesChangedIn(store.transcript(id), file.toString())
  }

  private fun scenario(block: Fixture.() -> Unit) = withHome(home.toString()) {
    val store = ThreadStore(jdkFileSystem().getPath(home.toString(), "threads"))
    TalkService(
      store, home, { it }, { _, _, _, _, _ -> error("No messages") }, levels = { Level.OFF }, browserTurn = { 1L },
      notesEnabled = true, notesBusy = { busy }, approveNotes = { _, _, _, _, _ -> approve() }, isScratch = { false },
    ).use { talk -> Fixture(store, talk).block() }
  }

  @Test
  fun notesUseTheCurrentThreadEvenWhenMessagingIsOff() = scenario {
    val tools = talk.tools(talk.facts(id)!!)
    assertTrue(TOOL_READ_NOTES in tools && TOOL_UPDATE_NOTES in tools)
    assertFalse(TOOL_READ in tools)
    val other = store.create("/p", "worker", null, "Other")
    denied(read(buildJsonObject { put("id", other.id) }))
    val snapshot = success(read())
    assertEquals(JsonPrimitive("- Check"), snapshot.getValue("sections").jsonObject["Open"])
    val before = snapshot.getValue("revision").jsonPrimitive.content
    assertEquals(JsonPrimitive(false), success(update(before, "- Check"))["changed"])
    assertNull(lastEdit())
    val saved = success(update(before, "- Review"))
    assertEquals(JsonPrimitive(true), saved["changed"])
    assertNotEquals(snapshot["revision"], saved["revision"])
    assertEquals(revision(), saved.getValue("revision").jsonPrimitive.content)
    assertEquals(1, lastEdit())
    denied(update(before, "- Stale"))
    assertEquals(initial.replace("- Check", "- Review"), Files.readString(file))
    success(update(revision(), "- Another", append = true))
    assertEquals(initial.replace("- Check", "- Review\n- Another"), Files.readString(file))
  }

  @Test
  fun maskedTextIsNeverReplacedAndLongSectionsCanStillGrow() = scenario {
    val secret = "Bearer private-value"
    Files.writeString(file, initial.replace("- Check", secret))
    val masked = success(read())
    assertEquals(JsonPrimitive(true), masked["redacted"])
    assertFalse("private-value" in masked.toString())
    denied(update(revision(), "- Replace"))
    denied(update(revision(), secret, append = true))
    success(update(revision(), "- Safe", append = true))
    assertTrue("$secret\n- Safe" in Files.readString(file))

    val long = "word ".repeat(819) + "📝" + "text ".repeat(NOTES_EDIT_LIMIT / 5 + 1)
    Files.writeString(file, initial.replace("- Check", long))
    val first = success(read())
    val offset = first.getValue("nextOffset").jsonObject.getValue("Open")
    assertEquals(JsonPrimitive(4095), offset)
    val more = success(read(buildJsonObject { put("section", "Open"); put("offset", offset) }))
    assertTrue(more.getValue("sections").jsonObject.getValue("Open").jsonPrimitive.content.startsWith("📝"))
    denied(update(revision(), "- Replace"))
    success(update(revision(), "- Safe", append = true))
    assertTrue("$long\n- Safe" in Files.readString(file))
  }

  @Test
  fun editModesCanSaveWithoutAsking() = scenario {
    approve = { error("Unexpected approval") }
    for (mode in listOf(PermissionMode.AUTO_ACCEPT_EDITS, PermissionMode.FULL_ACCESS)) {
      store.update(id) { it.copy(permissionMode = mode) }
      success(update(revision(), "- $mode"))
      assertTrue("- $mode" in Files.readString(file))
    }
  }

  @Test
  fun dirtyEditorDenialAndPlanModeKeepTheOriginalFile() = scenario {
    val before = revision()
    busy = true
    denied(update(before, "- Replaced"))
    busy = false
    approve = { false }
    denied(update(before, "- Replaced"))
    approve = { true }
    store.update(id) { it.copy(permissionMode = PermissionMode.PLAN) }
    denied(update(before, "- Replaced"))
    assertEquals(initial, Files.readString(file))
    assertNull(lastEdit())
  }

  @Test
  fun aUserSaveDuringApprovalWins() = scenario {
    val before = revision()
    val newer = initial.replace("- First", "- My decision")
    approve = {
      Files.writeString(file, newer)
      true
    }
    denied(update(before, "- Replaced"))
    assertEquals(newer, Files.readString(file))
    assertNotEquals(before, revision())
    assertNull(lastEdit())
  }

  @Test
  fun aReplacedSessionCannotReadOrWriteNotes() = scenario {
    val before = revision()
    checkNotNull(talk.toolsFor(store.get(id)!!))
    denied(read())
    denied(update(before, "- Replaced"))
    assertEquals(initial, Files.readString(file))
    assertNull(lastEdit())
  }

  @Test
  fun aLinkCannotRedirectAnUpdate() = scenario {
    val before = revision()
    val other = file.resolveSibling("other.md")
    Files.move(file, other)
    Files.createSymbolicLink(file, other)
    denied(read())
    denied(update(before, "- Replaced"))
    assertTrue(Files.isSymbolicLink(file))
    assertEquals(initial, Files.readString(other))
    assertNull(lastEdit())
  }

  @Test
  fun rewindHidesNotesThatMayIncludeLaterWork() = scenario {
    val before = revision()
    store.append(id, TranscriptItem.Cut("cut", "t1-u", 42))
    denied(read())
    denied(update(before, "- Replaced"))
    assertEquals(initial, Files.readString(file))
    assertNull(lastEdit())
  }

  @Test
  fun readNotesMasksKeysAuthorizationAndTokenShapes() = scenario {
    val leaks = listOf("- API_KEY=leak-one", "- Authorization: Basic leak-two", "- ghp_leakthree0123456789abcdefghij",
                       "- sk-proj-leakfour0123456789", "- AKIALEAKFIVE01234567")
    Files.writeString(file, initial.replace("- Check", leaks.joinToString("\n")))
    val masked = success(read())
    assertEquals(JsonPrimitive(true), masked["redacted"])
    assertFalse("leak" in masked.toString() || "LEAK" in masked.toString(), masked.toString())
    denied(update(revision(), "- ghp_newleak0123456789abcdefghij", append = true))
  }
}
