package j3.talk

import j3.threads.SelectionRef
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

class EditorToolsTest {
  private class Fixture(val root: Path) {
    val store = ThreadStore()
    val id = store.create(root.toString(), "agent", null, "Editor").id
    val file = Files.writeString(root.resolve("Code.kt"), "private text\r\nline two")
    val revision = checkNotNull(artifactStamp(root, file)).revision
    fun call(args: String, name: String = TOOL_SHOW_LOCATION, current: () -> Boolean = { true }) =
      editorCall(store, checkNotNull(store.get(id)), name, Json.parseToJsonElement(args).jsonObject, { it.replace("privateKey", "…") }, current)
    fun selections() = Json.parseToJsonElement(call("{}", TOOL_EDITOR_CONTEXT).getValue("content").jsonArray.single()
      .jsonObject.getValue("text").jsonPrimitive.content).jsonObject.getValue("selections").jsonArray
    fun offer(): TranscriptItem.Notice {
      val reply = call("""{"path":"Code.kt","start_line":1,"end_line":2,"expected_revision":"$revision"}""")
      assertFalse(reply.getValue("isError").jsonPrimitive.boolean, reply.toString())
      return store.transcript(id).last() as TranscriptItem.Notice
    }
  }

  private fun trial(block: Fixture.() -> Unit) = withTempHome { home ->
    Fixture(Files.createDirectory(home.resolve("work")).toRealPath()).block()
  }

  @Test
  fun onlySentRangesOfThisTurnAreShared() = trial {
    val sent = SelectionRef("Code.kt", 1, 2, revision, unsaved = true)
    store.append(id, TranscriptItem.UserMessage("u", "this", selections = listOf(sent, sent.copy(path = "privateKey.kt"))))
    val row = selections().single().jsonObject
    assertFalse("private text" in row.toString())
    assertTrue(row.getValue("unsaved").jsonPrimitive.boolean)
    assertEquals(revision, row.getValue("revision").jsonPrimitive.content)
    assertFalse(row.getValue("stale").jsonPrimitive.boolean)
    Files.writeString(file, "different")
    assertTrue(selections().single().jsonObject.getValue("stale").jsonPrimitive.boolean)
    store.append(id, TranscriptItem.UserMessage("next", "another question"))
    assertTrue(selections().isEmpty())
  }

  @Test
  fun aChangedOrReplacedFileInvalidatesTheOffer() = trial {
    val notice = offer()
    assertEquals(SelectionRef("Code.kt", 1, 2), shownLocation(store, id, notice))
    Files.move(file, root.resolve("moved"))
    Files.writeString(file, "private text\r\nline two")
    assertNull(shownLocation(store, id, notice))
    val retry = call("""{"path":"Code.kt","start_line":1,"expected_revision":"$revision"}""")
    assertTrue(retry.getValue("isError").jsonPrimitive.boolean)
  }

  @Test
  fun aRewindOrASwitchedCheckoutInvalidatesTheOffer() = trial {
    val notice = offer()
    val other = Files.createDirectory(root.resolve("worktree"))
    Files.copy(file, other.resolve("Code.kt"))
    store.update(id) { it.copy(worktreePath = other.toString()) }
    assertNull(shownLocation(store, id, notice))
    store.update(id) { it.copy(worktreePath = null) }
    store.append(id, TranscriptItem.Cut("undo", notice.key, 20))
    assertNull(shownLocation(store, id, notice))
  }

  @Test
  fun aDiffOfferTracksOnlyItsMatchingEditAndADiagramRequiresItsOriginalFile() = trial {
    val diff = j3.agents.FileDiff(file.toString(), "before", Files.readString(file))
    val edit = TranscriptItem.ToolCall("edit", "Edit", "edit", j3.agents.ToolStatus.DONE, diff = diff)
    store.append(id, edit)
    assertFalse(call("""{"path":"Code.kt","view":"diff"}""").getValue("isError").jsonPrimitive.boolean)
    val offer = store.transcript(id).last() as TranscriptItem.Notice
    assertEquals(diff, shownDiff(store, id, offer))
    store.append(id, edit.copy(key = "newer"))
    assertNull(shownDiff(store, id, offer))
    val diagram = Files.writeString(root.resolve("flow.mmd"), "graph LR\n A --> B")
    assertFalse(call("""{"path":"flow.mmd","view":"diagram"}""").getValue("isError").jsonPrimitive.boolean)
    val link = store.transcript(id).last() as TranscriptItem.Notice
    assertEquals("flow.mmd", shownLocation(store, id, link)?.path)
    Files.delete(diagram)
    assertNull(shownLocation(store, id, link))
  }

  @Test
  fun noActionForInvalidFilesRangesOrARevokedCall() = trial {
    Files.write(root.resolve("data"), byteArrayOf(1, 0, 3))
    runCatching { Files.createSymbolicLink(root.resolve("link"), file) }
    for (path in listOf("data", "link", "privateKey.kt", ".git/config", "../Code.kt", "/Code.kt")) {
      assertTrue(call("""{"path":"$path","start_line":1}""").getValue("isError").jsonPrimitive.boolean)
    }
    assertTrue(call("""{"path":"Code.kt","start_line":3}""").getValue("isError").jsonPrimitive.boolean)
    var valid = true
    val result = call("""{"path":"Code.kt","start_line":1}""") { valid.also { valid = false } }
    assertTrue(result.getValue("isError").jsonPrimitive.boolean)
    assertTrue(store.transcript(id).isEmpty())
  }
}
