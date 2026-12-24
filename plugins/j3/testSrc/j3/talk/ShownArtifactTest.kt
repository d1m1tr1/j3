package j3.talk

import j3.checkpoints.jdkFileSystem
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withHome
import j3.withTempHome
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

class ShownArtifactTest {
  @Test
  fun aSavedActionUsesTheIdAndRejectsAStaleFile() = withTempHome {
    val store = ThreadStore()
    val root = Path.of("/repo").toAbsolutePath()
    val id = store.create(root.toString(), "replay", null, "First").id
    showArtifact(store, id, "file-1", "The\nboard")
    val restarted = ThreadStore()
    val notice = restarted.transcript(id).single() as TranscriptItem.Notice
    assertEquals("The board", notice.text)
    assertEquals("file-1", notice.artifactId)
    assertNull(notice.opens)
    assertNull(notice.link)

    var file: Path? = root.resolve("docs/board.html")
    fun target() = shownArtifact(restarted, id, notice) { _, owner, artifact ->
      assertEquals(id, owner)
      assertEquals("file-1", artifact)
      file
    }
    assertEquals(ShownArtifact(root.toString(), root.toString(), "docs/board.html"), target())
    file = root.resolveSibling("other/board.html")
    assertNull(target())
    file = root.resolve("docs/../../other/board.html")
    assertNull(target())
    file = null
    assertNull(target())
  }

