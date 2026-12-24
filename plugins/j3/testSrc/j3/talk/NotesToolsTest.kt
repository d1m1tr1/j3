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

    fun addNote(section: String, line: String, requestId: String? = null): JsonObject {
      val args = buildJsonObject {
        put("section", section)
        put("line", line)
        if (requestId != null) put("request_id", requestId)
      }
      return talk.notes(talk.facts(id)!!, TOOL_ADD_NOTE, args, generation)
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

  @Test
  fun addNoteAppendsLineAndReturnsMaskedLastThreeLines() = scenario {
    assertTrue(TOOL_ADD_NOTE in talk.tools(talk.facts(id)!!))
    val secretLine = "- Bearer hidden-secret-value"
    Files.writeString(file, initial.replace("- Check", "$secretLine\n- Line 2\n- Line 3"))
    val added = success(addNote("Open", "- Line 4"))
    assertEquals(JsonPrimitive(true), added["added"])
    assertEquals(revision(), added.getValue("revision").jsonPrimitive.content)
    assertEquals(listOf("- Line 2", "- Line 3", "- Line 4"), added.getValue("last_lines").jsonArray.map { it.jsonPrimitive.content })

    Files.writeString(file, initial.replace("- Check", secretLine))
    val masked = success(addNote("Open", "- Safe line"))
    val lines = masked.getValue("last_lines").jsonArray.map { it.jsonPrimitive.content }
    assertEquals(2, lines.size)
    assertFalse(lines.any { "hidden-secret-value" in it }, lines.toString())
    assertEquals("- Safe line", lines.last())
    assertEquals(1, lastEdit())

    // Multiline credential spanning the last-3-lines cutoff is masked before slicing.
    val multilineKey = "-----BEGIN PRIVATE KEY-----\nSECRET_BODY_LINE_1\nSECRET_BODY_LINE_2\n-----END PRIVATE KEY-----"
    Files.writeString(file, initial.replace("- Check", multilineKey))
    val afterKey = success(addNote("Open", "- After key"))
    val keyLines = afterKey.getValue("last_lines").jsonArray.map { it.jsonPrimitive.content }
    assertFalse(keyLines.any { "SECRET_BODY" in it }, keyLines.toString())
  }

  @Test
  fun addNoteRetriesOnConcurrentSaveAndReportsExhaustion() = scenario {
    val newer = initial.replace("- First", "- User decision")
    var approvals = 0
    approve = {
      approvals++
      Files.writeString(file, newer)
      true
    }
    val added = success(addNote("Open", "- After concurrent edit"))
    assertEquals(JsonPrimitive(true), added["added"])
    assertEquals(1, approvals)
    val content = Files.readString(file)
    assertTrue("- User decision" in content)
    assertTrue("- After concurrent edit" in content)

    // Exhaust retries by changing the file on every save check.
    val requests = LinkedHashMap<String, AddNoteRecord>()
    val thread = store.get(id)!!
    var flips = 0
    val localFile = j3.checkpoints.jdkFileSystem().getPath(file.toString())
    val exhausted = addNoteCall(
      thread, localFile,
      buildJsonObject { put("section", "Open"); put("line", "- Never lands") },
      mask = { it }, requests = requests,
      valid = {
        flips++
        Files.writeString(file, initial.replace("- First", "- Flip $flips"))
        true
      },
      busy = { false }, approve = { _, _, _ -> true }, changed = {},
    )
    denied(exhausted)
    assertTrue("The notes keep changing. Try again." in exhausted.toString(), exhausted.toString())
  }

  @Test
  fun addNoteRespectsModesBusySecretsHeadingsFencesSizeAndRequestId() = scenario {
    // Busy editor
    busy = true
    val busyReply = addNote("Open", "- While typing")
    denied(busyReply)
    assertTrue("Wait and try again." in busyReply.toString(), busyReply.toString())
    busy = false

    // Plan and review refused
    store.update(id) { it.copy(permissionMode = PermissionMode.PLAN) }
    denied(addNote("Open", "- In plan"))
    store.update(id) { it.copy(permissionMode = PermissionMode.FULL_ACCESS, reviewOf = j3.review.ReviewOf("other", "Other", "note")) }
    denied(addNote("Open", "- In review"))
    store.update(id) { it.copy(reviewOf = null) }

    // Approval skipped in Full access / Auto-accept edits
    approve = { error("Unexpected approval") }
    for (mode in listOf(PermissionMode.AUTO_ACCEPT_EDITS, PermissionMode.FULL_ACCESS)) {
      store.update(id) { it.copy(permissionMode = mode) }
      success(addNote("Done", "- $mode"))
    }
    store.update(id) { it.copy(permissionMode = PermissionMode.SUPERVISED) }
    approve = { false }
    denied(addNote("Done", "- Denied"))
    approve = { true }

    // Secret refusal
    val secretReply = addNote("Open", "- ghp_newleak0123456789abcdefghij")
    denied(secretReply)
    assertTrue("secret" in secretReply.toString(), secretReply.toString())

    // Heading, open code fence, too long, control chars, multiline
    denied(addNote("Open", "## Fake heading"))
    denied(addNote("Open", "```kotlin"))
    denied(addNote("Open", "a".repeat(ADD_NOTE_LIMIT + 1)))
    denied(addNote("Open", "- line 1\n- line 2"))

    // Missing four headings
    val savedOriginal = Files.readString(file)
    Files.writeString(file, "## Decisions\n- Only one\n")
    val missingHeadings = addNote("Decisions", "- Another")
    denied(missingHeadings)
    assertTrue("four original headings" in missingHeadings.toString(), missingHeadings.toString())

    // Open code block in file
    Files.writeString(file, savedOriginal.replace("- Check", "```kotlin\nval x = 1"))
    denied(addNote("Open", "- Inside fence"))

    // 1 MiB limit
    Files.writeString(file, savedOriginal.replace("- Check", "x".repeat(j3.threads.NOTES_MAX_BYTES - 10)))
    denied(addNote("Open", "- Over limit"))

    // Restore and test request_id idempotency & conflict
    Files.writeString(file, savedOriginal)
    val first = success(addNote("Decisions", "- Once only", requestId = "req_1"))
    val replay = success(addNote("Decisions", "- Once only", requestId = "req_1"))
    assertEquals(first, replay)
    assertEquals(1, Files.readString(file).split("- Once only").size - 1)
    denied(addNote("Decisions", "- Different content", requestId = "req_1"))
    denied(addNote("Open", "- Once only", requestId = "req_1"))
    denied(addNote("Decisions", "- Bad id", requestId = "bad id!"))
  }

  @Test
  fun addNoteWorksOverRealToolServerSocket() = scenario {
    val socket = talkSocket(home, id)
    val secret = j3.talk.newSecret()
    val thread = store.get(id)!!
    store.update(id) { it.copy(permissionMode = PermissionMode.FULL_ACCESS) }
    val handle = talk.toolsFor(thread)!!
    val channel = java.nio.channels.SocketChannel.open(java.net.StandardProtocolFamily.UNIX).apply {
      connect(java.net.UnixDomainSocketAddress.of(socket))
    }
    try {
      val reader = java.io.BufferedReader(java.io.InputStreamReader(java.nio.channels.Channels.newInputStream(channel), Charsets.UTF_8))
      val writer = java.nio.channels.Channels.newOutputStream(channel)
      fun send(line: String) { writer.write((line + "\n").toByteArray()); writer.flush() }
      val sessionSecret = handle.env.getValue(TALK_SECRET_ENV)
      send(sessionSecret)
      send("""{"jsonrpc":"2.0","id":1,"method":"initialize"}""")
      reader.readLine()
      send("""{"jsonrpc":"2.0","id":2,"method":"tools/list"}""")
      val list = Json.parseToJsonElement(reader.readLine()).jsonObject
      val names = list.getValue("result").jsonObject.getValue("tools").jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content }
      assertTrue(TOOL_ADD_NOTE in names, names.toString())
      send("""{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"$TOOL_ADD_NOTE","arguments":{"section":"Decisions","line":"- Via socket","request_id":"sock-1"}}}""")
      val callReply = Json.parseToJsonElement(reader.readLine()).jsonObject.getValue("result").jsonObject
      assertEquals(JsonPrimitive(true), success(callReply)["added"])
      assertTrue("- Via socket" in Files.readString(file))
      // Active session secret is refused by add_note
      send("""{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"$TOOL_ADD_NOTE","arguments":{"section":"Decisions","line":"- $sessionSecret"}}}""")
      val secretCallReply = Json.parseToJsonElement(reader.readLine()).jsonObject.getValue("result").jsonObject
      denied(secretCallReply)
      assertTrue(secret.length >= 32)
    }
    finally {
      channel.close()
    }
    // Reconnect with a new socket generation: retrying the same request_id must NOT duplicate the note.
    val renewed = talk.toolsFor(store.get(id)!!)!!
    val ch2 = java.nio.channels.SocketChannel.open(java.net.StandardProtocolFamily.UNIX).apply {
      connect(java.net.UnixDomainSocketAddress.of(socket))
    }
    try {
      val reader = java.io.BufferedReader(java.io.InputStreamReader(java.nio.channels.Channels.newInputStream(ch2), Charsets.UTF_8))
      val writer = java.nio.channels.Channels.newOutputStream(ch2)
      fun send(line: String) { writer.write((line + "\n").toByteArray()); writer.flush() }
      send(renewed.env.getValue(TALK_SECRET_ENV))
      send("""{"jsonrpc":"2.0","id":5,"method":"tools/call","params":{"name":"$TOOL_ADD_NOTE","arguments":{"section":"Decisions","line":"- Via socket","request_id":"sock-1"}}}""")
      val retryReply = Json.parseToJsonElement(reader.readLine()).jsonObject.getValue("result").jsonObject
      assertEquals(JsonPrimitive(true), success(retryReply)["added"])
      assertEquals(1, Files.readString(file).split("- Via socket").size - 1)
    }
    finally {
      ch2.close()
    }
  }

  @Test
  fun toolsListReflectsPlanReviewAndRewind() = scenario {
    store.update(id) { it.copy(permissionMode = PermissionMode.PLAN) }
    val planTools = talk.tools(talk.facts(id)!!)
    assertTrue(TOOL_READ_NOTES in planTools)
    assertFalse(TOOL_ADD_NOTE in planTools)
    assertFalse(TOOL_UPDATE_NOTES in planTools)

    store.update(id) { it.copy(permissionMode = PermissionMode.FULL_ACCESS, reviewOf = j3.review.ReviewOf("other", "Other", "note")) }
    val reviewTools = talk.tools(talk.facts(id)!!)
    assertTrue(TOOL_READ_NOTES in reviewTools)
    assertFalse(TOOL_ADD_NOTE in reviewTools)
    assertFalse(TOOL_UPDATE_NOTES in reviewTools)

    store.update(id) { it.copy(reviewOf = null) }
    store.append(id, TranscriptItem.Cut("cut", "t1-u", 42))
    val rewoundTools = talk.tools(talk.facts(id)!!)
    assertFalse(TOOL_READ_NOTES in rewoundTools)
    assertFalse(TOOL_ADD_NOTE in rewoundTools)
    assertFalse(TOOL_UPDATE_NOTES in rewoundTools)
  }

  @Test
  fun addNoteDoesNotHoldRequestLockWhileWaitingForApproval() = scenario {
    val requests = LinkedHashMap<String, AddNoteRecord>()
    val thread = store.get(id)!!
    val localFile = j3.checkpoints.jdkFileSystem().getPath(file.toString())
    val entered = java.util.concurrent.CountDownLatch(1)
    val release = java.util.concurrent.CountDownLatch(1)
    val first = java.util.concurrent.CompletableFuture.supplyAsync {
      addNoteCall(
        thread, localFile,
        buildJsonObject { put("section", "Open"); put("line", "- First waiting") },
        mask = { it }, requests = requests,
        valid = { true }, busy = { false },
        approve = { _, _, _ ->
          entered.countDown()
          release.await(5, java.util.concurrent.TimeUnit.SECONDS)
        },
        changed = {},
      )
    }
    assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS))
    // Must be able to acquire the requests monitor immediately while first call waits for approval.
    val second = java.util.concurrent.CompletableFuture.supplyAsync {
      synchronized(requests) { "acquired" }
    }
    assertEquals("acquired", second.get(2, java.util.concurrent.TimeUnit.SECONDS))
    release.countDown()
    assertEquals(JsonPrimitive(true), success(first.get(5, java.util.concurrent.TimeUnit.SECONDS))["added"])
  }
}