  @Test
  fun removalAndRewindDisableTheActionBeforeAnyFileLookup() = withTempHome {
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "First").id
    showArtifact(store, id, "file-1", "Board")
    val notice = store.transcript(id).single() as TranscriptItem.Notice
    assertNull(shownArtifact(store, id, notice, removed = { setOf("/repo") }) { _, _, _ -> error("Removed") })
    store.append(id, TranscriptItem.Cut("cut", notice.key, 42))
    assertNull(shownArtifact(store, id, notice) { _, _, _ -> error("Hidden") })
  }

  private fun ok(reply: JsonObject): JsonObject {
    assertEquals(JsonPrimitive(false), reply["isError"], reply.toString())
    val text = reply.getValue("content").jsonArray.single().jsonObject.getValue("text").jsonPrimitive.content
    return Json.parseToJsonElement(text).jsonObject
  }

  private fun err(reply: JsonObject): String {
    assertEquals(JsonPrimitive(true), reply["isError"], reply.toString())
    return reply.getValue("content").jsonArray.single().jsonObject.getValue("text").jsonPrimitive.content
  }

  @OptIn(ExperimentalPathApi::class)
  @Test
  fun showFilePinsVersionsDeduplicatesEnforcesLimitsAndRejectsUnsafePaths() {
    val home = Files.createTempDirectory(Path.of("/tmp"), "j3sf")
    val repo = Files.createTempDirectory(Path.of("/tmp"), "j3repo")
    val outside = Files.createTempDirectory(Path.of("/tmp"), "j3out")
    try {
      withHome(home.toString()) {
        val store = ThreadStore(jdkFileSystem().getPath(home.toString(), "threads"))
        val id = store.create(repo.toString(), "worker", null, "Show").id
        val thread = store.update(id) { it.copy(state = ThreadState.WORKING, turnStartedAt = 10L) }
        store.append(id, TranscriptItem.UserMessage("u1", "Show the page"))

        val docs = Files.createDirectories(repo.resolve("docs"))
        val page = docs.resolve("cart.html")
        Files.writeString(page, "<h1>Cart</h1>")
        val md = docs.resolve("notes.md")
        Files.writeString(md, "# Notes")
        val png = docs.resolve("shot.png")
        Files.write(png, byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10))
        val bad = docs.resolve("script.sh")
        Files.writeString(bad, "echo hi")
        val ext = outside.resolve("secret.md")
        Files.writeString(ext, "outside")
        val link = docs.resolve("link.md")
        Files.createSymbolicLink(link, ext)

        // Browser off: page falls back to text
        val pageReply = ok(showFileCall(store, thread, buildJsonObject {
          put("path", "docs/cart.html"); put("title", "Cart preview")
        }, mask = { it }, browserOn = { false }, valid = { true }))
        val pageId = pageReply.getValue("id").jsonPrimitive.content
        assertEquals("page", pageReply.getValue("kind").jsonPrimitive.content)
        assertEquals("text", pageReply.getValue("opens_as").jsonPrimitive.content)
        assertFalse("seen" in pageReply.toString().lowercase(), pageReply.toString())

        // Same version offered twice deduplicates to one line and same ID
        val dup = ok(showFileCall(store, thread, buildJsonObject {
          put("path", "docs/cart.html"); put("title", "Cart preview")
        }, mask = { it }, browserOn = { false }, valid = { true }))
        assertEquals(pageId, dup.getValue("id").jsonPrimitive.content)
        assertEquals(1, store.transcript(id).filterIsInstance<TranscriptItem.Notice>().size)

        // Replacement at open time invalidates the pinned notice
        val pageNotice = store.transcript(id).filterIsInstance<TranscriptItem.Notice>().single()
        assertTrue(shownFileState(store, id, pageNotice) is ShownFileState.Ok)
        val replacement = docs.resolve("cart.new.html")
        Files.writeString(replacement, "<h1>New!</h1>")
        Files.move(replacement, page, REPLACE_EXISTING)
        assertEquals(ShownFileState.Changed, shownFileState(store, id, pageNotice))

        // Deletion reports Missing
        val mdReply = ok(showFileCall(store, thread, buildJsonObject { put("path", "docs/notes.md") }, mask = { it }, browserOn = { true }, valid = { true }))
        val mdNotice = store.transcript(id).filterIsInstance<TranscriptItem.Notice>().last()
        assertTrue(mdReply.getValue("id").jsonPrimitive.content.startsWith("file-"))
        assertTrue(shownFileState(store, id, mdNotice) is ShownFileState.Ok)
        Files.delete(md)
        assertEquals(ShownFileState.Missing, shownFileState(store, id, mdNotice))

        // Directory swap invalidates the pinned notice
        val swapDir = Files.createDirectories(repo.resolve("swap"))
        val swapFile = swapDir.resolve("a.md")
        Files.writeString(swapFile, "v1")
        ok(showFileCall(store, thread, buildJsonObject { put("path", "swap/a.md") }, mask = { it }, browserOn = { true }, valid = { true }))
        val swapNotice = store.transcript(id).filterIsInstance<TranscriptItem.Notice>().last()
        val oldDir = repo.resolve("swap-old")
        Files.move(swapDir, oldDir)
        Files.createDirectories(swapDir)
        Files.writeString(swapDir.resolve("a.md"), "v1")
        assertEquals(ShownFileState.Changed, shownFileState(store, id, swapNotice))

        // Rejections: missing, outside, .., symlink, unsupported type, oversized
        assertTrue("does not exist" in err(showFileCall(store, thread, buildJsonObject { put("path", "docs/missing.md") }, { it }, { true }, { true })))
        assertTrue("inside" in err(showFileCall(store, thread, buildJsonObject { put("path", ext.toString()) }, { it }, { true }, { true })))
        assertTrue("inside" in err(showFileCall(store, thread, buildJsonObject { put("path", "../secret.md") }, { it }, { true }, { true })))
        assertTrue("Links" in err(showFileCall(store, thread, buildJsonObject { put("path", "docs/link.md") }, { it }, { true }, { true })))
        assertTrue("Only HTML" in err(showFileCall(store, thread, buildJsonObject { put("path", "docs/script.sh") }, { it }, { true }, { true })))

        val big = docs.resolve("big.md")
        Files.write(big, ByteArray(MAX_TEXT + 1) { 'a'.code.toByte() })
        assertTrue("too large" in err(showFileCall(store, thread, buildJsonObject { put("path", "docs/big.md") }, { it }, { true }, { true })))

        // Valid = false (no running turn / Stop / rewind / archive) refuses live call, keeps existing notices
        assertEquals(ARTIFACT_UNAVAILABLE, err(showFileCall(store, thread, buildJsonObject { put("path", "docs/shot.png") }, { it }, { true }, { false })))

        // Path containing a session secret is rejected before persistence
        val secretName = "docs/ghp_secretpath0123456789abcdefgh.md"
        Files.writeString(repo.resolve(secretName), "# Secret")
        val secretErr = err(showFileCall(store, thread, buildJsonObject { put("path", secretName) }, { it }, { true }, { true }))
        assertTrue("secret" in secretErr, secretErr)
        assertFalse(store.transcript(id).filterIsInstance<TranscriptItem.Notice>().any { it.shownPath == secretName })

        // Max 10 files per turn (we already have 3 distinct notices in this turn: cart.html, notes.md, swap/a.md)
        for (i in 1..7) {
          val f = docs.resolve("f$i.md")
          Files.writeString(f, "file $i")
          ok(showFileCall(store, thread, buildJsonObject { put("path", "docs/f$i.md") }, { it }, { true }, { true }))
        }
        val extra = docs.resolve("f8.md")
        Files.writeString(extra, "too many")
        assertTrue("at most 10" in err(showFileCall(store, thread, buildJsonObject { put("path", "docs/f8.md") }, { it }, { true }, { true })))

        // Real ToolServer socket check in a fresh turn
        store.append(id, TranscriptItem.UserMessage("u2", "Second turn"))
        val newThread = store.update(id) { it.copy(state = ThreadState.WORKING, turnStartedAt = 20L) }
        TalkService(store, home, { it }, { _, _, _, _, _ -> error("No messages") }, levels = { Level.OFF }, browserTurn = { 2L }, artifactsEnabled = true).use { talk ->
          val handle = talk.toolsFor(newThread)!!
          val channel = java.nio.channels.SocketChannel.open(java.net.StandardProtocolFamily.UNIX).apply {
            connect(java.net.UnixDomainSocketAddress.of(talkSocket(home, id)))
          }
          try {
            val reader = java.io.BufferedReader(java.io.InputStreamReader(java.nio.channels.Channels.newInputStream(channel), Charsets.UTF_8))
            val writer = java.nio.channels.Channels.newOutputStream(channel)
            fun send(line: String) { writer.write((line + "\n").toByteArray()); writer.flush() }
            send(handle.env.getValue(TALK_SECRET_ENV))
            send("""{"jsonrpc":"2.0","id":1,"method":"initialize"}""")
            val hello = Json.parseToJsonElement(reader.readLine()).jsonObject
            assertTrue("Show a page, picture or document of the project." in hello.getValue("result").jsonObject.getValue("instructions").jsonPrimitive.content)
            send("""{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"$TOOL_SHOW_FILE","arguments":{"path":"docs/shot.png","title":"Shot"}}}""")
            val callReply = Json.parseToJsonElement(reader.readLine()).jsonObject.getValue("result").jsonObject
            val shot = ok(callReply)
            assertEquals("picture", shot.getValue("kind").jsonPrimitive.content)
            assertNotEquals("", shot.getValue("id").jsonPrimitive.content)
          }
          finally {
            channel.close()
          }
        }
      }
    }
    finally {
      home.deleteRecursively()
      repo.deleteRecursively()
      outside.deleteRecursively()
    }
  }
}
