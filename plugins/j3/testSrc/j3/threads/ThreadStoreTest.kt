package j3.threads

import j3.withTempHome
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import kotlin.io.path.exists

class ThreadStoreTest {
  @Test
  fun `a listener gets an item as it was and as it is, after readers see it`() = withTempHome {
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "First").id
    val heard = ArrayList<Triple<String?, String, String>>()
    store.onItem = { of, before, now ->
      assertEquals(id, of)
      val read = store.transcript(id).filterIsInstance<TranscriptItem.AgentMessage>().single { it.key == now.key }.text
      heard += Triple((before as TranscriptItem.AgentMessage?)?.text, (now as TranscriptItem.AgentMessage).text, read)
    }
    store.append(id, TranscriptItem.AgentMessage("m", "one"))
    store.append(id, TranscriptItem.AgentMessage("m", "one two"))
    assertTrue(store.appendFlushed(id, TranscriptItem.AgentMessage("m", "one two three")))
    assertTrue(store.appendFlushed(id, TranscriptItem.AgentMessage("n", "new")))
    assertEquals(listOf(Triple(null, "one", "one"), Triple("one", "one two", "one two"), Triple("one two", "one two three", "one two three"), Triple(null, "new", "new")), heard)
  }

  @Test
  fun `a listener gets a thread as it was and as it is, and not for a change that is none`() = withTempHome {
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "First").id
    val heard = ArrayList<Triple<ThreadState, ThreadState, ThreadState?>>()
    store.onThread = { before, now -> heard += Triple(before.state, now.state, store.get(id)?.state) }
    store.update(id) { it.copy(state = ThreadState.WORKING) }
    store.update(id) { it }
    store.update(id) { it.copy(state = ThreadState.IDLE) }
    assertEquals(listOf(Triple(ThreadState.IDLE, ThreadState.WORKING, ThreadState.WORKING), Triple(ThreadState.WORKING, ThreadState.IDLE, ThreadState.IDLE)), heard)
  }

  @Test
  fun `a listener that fails does not stop the write`() = withTempHome {
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "First").id
    store.onItem = { _, _, _ -> error("broken") }
    store.onThread = { _, _ -> error("broken") }
    store.append(id, TranscriptItem.AgentMessage("m", "one"))
    assertTrue(store.appendFlushed(id, TranscriptItem.AgentMessage("n", "two")))
    assertEquals("Second", store.update(id) { it.copy(title = "Second") }.title)
    assertEquals(2, store.transcript(id).size)
  }

  @Test
  fun `a listener is not called under the lock of the store`() = withTempHome {
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "First").id
    val other = store.create("/repo", "replay", null, "Other").id
    var writes = 0
    // Another thread writes to the store while the listener waits for it: with the lock held it would wait for ever.
    fun writeElsewhere() {
      writes++
      val write = java.util.concurrent.CompletableFuture.runAsync { store.markSeen(other, writes.toLong()) }
      write.get(5, java.util.concurrent.TimeUnit.SECONDS)
    }
    val failures = ArrayList<Throwable>()
    store.onItem = { _, _, _ -> try { writeElsewhere() } catch (e: Throwable) { failures += e } }
    store.onThread = { _, _ -> try { writeElsewhere() } catch (e: Throwable) { failures += e } }
    store.append(id, TranscriptItem.AgentMessage("m", "one"))
    store.appendFlushed(id, TranscriptItem.AgentMessage("n", "two"))
    store.update(id) { it.copy(title = "Second") }
    assertEquals(emptyList<Throwable>(), failures)
    assertEquals(3, writes)
  }

  @Test
  fun `a refused write notifies nobody, and a reader told of a write sees it`() = withTempHome {
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "First").id
    store.update(id) { it.copy(finishedAt = 5L) }
    val before = store.revision.value
    val seenThen = store.get(id)
    // Refused in the step of the write: nothing is written, nobody is told.
    store.markRead(id, at = 10L) { false }
    assertEquals(before, store.revision.value)
    assertEquals(seenThen, store.get(id))
    // A write that is taken: whoever hears of it reads the thread as written.
    val heard = java.util.concurrent.CompletableFuture<Long?>()
    val listener = Thread {
      while (store.revision.value == before) Thread.onSpinWait()
      heard.complete(store.get(id)?.readAt)
    }
    listener.start()
    store.markRead(id, at = 10L)
    listener.join(5_000)
    assertEquals(10L, heard.get())
  }

  @Test
  fun `a thread, the list and a transcript that is in memory are read while a write of the store is under way`() = withTempHome {
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "First").id
    store.append(id, TranscriptItem.UserMessage("u1", "hello"))
    val inWrite = java.util.concurrent.CountDownLatch(1)
    val release = java.util.concurrent.CountDownLatch(1)
    // A write that does not end: it holds what every write of the store holds.
    val writer = Thread {
      store.update(id) {
        inWrite.countDown()
        release.await()
        it.copy(title = "Second")
      }
    }
    writer.start()
    try {
      assertTrue(inWrite.await(10, java.util.concurrent.TimeUnit.SECONDS))
      val read = java.util.concurrent.CompletableFuture.supplyAsync {
        Triple(store.get(id)?.title, store.list().map { it.title }, store.transcript(id).map { it.key } + store.peekTranscript(id).map { it.key })
      }
      // The reader is the UI thread in the app: it gets what stood before the write, and does not wait for it.
      assertEquals(Triple("First", listOf("First"), listOf("u1", "u1")), read.get(5, java.util.concurrent.TimeUnit.SECONDS))
    }
    finally {
      release.countDown()
      writer.join(10_000)
    }
    assertEquals("Second", store.get(id)?.title)
    // What is appended and removed is what the next reader gets.
    store.append(id, TranscriptItem.UserMessage("u2", "more"))
    assertEquals(listOf("u1", "u2"), store.transcript(id).map { it.key })
    store.remove(id, "u1")
    assertEquals(listOf("u2"), store.transcript(id).map { it.key })
    assertEquals(listOf("u2"), ThreadStore().transcript(id).map { it.key })
  }

  @Test
  fun `a created thread is listed and survives a new store instance`() = withTempHome {
    ThreadStore().create("/repo", "replay", "replay-fast", "First")
    val thread = ThreadStore().list().single()
    assertEquals("First", thread.title)
    assertEquals("/repo", thread.projectPath)
    assertEquals("replay", thread.agentId)
    assertEquals("replay-fast", thread.modelId)
    assertEquals(ThreadState.IDLE, thread.state)
    assertNull(thread.sessionId)
  }

  @Test
  fun `a thread is created with the model, effort, mode, worktree and branch it is to start with`() = withTempHome {
    ThreadStore().create("/repo", "claude", "opus", "First", wantsWorktree = true, effortId = "high",
                         permissionMode = j3.permissions.PermissionMode.AUTO_ACCEPT_EDITS, baseBranch = "release")
    val thread = ThreadStore().list().single()
    assertEquals(listOf("opus", "high", j3.permissions.PermissionMode.AUTO_ACCEPT_EDITS, true, "release"),
                 listOf(thread.modelId, thread.effortId, thread.permissionMode, thread.wantsWorktree, thread.baseBranch))
  }

  @Test
  fun `list is newest first`() = withTempHome {
    val store = ThreadStore()
    val a = store.create("/repo", "replay", null, "A")
    Thread.sleep(5)
    store.create("/repo", "replay", null, "B")
    Thread.sleep(5)
    store.update(a.id) { it.copy(title = "A2") }
    assertEquals(listOf("A2", "B"), store.list().map { it.title })
  }

  @Test
  fun `appended items come back in order and a repeated key replaces in place`() = withTempHome {
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "T").id
    store.append(id, TranscriptItem.UserMessage("u1", "hi"))
    store.append(id, TranscriptItem.AgentMessage("a1", "he"))
    store.append(id, TranscriptItem.Notice("n1", "note", false))
    store.append(id, TranscriptItem.AgentMessage("a1", "hello"))
    val expected = listOf(TranscriptItem.UserMessage("u1", "hi"), TranscriptItem.AgentMessage("a1", "hello"), TranscriptItem.Notice("n1", "note", false))
    assertEquals(expected, store.transcript(id))
    store.flush(id)
    assertEquals(expected, ThreadStore().transcript(id))
  }

  @Test
  fun `a removed item is gone from the transcript now and after a restart, and the rest keep their order`() = withTempHome {
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "T").id
    store.append(id, TranscriptItem.UserMessage("u1", "hi"))
    store.append(id, TranscriptItem.Notice("n1", "note", false))
    store.append(id, TranscriptItem.AgentMessage("a1", "he"))
    // Written once already, and its newest version not yet.
    store.append(id, TranscriptItem.UserMessage("u1", "hi", seconds = 3))
    store.remove(id, "u1")
    val expected = listOf<TranscriptItem>(TranscriptItem.Notice("n1", "note", false), TranscriptItem.AgentMessage("a1", "he"))
    assertEquals(expected, store.transcript(id))
    assertEquals(expected, ThreadStore().transcript(id))
    // What follows is written after it as usual, and a key that is not there changes nothing.
    store.append(id, TranscriptItem.Notice("n2", "later", true))
    store.remove(id, "no-such-key")
    store.flush(id)
    assertEquals(expected + TranscriptItem.Notice("n2", "later", true), ThreadStore().transcript(id))
  }

  @Test
  fun `a removal the disk refuses holds in the running app, loses no other row, and reaches the disk with the next write`() = withTempHome { home ->
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "T").id
    store.append(id, TranscriptItem.UserMessage("u1", "hi"))
    store.append(id, TranscriptItem.Notice("n1", "note", false))
    // Not on disk yet when the removal fails.
    store.append(id, TranscriptItem.AgentMessage("a1", "he"))
    // The file the new transcript is written to first cannot be made: a folder is in its place.
    val blocker = home.resolve("threads").resolve(id).resolve("transcript.jsonl.tmp")
    Files.createDirectories(blocker.resolve("x"))
    store.remove(id, "u1")
    val expected = listOf<TranscriptItem>(TranscriptItem.Notice("n1", "note", false), TranscriptItem.AgentMessage("a1", "he"))
    assertEquals(expected, store.transcript(id))
    Files.delete(blocker.resolve("x"))
    Files.delete(blocker)
    // The next write of any kind brings the file in line: the removed row is gone and the buffered one is there.
    store.flush(id)
    assertEquals(expected, ThreadStore().transcript(id))
    store.append(id, TranscriptItem.Notice("n2", "later", true))
    store.flush(id)
    assertEquals(expected + TranscriptItem.Notice("n2", "later", true), ThreadStore().transcript(id))
  }

  @Test
  fun `delete removes the thread and its files`() = withTempHome { home ->
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "T").id
    store.append(id, TranscriptItem.UserMessage("u1", "hi"))
    store.delete(id)
    assertTrue(store.list().isEmpty())
    assertFalse(home.resolve("threads").resolve(id).exists())
  }

  @Test
  fun `changes emits the thread id on append`() = withTempHome {
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "T").id
    runBlocking {
      val next = async(start = CoroutineStart.UNDISPATCHED) { withTimeout(5_000) { store.changes.first() } }
      store.append(id, TranscriptItem.UserMessage("u1", "hi"))
      assertEquals(id, next.await())
    }
  }

  @Test
  fun `a thread left working or waiting loads as idle`() = withTempHome {
    val store = ThreadStore()
    val working = store.create("/repo", "replay", null, "W").id
    val waiting = store.create("/repo", "replay", null, "Q").id
    val settled = store.create("/repo", "replay", null, "S").id
    store.update(working) { it.copy(state = ThreadState.WORKING) }
    store.update(waiting) { it.copy(state = ThreadState.WAITING) }
    store.update(settled) { it.copy(state = ThreadState.SETTLED) }
    val reloaded = ThreadStore().list().associate { it.title to it.state }
    assertEquals(mapOf("W" to ThreadState.IDLE, "Q" to ThreadState.IDLE, "S" to ThreadState.SETTLED), reloaded)
  }

  @Test
  fun `a thread that cannot be written at start is still loaded`() = withTempHome { home ->
    val store = ThreadStore()
    val first = store.create("/repo", "replay", null, "A").id
    val second = store.create("/repo", "replay", null, "B").id
    store.update(first) { it.copy(state = ThreadState.WORKING) }
    store.update(second) { it.copy(state = ThreadState.WORKING) }
    val firstRecord = home.resolve("threads").resolve(first).resolve("thread.json")
    withReadOnlyFolder(home.resolve("threads").resolve(first)) {
      val started = ThreadStore()
      assertTrue(Files.readString(firstRecord).contains("\"WORKING\""))
      assertTrue(Files.readString(home.resolve("threads").resolve(second).resolve("thread.json")).contains("\"IDLE\""))
      for (id in listOf(first, second)) {
        assertEquals(ThreadState.IDLE, started.get(id)?.state)
        assertEquals(TurnOutcome.FAILED, started.get(id)?.outcome)
      }
    }
  }

  @Test
  fun `flush all goes on after a thread that cannot be written`() = withTempHome { home ->
    val store = ThreadStore()
    val ids = listOf("A", "B", "C").map { store.create("/repo", "replay", null, it).id }
    for (id in ids) store.append(id, TranscriptItem.UserMessage("u-$id", "hello"))
    withReadOnlyFolder(home.resolve("threads").resolve(ids[1])) {
      store.flushAll()
    }
    assertEquals(listOf("u-${ids[0]}"), ThreadStore().transcript(ids[0]).map { it.key })
    assertEquals(listOf("u-${ids[2]}"), ThreadStore().transcript(ids[2]).map { it.key })
  }

  @Test
  fun `a folder of threads that cannot be listed gives an empty store and one entry in not loaded`() = withTempHome { home ->
    ThreadStore().create("/repo", "replay", null, "A")
    val threads = home.resolve("threads")
    Files.setPosixFilePermissions(threads, java.nio.file.attribute.PosixFilePermissions.fromString("---------"))
    try {
      check(runCatching { Files.newDirectoryStream(threads).close() }.isFailure) { "This user can list a closed folder: the test would prove nothing." }
      val store = ThreadStore()
      assertEquals(emptyList<J3Thread>(), store.list())
      assertEquals(listOf("threads"), store.notLoaded)
    }
    finally {
      Files.setPosixFilePermissions(threads, java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x"))
    }
  }

  /** Runs [block] with [folder] not writable, and writable again after it. Fails when this user can write there anyway. */
  private fun withReadOnlyFolder(folder: java.nio.file.Path, block: () -> Unit) {
    val writable = java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x")
    Files.setPosixFilePermissions(folder, java.nio.file.attribute.PosixFilePermissions.fromString("r-xr-xr-x"))
    try {
      val probe = try {
        Files.createFile(folder.resolve("probe"))
      }
      catch (_: java.io.IOException) {
        null
      }
      check(probe == null) { "This user can write into a read-only folder: the test would prove nothing." }
      block()
    }
    finally {
      Files.setPosixFilePermissions(folder, writable)
    }
  }

  @Test
  fun `a running thread is not reset by the store that is running it`() = withTempHome {
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "W").id
    store.update(id) { it.copy(state = ThreadState.WORKING) }
    assertEquals(ThreadState.WORKING, store.list().single().state)
  }

  @Test
  fun `a torn last transcript line is ignored and the rest loads`() = withTempHome { home ->
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "T").id
    store.append(id, TranscriptItem.UserMessage("u1", "hi"))
    store.append(id, TranscriptItem.AgentMessage("a1", "hello"))
    store.flush(id)
    Files.writeString(
      home.resolve("threads").resolve(id).resolve("transcript.jsonl"),
      "{\"type\":\"AgentMessage\",\"key\":\"a9\",\"te",
      StandardOpenOption.APPEND,
    )
    assertEquals(2, ThreadStore().transcript(id).size)
  }

  @Test
  fun `a streamed item is written once, not once per chunk`() = withTempHome { home ->
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "T").id
    val text = StringBuilder()
    repeat(1_000) { store.append(id, TranscriptItem.AgentMessage("a1", text.append("word ").toString())) }
    store.append(id, TranscriptItem.Notice("n1", "done", false))
    store.flush(id)
    val lines = Files.readAllLines(home.resolve("threads").resolve(id).resolve("transcript.jsonl"))
    assertEquals(2, lines.size)
    assertEquals(5_000, (ThreadStore().transcript(id).first() as TranscriptItem.AgentMessage).text.length)
  }

  @Test
  fun `only the newest unflushed item can be lost`() = withTempHome {
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "T").id
    store.append(id, TranscriptItem.UserMessage("u1", "hi"))
    store.append(id, TranscriptItem.AgentMessage("a1", "partial"))
    assertEquals(listOf(TranscriptItem.UserMessage("u1", "hi")), ThreadStore().transcript(id))
  }

  @Test
  fun `an item appended after a torn tail is not lost`() = withTempHome { home ->
    val first = ThreadStore()
    val id = first.create("/repo", "replay", null, "T").id
    first.append(id, TranscriptItem.UserMessage("u1", "hi"))
    first.flush(id)
    val file = home.resolve("threads").resolve(id).resolve("transcript.jsonl")
    Files.writeString(file, "{\"type\":\"AgentMessage\",\"key\":\"a9\",\"te", StandardOpenOption.APPEND)
    val second = ThreadStore()
    second.append(id, TranscriptItem.UserMessage("u2", "again"))
    second.flush(id)
    assertEquals(listOf(TranscriptItem.UserMessage("u1", "hi"), TranscriptItem.UserMessage("u2", "again")), ThreadStore().transcript(id))
  }

  @Test
  fun `a tail torn in the middle of a character still loads`() = withTempHome { home ->
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "T").id
    store.append(id, TranscriptItem.UserMessage("u1", "hi"))
    store.flush(id)
    val torn = "{\"type\":\"AgentMessage\",\"key\":\"a9\",\"text\":\"é".toByteArray(Charsets.UTF_8).dropLast(1).toByteArray()
    Files.write(home.resolve("threads").resolve(id).resolve("transcript.jsonl"), torn, StandardOpenOption.APPEND)
    assertEquals(listOf(TranscriptItem.UserMessage("u1", "hi")), ThreadStore().transcript(id))
  }

  @Test
  fun `revision advances on every change and is never lost to a slow reader`() = withTempHome {
    val store = ThreadStore()
    val before = store.revision.value
    val id = store.create("/repo", "replay", null, "T").id
    repeat(5_000) { store.append(id, TranscriptItem.AgentMessage("a1", "x")) }
    store.update(id) { it.copy(state = ThreadState.SETTLED) }
    assertEquals(before + 5_002, store.revision.value)
  }

  @Test
  fun `flush all writes every thread's waiting item`() = withTempHome {
    val store = ThreadStore()
    val a = store.create("/repo", "replay", null, "A").id
    val b = store.create("/repo", "replay", null, "B").id
    store.append(a, TranscriptItem.AgentMessage("a1", "one"))
    store.append(b, TranscriptItem.AgentMessage("b1", "two"))
    store.flushAll()
    val reloaded = ThreadStore()
    assertEquals(listOf(TranscriptItem.AgentMessage("a1", "one")), reloaded.transcript(a))
    assertEquals(listOf(TranscriptItem.AgentMessage("b1", "two")), reloaded.transcript(b))
  }

  @Test
  fun `the description of a command is read back, and a call with none has no word of it on the disk`() = withTempHome { home ->
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "T").id
    val said = TranscriptItem.ToolCall("t1-tool-1", "ls", "execute", j3.agents.ToolStatus.DONE, command = "ls", description = "Look for a local copy")
    val silent = TranscriptItem.ToolCall("t1-tool-2", "pwd", "execute", j3.agents.ToolStatus.DONE, command = "pwd")
    store.append(id, said)
    store.append(id, silent)
    store.flush(id)
    assertEquals(listOf(said, silent), ThreadStore().transcript(id))
    val lines = Files.readAllLines(home.resolve("threads").resolve(id).resolve("transcript.jsonl"))
    assertEquals(listOf(true, false), lines.map { "description" in it })
  }

  @Test
  fun `threads and transcripts saved before permission modes still load`() = withTempHome { home ->
    val old = "00000000-0000-4000-8000-000000000001"
    val dir = home.resolve("threads").resolve(old)
    Files.createDirectories(dir)
    Files.writeString(dir.resolve("thread.json"),
      """{"id":"$old","title":"Old","projectPath":"/repo","agentId":"replay","modelId":null,"state":"IDLE","sessionId":null,"createdAt":1,"updatedAt":2}""")
    Files.writeString(dir.resolve("transcript.jsonl"),
      """{"type":"ToolCall","key":"t1-tool-1","title":"Edit a","kind":"edit","status":"DONE"}""" + "\n" +
      """{"type":"Permission","key":"perm-1","toolCallKey":"t1-tool-1","title":"Edit?","choices":[{"id":"allow","label":"Allow","allows":true}],"chosenId":"allow","resolved":true}""" + "\n")
    val store = ThreadStore()
    assertEquals(j3.permissions.PermissionMode.SUPERVISED, store.get(old)!!.permissionMode)
    assertEquals(false, store.get(old)!!.wantsWorktree)
    assertEquals(null, store.get(old)!!.worktreePath)
    assertEquals("/repo", store.get(old)!!.workDir)
    assertEquals(emptyList<SubagentInfo>(), store.get(old)!!.subagents)
    assertEquals(0, store.get(old)!!.subagentsRan)
    val items = store.transcript(old)
    assertEquals(emptyList<String>(), (items[0] as TranscriptItem.ToolCall).paths)
    assertEquals(null, (items[0] as TranscriptItem.ToolCall).description)
    val permission = items[1] as TranscriptItem.Permission
    assertEquals(true, permission.choices.single().once)
    assertEquals(false, permission.automatic)
  }

  @Test
  fun `a state this version does not know reads as idle`() = withTempHome { home ->
    val id = "00000000-0000-4000-8000-000000000002"
    val dir = home.resolve("threads").resolve(id)
    Files.createDirectories(dir)
    Files.writeString(dir.resolve("thread.json"),
      """{"id":"$id","title":"New","projectPath":"/repo","agentId":"replay","modelId":null,"state":"PAUSED","outcome":"EXPLODED","sessionId":null,"createdAt":1,"updatedAt":2}""")
    val loaded = ThreadStore().get(id)!!
    assertEquals(ThreadState.IDLE, loaded.state)
    assertNull(loaded.outcome)
  }

  @Test
  fun `a pull state this version does not know hides neither the thread nor its file`() = withTempHome { home ->
    val id = "00000000-0000-4000-8000-000000000004"
    val dir = home.resolve("threads").resolve(id)
    Files.createDirectories(dir)
    val record = """{"id":"$id","title":"New","projectPath":"/repo","agentId":"replay","modelId":null,"state":"IDLE","sessionId":null,"createdAt":1,"updatedAt":2,"branch":"b","pullAsked":true,"pull":{"number":4,"state":"DRAFTED","draft":false,"url":"u","readAt":1}}"""
    Files.writeString(dir.resolve("thread.json"), record)
    val store = ThreadStore()
    val loaded = store.get(id)!!
    assertEquals(id, store.list().single().id)
    assertEquals(emptyList<String>(), store.notLoaded)
    assertNull(loaded.pull)
    assertFalse(loaded.pullAsked)
    assertNull(j3.pulls.pullChip(loaded.pull, loaded.pullAsked, loaded.branch))
    assertEquals(record, Files.readString(dir.resolve("thread.json")))
  }

  @Test
  fun `a field of a newer version outlives an update`() = withTempHome { home ->
    val id = "00000000-0000-4000-8000-000000000005"
    val dir = home.resolve("threads").resolve(id)
    Files.createDirectories(dir)
    Files.writeString(dir.resolve("thread.json"),
      """{"id":"$id","title":"New","later":{"x":1},"projectPath":"/repo","agentId":"replay","modelId":null,"state":"IDLE","sessionId":null,"createdAt":1,"updatedAt":2}""")
    val store = ThreadStore()
    store.update(id) { it.copy(title = "t") }
    val written = fileOf(dir)
    assertEquals(parsed("""{"x":1}"""), written["later"])
    assertEquals(listOf("id", "title", "later"), written.keys.take(3))
    assertEquals("t", ThreadStore().get(id)!!.title)
  }

  @Test
  fun `a field of a newer version outlives the write of a thread that was interrupted`() = withTempHome { home ->
    val id = "00000000-0000-4000-8000-000000000006"
    val dir = home.resolve("threads").resolve(id)
    Files.createDirectories(dir)
    Files.writeString(dir.resolve("thread.json"),
      """{"id":"$id","title":"New","projectPath":"/repo","agentId":"replay","modelId":null,"state":"WORKING","sessionId":null,"createdAt":1,"updatedAt":2,"later":[1,2]}""")
    ThreadStore()
    val written = fileOf(dir)
    assertEquals(parsed("\"IDLE\""), written["state"])
    assertEquals(parsed("[1,2]"), written["later"])
  }

  @Test
  fun `a state this version does not know stays in the file until the state changes`() = withTempHome { home ->
    val id = "00000000-0000-4000-8000-000000000007"
    val dir = home.resolve("threads").resolve(id)
    Files.createDirectories(dir)
    Files.writeString(dir.resolve("thread.json"),
      """{"id":"$id","title":"New","projectPath":"/repo","agentId":"replay","modelId":null,"state":"PAUSED","sessionId":null,"createdAt":1,"updatedAt":2}""")
    val store = ThreadStore()
    store.markRead(id, at = 10L)
    assertEquals(parsed("\"PAUSED\""), fileOf(dir)["state"])
    assertEquals(parsed("10"), fileOf(dir)["readAt"])
    store.update(id) { it.copy(state = ThreadState.SETTLED) }
    assertEquals(parsed("\"SETTLED\""), fileOf(dir)["state"])
  }

  @Test
  fun `a pull request this version cannot read stays in the file until the thread's own pull request changes`() = withTempHome { home ->
    val id = "00000000-0000-4000-8000-000000000008"
    val dir = home.resolve("threads").resolve(id)
    Files.createDirectories(dir)
    val pull = """{"number":4,"state":"DRAFTED","draft":false,"url":"u","readAt":1}"""
    Files.writeString(dir.resolve("thread.json"),
      """{"id":"$id","title":"New","projectPath":"/repo","agentId":"replay","modelId":null,"state":"IDLE","sessionId":null,"createdAt":1,"updatedAt":2,"branch":"b","pullAsked":true,"pull":$pull}""")
    val store = ThreadStore()
    store.markRead(id, at = 10L)
    store.setPinned(id, true)
    assertEquals(parsed(pull), fileOf(dir)["pull"])
    assertEquals(parsed("true"), fileOf(dir)["pullAsked"])
    store.setPull(id, j3.pulls.PullRef(5, j3.pulls.PullState.OPEN, false, "v", 3), asked = true)
    assertEquals(parsed("""{"number":5,"state":"OPEN","draft":false,"url":"v","readAt":3}"""), fileOf(dir)["pull"])
    assertEquals(5, ThreadStore().get(id)!!.pull!!.number)
  }

  @Test
  fun `an answer of no pull request takes the one this version cannot read out of the file`() = withTempHome { home ->
    val id = "00000000-0000-4000-8000-000000000009"
    val dir = home.resolve("threads").resolve(id)
    Files.createDirectories(dir)
    Files.writeString(dir.resolve("thread.json"),
      """{"id":"$id","title":"New","projectPath":"/repo","agentId":"replay","modelId":null,"state":"IDLE","sessionId":null,"createdAt":1,"updatedAt":2,"branch":"b","pullAsked":true,"pull":{"number":4,"state":"DRAFTED","draft":false,"url":"u","readAt":1}}""")
    val store = ThreadStore()
    store.setPull(id, null, asked = true)
    assertNull(fileOf(dir)["pull"])
    assertEquals(parsed("true"), fileOf(dir)["pullAsked"])
  }

  @Test
  fun `a transcript line of a newer version outlives a rewrite`() = withTempHome { home ->
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "First").id
    val file = home.resolve("threads").resolve(id).resolve("transcript.jsonl")
    val later = """{"type":"later","key":"k"}"""
    Files.writeString(file,
      """{"type":"UserMessage","key":"u1","text":"a"}""" + "\n" + later + "\n" + """{"type":"AgentMessage","key":"a1","text":"b"}""" + "\n")
    store.remove(id, "u1")
    assertEquals(listOf(later, """{"type":"AgentMessage","key":"a1","text":"b"}"""), Files.readAllLines(file))
    store.appendFlushed(id, TranscriptItem.AgentMessage("a2", "c"))
    store.remove(id, "a1")
    assertEquals(listOf(later, """{"type":"AgentMessage","key":"a2","text":"c"}"""), Files.readAllLines(file))
    assertEquals(listOf("a2"), ThreadStore().transcript(id).map { it.key })
  }

  private val running = TranscriptItem.Background("bg-t1-tool-1", "bii5195wh", "t1-tool-1", "npm run build", TRIAL_PATH, startedAt = 5_000, sessionId = "s-1")
  private val endNotice = TranscriptItem.CommandEnded("bg-end-t1-tool-1", "npm run build", "finished", 0, 41)

  @Test
  fun `a background command and the notice of its end are kept, in order`() = withTempHome {
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "T").id
    val items = listOf(TranscriptItem.UserMessage("u1", "go"), running, TranscriptItem.AgentMessage("a1", "Started."), endNotice)
    for (item in items) store.append(id, item)
    store.flush(id)
    assertEquals(items, ThreadStore().transcript(id))
    // An item with each field set comes back equal too.
    val full = running.copy(key = "bg-t1-tool-2", toolKey = "t1-tool-2", state = "failed", exit = 1, endedAt = 46_000)
    val bare = TranscriptItem.CommandEnded("bg-end-t1-tool-2", "npm run dev", "gone")
    store.append(id, full)
    store.append(id, bare)
    store.flush(id)
    assertEquals(items + full + bare, ThreadStore().transcript(id))
  }

  @Test
  fun `a background command that is written again with its end keeps its place, and is read once`() = withTempHome { home ->
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "T").id
    store.append(id, TranscriptItem.UserMessage("u1", "go"))
    store.append(id, running)
    store.append(id, TranscriptItem.AgentMessage("a1", "Started."))
    val finished = running.copy(state = "finished", exit = 0, endedAt = 46_000)
    store.append(id, finished)
    store.append(id, endNotice)
    val expected = listOf(TranscriptItem.UserMessage("u1", "go"), finished, TranscriptItem.AgentMessage("a1", "Started."), endNotice)
    assertEquals(expected, store.transcript(id))
    store.flush(id)
    val read = ThreadStore().transcript(id)
    assertEquals(expected, read)
    assertEquals(1, read.count { it is TranscriptItem.Background })
    // The file is append-only: it has the item twice, and the later line counts.
    val lines = Files.readAllLines(home.resolve("threads").resolve(id).resolve("transcript.jsonl"))
    assertEquals(2, lines.count { "\"type\":\"Background\"" in it })
  }

  @Test
  fun `a transcript line of an unknown kind stays between a background command and its notice after a rewrite`() = withTempHome { home ->
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "First").id
    val file = home.resolve("threads").resolve(id).resolve("transcript.jsonl")
    val later = """{"type":"later","key":"k"}"""
    val json = kotlinx.serialization.json.Json
    val runningLine = json.encodeToString(TranscriptItem.serializer(), running)
    val noticeLine = json.encodeToString(TranscriptItem.serializer(), endNotice)
    Files.writeString(file, """{"type":"UserMessage","key":"u1","text":"a"}""" + "\n" + runningLine + "\n" + later + "\n" + noticeLine + "\n")
    assertEquals(listOf(TranscriptItem.UserMessage("u1", "a"), running, endNotice), store.transcript(id))
    // The removal writes the whole file again.
    store.remove(id, "u1")
    assertEquals(listOf(runningLine, later, noticeLine), Files.readAllLines(file))
    assertEquals(listOf(running, endNotice), ThreadStore().transcript(id))
  }

  @Test
  fun `a build without the two background kinds keeps their lines in the file`() = withTempHome { home ->
    // The same rule from the side of the other build: its line of a kind that this build does not know stands for a
    // background line that an older build does not know.
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "First").id
    val file = home.resolve("threads").resolve(id).resolve("transcript.jsonl")
    val first = """{"type":"BackgroundOfLater","key":"bg-x","taskId":"t","state":"running"}"""
    val second = """{"type":"CommandEndedOfLater","key":"bg-end-x","command":"c","state":"gone"}"""
    Files.writeString(file, first + "\n" + """{"type":"UserMessage","key":"u1","text":"a"}""" + "\n" + second + "\n")
    store.append(id, TranscriptItem.AgentMessage("a1", "b"))
    store.remove(id, "u1")
    assertEquals(listOf(first, second, """{"type":"AgentMessage","key":"a1","text":"b"}"""), Files.readAllLines(file))
  }

  @Test
  fun `a transcript from before background work loads with no background item, and its file stays as it is`() = withTempHome { home ->
    val old = "00000000-0000-4000-8000-0000000000b1"
    val dir = home.resolve("threads").resolve(old)
    Files.createDirectories(dir)
    Files.writeString(dir.resolve("thread.json"),
      """{"id":"$old","title":"Old","projectPath":"/repo","agentId":"replay","modelId":null,"state":"IDLE","sessionId":"406ae945-834c-41fb-8951-8ed0d0d8dd48","createdAt":1,"updatedAt":2}""")
    val call = kotlinx.serialization.json.Json.encodeToString(TranscriptItem.serializer(),
      TranscriptItem.ToolCall("t1-tool-1", "Terminal", "execute", j3.agents.ToolStatus.DONE, output = "```console\n$TRIAL_OUTPUT\n```", command = "npm run dev"))
    val text = """{"type":"UserMessage","key":"u1","text":"go"}""" + "\n" + call + "\n" + """{"type":"AgentMessage","key":"a1","text":"Started."}""" + "\n"
    val file = dir.resolve("transcript.jsonl")
    Files.writeString(file, text)
    val before = Files.readAllBytes(file)
    val store = ThreadStore()
    val items = store.transcript(old)
    assertEquals(listOf("UserMessage", "ToolCall", "AgentMessage"), items.map { it::class.simpleName })
    assertEquals(emptyList<TranscriptItem>(), items.filter { it is TranscriptItem.Background || it is TranscriptItem.CommandEnded })
    store.flush(old)
    store.flushAll()
    assertTrue(before.contentEquals(Files.readAllBytes(file)))
  }

  @Test
  fun `a thread file with backgroundAgents reads with live zero, and live and endedBy round-trip`() = withTempHome { home ->
    val old = "00000000-0000-4000-8000-0000000000b9"
    val dir = home.resolve("threads").resolve(old)
    Files.createDirectories(dir)
    Files.writeString(dir.resolve("thread.json"),
      """{"id":"$old","title":"Old","projectPath":"/repo","agentId":"replay","modelId":null,"state":"IDLE","sessionId":null,"createdAt":1,"updatedAt":2,"backgroundAgents":2}""")
    val store = ThreadStore()
    assertEquals(LiveCounts(), store.get(old)!!.live)
    assertEquals(0, store.get(old)!!.backgroundAgents)
    val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
    val thread = store.get(old)!!.copy(live = LiveCounts(commands = 2, subagents = 1, since = 77))
    val back = json.decodeFromString(J3Thread.serializer(), json.encodeToString(J3Thread.serializer(), thread))
    assertEquals(LiveCounts(2, 1, 77), back.live)
    assertEquals(1, back.backgroundAgents)
    assertEquals(3, back.liveWork)
    val item = TranscriptItem.Background("bg-t1-tool-1", "b1", "t1-tool-1", "sleep 60", "/tmp/x/tasks/b1.output", 5, state = "stopped",
                                         endedBy = "TOOL", pid = 96336, pidStart = "2026-12-21T02:09:01.199Z")
    store.append(old, item)
    store.flush(old)
    assertEquals(item, ThreadStore().transcript(old).single())
    val plain = json.decodeFromString(TranscriptItem.serializer(), """{"type":"Background","key":"k","taskId":"t","toolKey":"c","command":"x","outputPath":"","startedAt":1}""")
    assertEquals(null, (plain as TranscriptItem.Background).endedBy)
    assertEquals(null, plain.pid)
    assertEquals(null, plain.pidStart)
  }

  @Test
  fun `a background subagent and the notice of its end are kept`() = withTempHome {
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "T").id
    val agent = TranscriptItem.Background(
      "bg-t1-tool-a", TRIAL_AGENT, "t1-tool-a", "Wait and say ok", TRIAL_AGENT_PATH, startedAt = 5_000, sessionId = "s-1", kind = "subagent", callId = "toolu_017W",
    )
    val ended = TranscriptItem.CommandEnded("bg-end-t1-tool-a", "Wait and say ok", "finished", null, 35, kind = "subagent")
    val items = listOf(TranscriptItem.UserMessage("u1", "go"), agent, ended)
    for (item in items) store.append(id, item)
    store.flush(id)
    assertEquals(items, ThreadStore().transcript(id))
  }

  @Test
  fun `a background line with no kind is a command, and a transcript of part 28 is not written at load`() = withTempHome { home ->
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "First").id
    val file = home.resolve("threads").resolve(id).resolve("transcript.jsonl")
    // The lines as part 28 wrote them: they have no kind and no id of a call.
    Files.writeString(file,
      """{"type":"UserMessage","key":"u1","text":"go"}""" + "\n" +
      """{"type":"Background","key":"bg-t1-tool-x","taskId":"b1","toolKey":"t1-tool-x","command":"npm test","outputPath":"/p","startedAt":1}""" + "\n" +
      """{"type":"Background","key":"bg-t1-tool-y","taskId":"b2","toolKey":"t1-tool-y","command":"npm run dev","outputPath":"/q","startedAt":2,"state":"finished","exit":0,"endedAt":9,"sessionId":"s-1"}""" + "\n" +
      """{"type":"CommandEnded","key":"bg-end-t1-tool-y","command":"npm run dev","state":"finished","exit":0,"seconds":7}""" + "\n")
    val before = Files.readAllBytes(file)
    val items = ThreadStore().also { other ->
      assertEquals(4, other.transcript(id).size)
      other.flush(id)
      other.flushAll()
    }.transcript(id)
    val first = items[1] as TranscriptItem.Background
    assertEquals("command", first.kind)
    assertNull(first.callId)
    assertEquals(BackgroundKind.COMMAND, backgroundKind(first.kind))
    assertEquals("command", (items[2] as TranscriptItem.Background).kind)
    assertEquals("command", (items[3] as TranscriptItem.CommandEnded).kind)
    assertTrue(before.contentEquals(Files.readAllBytes(file)))
    // A command that this build writes has no kind in its line: an older build reads the same line as before.
    val line = kotlinx.serialization.json.Json.encodeToString(TranscriptItem.serializer(), first)
    assertFalse("kind" in line, line)
    assertFalse("callId" in line, line)
  }

  @Test
  fun `a background line with a kind that this build does not know loads, and reads as a command`() = withTempHome { home ->
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "First").id
    val file = home.resolve("threads").resolve(id).resolve("transcript.jsonl")
    Files.writeString(file,
      """{"type":"Background","key":"bg-t1-tool-1","taskId":"m1","toolKey":"t1-tool-1","command":"watch","outputPath":"/p","startedAt":5000,"kind":"monitor"}""" + "\n" +
      """{"type":"CommandEnded","key":"bg-end-t1-tool-1","command":"watch","state":"finished","kind":"monitor"}""" + "\n")
    val items = store.transcript(id)
    val item = items.first() as TranscriptItem.Background
    assertEquals("monitor", item.kind)
    assertEquals(BackgroundKind.COMMAND, backgroundKind(item.kind))
    assertEquals(BackgroundKind.COMMAND, backgroundKind((items.last() as TranscriptItem.CommandEnded).kind))
  }

  @Test
  fun `a background line with a state word that this build does not know loads, and reads as gone`() = withTempHome { home ->
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "First").id
    val file = home.resolve("threads").resolve(id).resolve("transcript.jsonl")
    Files.writeString(file,
      """{"type":"Background","key":"bg-t1-tool-1","taskId":"bii5195wh","toolKey":"t1-tool-1","command":"npm run dev","outputPath":"$TRIAL_PATH","startedAt":5000,"state":"paused"}""" + "\n" +
      """{"type":"CommandEnded","key":"bg-end-t1-tool-1","command":"npm run dev","state":"paused"}""" + "\n")
    val items = store.transcript(id)
    val item = items.first() as TranscriptItem.Background
    assertEquals("paused", item.state)
    assertEquals(BackgroundState.GONE, backgroundState(item.state))
    assertEquals(BackgroundState.GONE, backgroundState((items.last() as TranscriptItem.CommandEnded).state))
  }

  @Test
  fun `the counts of live work load as stored, and the times of the thread stay`() = withTempHome { home ->
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "Counted").id
    store.update(id) { it.copy(live = j3.threads.LiveCounts(subagents = 2), state = ThreadState.IDLE, outcome = TurnOutcome.DONE, finishedAt = 100, readAt = 50) }
    val dir = home.resolve("threads").resolve(id)
    assertEquals(parsed("""{"subagents":2}"""), fileOf(dir)["live"])
    // #79 Call 8: kept as stored; the sessions find out, item by item, what still runs.
    val loaded = ThreadStore().get(id)!!
    assertEquals(2, loaded.backgroundAgents)
    assertEquals(100L, loaded.finishedAt)
    assertEquals(50L, loaded.readAt)
    assertEquals(ThreadState.IDLE, loaded.state)
    assertEquals(TurnOutcome.DONE, loaded.outcome)
    assertEquals(parsed("""{"subagents":2}"""), fileOf(dir)["live"])
    assertEquals(2, ThreadStore().get(id)!!.backgroundAgents)
  }

  @Test
  fun `a thread file with no count of background subagents loads with none, and is not written at load`() = withTempHome { home ->
    val id = "00000000-0000-4000-8000-000000000034"
    val dir = home.resolve("threads").resolve(id)
    Files.createDirectories(dir)
    // The order of the fields is not the order of this build. A write at load changes the bytes.
    val text = """{"title":"Old","id":"$id","projectPath":"/repo","agentId":"replay","modelId":null,"state":"IDLE","sessionId":null,"createdAt":1,"updatedAt":2}"""
    Files.writeString(dir.resolve("thread.json"), text)
    assertEquals(0, ThreadStore().get(id)!!.backgroundAgents)
    assertEquals(text, Files.readString(dir.resolve("thread.json")))
  }

  @Test
  fun `a thread found working with a count of background subagents loads as interrupted, with its count`() = withTempHome {
    val store = ThreadStore()
    val id = store.create("/x", "replay", null, "New thread").id
    store.update(id) { it.copy(state = ThreadState.WORKING, turnStartedAt = 5, outcome = null, live = j3.threads.LiveCounts(subagents = 1)) }
    val loaded = ThreadStore().get(id)!!
    assertEquals(ThreadState.IDLE, loaded.state)
    assertEquals(TurnOutcome.FAILED, loaded.outcome)
    assertEquals("j3 was closed while this turn was running.", loaded.problem)
    assertEquals(1, loaded.backgroundAgents)
  }

  @Test
  fun `an old count of background subagents is ignored, and a field of another build stays`() = withTempHome { home ->
    val id = "00000000-0000-4000-8000-000000000035"
    val dir = home.resolve("threads").resolve(id)
    Files.createDirectories(dir)
    Files.writeString(dir.resolve("thread.json"),
      """{"id":"$id","title":"New","projectPath":"/repo","agentId":"replay","modelId":null,"state":"IDLE","sessionId":null,"createdAt":1,"updatedAt":2,"backgroundAgents":3,"later":[1,2]}""")
    assertEquals(0, ThreadStore().get(id)!!.backgroundAgents)
    val written = fileOf(dir)
    assertEquals(parsed("[1,2]"), written["later"])
    // The key of builds before #79 is a field of another build now: kept, and never read.
    assertEquals(parsed("3"), written["backgroundAgents"])
    assertEquals(2L, ThreadStore().get(id)!!.updatedAt)
  }

  private fun fileOf(dir: java.nio.file.Path) =parsed(Files.readString(dir.resolve("thread.json"))).jsonObject

  private fun parsed(text: String) = kotlinx.serialization.json.Json.parseToJsonElement(text)

  @Test
  fun `a thread file that is empty is named among the not loaded`() = withTempHome { home ->
    val id = "00000000-0000-4000-8000-000000000003"
    val dir = home.resolve("threads").resolve(id)
    Files.createDirectories(dir)
    Files.writeString(dir.resolve("thread.json"), "")
    Files.writeString(dir.resolve("transcript.jsonl"), "x")
    val store = ThreadStore()
    assertEquals(listOf(id), store.notLoaded)
    assertTrue(dir.resolve("thread.json").exists())
    assertTrue(dir.resolve("transcript.jsonl").exists())
  }

  @Test
  fun `a thread folder with an unreadable thread json is skipped by list`() = withTempHome { home ->
    ThreadStore().create("/repo", "replay", null, "Good")
    val bad = home.resolve("threads").resolve("bad")
    Files.createDirectories(bad)
    Files.writeString(bad.resolve("thread.json"), "not json")
    assertEquals(listOf("Good"), ThreadStore().list().map { it.title })
  }

  @Test
  fun `marking a thread read records the time and does not make it look recently changed`() = withTempHome {
    val store = ThreadStore()
    val created = store.create("/x", "replay", null, "New thread")
    store.markRead(created.id, at = 1234)
    val read = store.get(created.id)!!
    assertEquals(1234, read.readAt)
    assertEquals(created.updatedAt, read.updatedAt)
    assertEquals(1234, ThreadStore().get(created.id)!!.readAt)
    // Reading again at the same moment writes nothing new.
    val revision = store.revision.value
    store.markRead(created.id, at = 1234)
    assertEquals(revision, store.revision.value)
    store.markRead("no-such-thread", at = 1)
  }

  @Test
  fun `a thread found working at start-up was interrupted, and says so`() = withTempHome {
    val store = ThreadStore()
    val id = store.create("/x", "replay", null, "New thread").id
    store.update(id) { it.copy(state = ThreadState.WORKING, turnStartedAt = 5, outcome = null) }
    val loaded = ThreadStore().get(id)!!
    assertEquals(ThreadState.IDLE, loaded.state)
    assertNull(loaded.turnStartedAt)
    assertEquals(TurnOutcome.FAILED, loaded.outcome)
    assertEquals("j3 was closed while this turn was running.", loaded.problem)
  }

  @Test
  fun `a thread found working in an own turn of the agent was interrupted, and the rows of that turn load as they are`() = withTempHome {
    val store = ThreadStore()
    val id = store.create("/x", "replay", null, "New thread").id
    val call = TranscriptItem.ToolCall("t1-o1-tool-x", "Terminal", "execute", j3.agents.ToolStatus.RUNNING, command = "echo woke > woke.txt")
    val words = TranscriptItem.AgentMessage("t1-o1-m1", "ended")
    for (item in listOf(TranscriptItem.UserMessage("t1-u", "go"), TranscriptItem.AgentMessage("t1-m1", "started"), call, words)) store.append(id, item)
    store.flush(id)
    store.update(id) { it.copy(state = ThreadState.WORKING, turnStartedAt = 5, outcome = null) }
    val second = ThreadStore()
    val loaded = second.get(id)!!
    assertEquals(ThreadState.IDLE, loaded.state)
    assertNull(loaded.turnStartedAt)
    assertEquals(TurnOutcome.FAILED, loaded.outcome)
    assertEquals("j3 was closed while this turn was running.", loaded.problem)
    assertEquals(listOf("t1-u", "t1-m1", "t1-o1-tool-x", "t1-o1-m1"), second.transcript(id).map { it.key })
    assertEquals(call, second.transcript(id)[2])
    assertEquals(words, second.transcript(id)[3])
  }

  @Test
  fun `an update that must be on the disk is seen when it is there, or not at all`() = withTempHome { home ->
    val store = ThreadStore()
    val id = store.create("/x", "replay", null, "New thread").id
    store.updateFlushed(id) { it.copy(sessionId = "one") }
    assertEquals("one" to "one", store.get(id)!!.sessionId to ThreadStore().get(id)!!.sessionId)
    val before = store.get(id)!!
    val folder = home.resolve("threads").resolve(id).toFile()
    folder.setWritable(false)
    try {
      assertTrue(runCatching { store.updateFlushed(id) { it.copy(sessionId = "two") } }.isFailure)
      assertEquals(before, store.get(id))
    }
    finally {
      folder.setWritable(true)
    }
    // Nothing of it comes with the next write.
    store.update(id) { it.copy(title = "Another") }
    assertEquals("one" to "one", store.get(id)!!.sessionId to ThreadStore().get(id)!!.sessionId)
  }

  @Test
  fun `an update that cannot be saved still shows in the running app`() = withTempHome { home ->
    val store = ThreadStore()
    val id = store.create("/x", "replay", null, "New thread").id
    val folder = home.resolve("threads").resolve(id).toFile()
    folder.setWritable(false)
    try {
      val before = store.revision.value
      assertTrue(runCatching { store.update(id) { it.copy(state = ThreadState.SETTLED) } }.isFailure)
      // The disk said no, but what the app shows must not stay behind what happened.
      assertEquals(ThreadState.SETTLED, store.get(id)!!.state)
      assertTrue(store.revision.value > before)
    }
    finally {
      folder.setWritable(true)
    }
  }

  @Test
  fun `a line written into a thread whose transcript cannot be read is on the disk all the same, and nothing before it is lost`() = withTempHome {
    val first = ThreadStore()
    val id = first.create("/x", "replay", null, "T").id
    first.append(id, TranscriptItem.UserMessage("u1", "hello"))
    first.flush(id)
    val file = j3.J3Paths.threads().resolve(id).resolve("transcript.jsonl")
    assertTrue(file.exists())
    // Another run of the app, and the file can be written but not read (a disk that refuses reads, a permission).
    val store = ThreadStore()
    file.toFile().setReadable(false, false)
    try {
      store.append(id, TranscriptItem.Notice("n1", "\"Tidy routes\" is no longer there.", isError = false))
      assertTrue(store.appendFlushed(id, TranscriptItem.Notice("n2", "second", isError = false)))
      store.append(id, TranscriptItem.Notice("n3", "third", isError = false))
      store.flush(id)
    }
    finally {
      file.toFile().setReadable(true, false)
    }
    assertEquals(listOf("u1", "n1", "n2", "n3"), ThreadStore().transcript(id).map { it.key })
    // The store that could not read it reads it whole once it can.
    assertEquals(listOf("u1", "n1", "n2", "n3"), store.transcript(id).map { it.key })
  }

  @Test
  fun `Codex on d54433ad85 - a write that failed leaves the end of the file to be looked at again`() = withTempHome {
    val first = ThreadStore()
    val id = first.create("/x", "replay", null, "T").id
    first.append(id, TranscriptItem.UserMessage("u1", "hello"))
    first.flush(id)
    val file = j3.J3Paths.threads().resolve(id).resolve("transcript.jsonl")
    // A crash left half a line at the end.
    java.nio.file.Files.writeString(file, "{\"type\":\"Notice\",\"key\":\"half", java.nio.file.StandardOpenOption.APPEND)
    val store = ThreadStore()
    file.toFile().setReadable(false, false)
    file.toFile().setWritable(false, false)
    try {
      org.junit.jupiter.api.Assertions.assertThrows(java.io.IOException::class.java) { store.append(id, TranscriptItem.Notice("n1", "lost", isError = false)) }
      file.toFile().setWritable(true, false)
      assertTrue(store.appendFlushed(id, TranscriptItem.Notice("n2", "kept", isError = false)))
    }
    finally {
      file.toFile().setReadable(true, false)
      file.toFile().setWritable(true, false)
    }
    assertEquals(listOf("u1", "n2"), ThreadStore().transcript(id).map { it.key })
  }

  @Test
  fun `the pull request of a thread's branch is kept on disk, with whether gh was asked, and is no update of the thread`() = withTempHome {
    val store = ThreadStore()
    val created = store.create("/x", "replay", null, "T")
    val ref = j3.pulls.PullRef(45, j3.pulls.PullState.OPEN, true, "https://github.com/o/n/pull/45", 7)
    store.setPull(created.id, ref)
    assertEquals(ref, ThreadStore().get(created.id)!!.pull)
    assertFalse(ThreadStore().get(created.id)!!.pullAsked)
    store.setPull(created.id, null, asked = true)
    assertEquals(null to true, ThreadStore().get(created.id)!!.let { it.pull to it.pullAsked })
    assertEquals(created.updatedAt, store.get(created.id)!!.updatedAt)
  }

  @Test
  fun `follow-up 1 - a refresh writes a thread's pull request only while no write came since it asked, whatever the clock says`() = withTempHome {
    val store = ThreadStore()
    val created = store.create("/x", "replay", null, "T")
    store.setPull(created.id, j3.pulls.PullRef(44, j3.pulls.PullState.OPEN, false, "u44", 1))
    // The refresh notes where the thread stands, then asks gh.
    val asked = store.pullGeneration(created.id)
    // A run stores its new pull request meanwhile, with the very same millisecond as the list or an older one.
    val made = j3.pulls.PullRef(46, j3.pulls.PullState.OPEN, false, "u46", 0)
    store.setPull(created.id, made, asked = true)
    assertFalse(store.setPullIf(created.id, asked, pull = null))
    assertEquals(made, ThreadStore().get(created.id)!!.pull)
    assertTrue(store.setPullIf(created.id, store.pullGeneration(created.id), pull = null))
    assertEquals(null, ThreadStore().get(created.id)!!.pull)
  }

  @Test
  fun `archiving is kept on disk, decided at the write, and deletes nothing`() = withTempHome {
    val store = ThreadStore()
    val settled = store.create("/x", "replay", null, "Settled")
    store.append(settled.id, TranscriptItem.UserMessage("u1", "hello"))
    store.flush(settled.id)
    store.update(settled.id) { it.copy(state = ThreadState.SETTLED) }
    val idle = store.create("/x", "replay", null, "Idle")
    // A thread file written before the field was there reads as not archived.
    assertNull(ThreadStore().get(settled.id)!!.archivedAt)
    assertEquals(100L, store.setArchived(settled.id, archive = true, now = 100)?.archivedAt)
    assertEquals(100L, ThreadStore().get(settled.id)!!.archivedAt)
    // Its conversation and its folder are all there.
    assertEquals(listOf("u1"), ThreadStore().transcript(settled.id).map { it.key })
    // A thread that is not settled at the write is left as it is.
    assertNull(store.setArchived(idle.id, archive = true, now = 100))
    assertNull(ThreadStore().get(idle.id)!!.archivedAt)
    // Archived once: the first time stays.
    assertNull(store.setArchived(settled.id, archive = true, now = 200))
    assertEquals(100L, store.get(settled.id)!!.archivedAt)
    // Restored: Settled again, and no more archived.
    val restored = store.setArchived(settled.id, archive = false, now = 300)
    assertEquals(null, restored?.archivedAt)
    assertEquals(ThreadState.SETTLED, restored?.state)
    assertNull(ThreadStore().get(settled.id)!!.archivedAt)
    assertNull(store.setArchived("no-such-thread", archive = true, now = 1))
  }

  @Test
  fun `an archived thread that works again is archived no more`() = withTempHome {
    val store = ThreadStore()
    val id = store.create("/x", "replay", null, "T").id
    store.update(id) { it.copy(state = ThreadState.SETTLED) }
    store.setArchived(id, archive = true, now = 100)
    // Reopened, or a message sent to it by a link: it is in the list again, not hidden while it works.
    store.update(id) { it.copy(state = ThreadState.WORKING) }
    assertNull(store.get(id)!!.archivedAt)
    assertNull(ThreadStore().get(id)!!.archivedAt)
  }

  @Test
  fun `pinning is kept on disk, is not an update of the thread, and stays through settling and reopening`() = withTempHome {
    val store = ThreadStore()
    val created = store.create("/x", "replay", null, "T")
    assertFalse(created.pinned)
    val before = store.revision.value
    store.setPinned(created.id, true)
    assertTrue(store.get(created.id)!!.pinned)
    assertTrue(ThreadStore().get(created.id)!!.pinned)
    assertTrue(store.revision.value > before)
    // The order of the list and "the user did something since" go by the last update: a pin is not one.
    assertEquals(created.updatedAt, store.get(created.id)!!.updatedAt)
    // Pinned again: nothing to write.
    val unchanged = store.revision.value
    store.setPinned(created.id, true)
    assertEquals(unchanged, store.revision.value)
    store.update(created.id) { it.copy(state = ThreadState.SETTLED) }
    assertTrue(store.get(created.id)!!.pinned)
    store.update(created.id) { it.copy(state = ThreadState.IDLE) }
    assertTrue(ThreadStore().get(created.id)!!.pinned)
    store.setPinned(created.id, false)
    assertFalse(ThreadStore().get(created.id)!!.pinned)
    store.setPinned("no-such-thread", true)
  }

  @Test
  fun `a pin is turned round in one step - presses at the same moment each count`() = withTempHome {
    val store = ThreadStore()
    val id = store.create("/x", "replay", null, "T").id
    assertEquals(true, store.togglePin(id))
    assertEquals(false, store.togglePin(id))
    assertNull(store.togglePin("no-such-thread"))
    repeat(20) { round ->
      val presses = (1..4).map { Thread { store.togglePin(id) } }
      presses.forEach { it.start() }
      presses.forEach { it.join() }
      assertFalse(store.get(id)!!.pinned, "round $round")
    }
    store.togglePin(id)
    assertTrue(ThreadStore().get(id)!!.pinned)
  }

  @Test
  fun `line counts are written only while what they were counted for still holds, and leave when the thread's folder or base changes`() = withTempHome {
    val store = ThreadStore()
    val id = store.create("/x", "replay", null, "T").id
    store.update(id) { it.copy(baseCommit = "abc1234", worktreePath = "/w") }
    assertTrue(store.setLines(id, 4 to 1) { it.workDir == "/w" })
    assertEquals(4 to 1, store.get(id)!!.let { it.linesAdded to it.linesRemoved })
    // Counted for a folder the thread no longer works in: not written.
    assertFalse(store.setLines(id, 9 to 9) { it.workDir == "/elsewhere" })
    assertEquals(4 to 1, store.get(id)!!.let { it.linesAdded to it.linesRemoved })
    // Any other change keeps them.
    store.update(id) { it.copy(title = "Renamed") }
    assertEquals(4, store.get(id)!!.linesAdded)
    // The worktree is removed: the counts were about it.
    store.update(id) { it.copy(worktreePath = null) }
    assertEquals(null to null, ThreadStore().get(id)!!.let { it.linesAdded to it.linesRemoved })
    store.setLines(id, 2 to 2)
    store.update(id) { it.copy(baseCommit = "def5678") }
    assertNull(store.get(id)!!.linesAdded)
    assertFalse(store.setLines("no-such-thread", 1 to 1))
  }

  @Test
  fun `counts that cannot be saved still change in the running app`() = withTempHome { home ->
    val store = ThreadStore()
    val id = store.create("/x", "replay", null, "T").id
    store.setLines(id, 4 to 1)
    val folder = home.resolve("threads").resolve(id).toFile()
    folder.setWritable(false)
    try {
      assertTrue(runCatching { store.setLines(id, null) }.isFailure)
      assertNull(store.get(id)!!.linesAdded)
    }
    finally {
      folder.setWritable(true)
    }
  }

  @Test
  fun `the thread in front is marked unread for when it is left - it becomes unread when its tab stops being in front`() = withTempHome {
    val store = ThreadStore()
    val id = store.create("/x", "replay", null, "T").id
    store.update(id) { it.copy(finishedAt = 50, outcome = TurnOutcome.DONE) }
    store.markRead(id, at = 60)
    val updatedAt = store.get(id)!!.updatedAt
    store.markUnread(id, visible = true)
    // Still in front: it is seen, so nothing about "read" changes yet. The wish is kept, on disk too.
    assertEquals(60L to true, store.get(id)!!.let { it.readAt to it.unreadWhenLeft })
    // Looked at again while in front (something happened in it): the wish stays.
    store.markRead(id, at = 70)
    assertEquals(70L to true, store.get(id)!!.let { it.readAt to it.unreadWhenLeft })
    // Its tab stops being in front: unread now, and the wish is used up.
    store.markRead(id, at = 80, leaving = true)
    assertEquals(0L to false, store.get(id)!!.let { it.readAt to it.unreadWhenLeft })
    assertEquals(0L to false, ThreadStore().get(id)!!.let { it.readAt to it.unreadWhenLeft })
    assertEquals(j3.ui.ThreadStatus.DONE_UNREAD, j3.ui.threadStatus(store.get(id)!!))
    assertEquals(updatedAt, store.get(id)!!.updatedAt)
    // Coming back reads it, and leaving again leaves it read.
    store.markRead(id, at = 90)
    store.markRead(id, at = 95, leaving = true)
    assertEquals(95L to false, store.get(id)!!.let { it.readAt to it.unreadWhenLeft })
  }

  @Test
  fun `a reply whose work ended with its session can be marked unread`() = withTempHome {
    val store = ThreadStore()
    val id = store.create("/x", "replay", null, "T").id
    store.update(id) { it.copy(finishedAt = null, turnFinishedAt = 50, outcome = TurnOutcome.DONE, readAt = 60) }
    store.markUnread(id) { false }
    assertEquals(0L, store.get(id)!!.readAt)
  }

  @Test
  fun `whether the thread is in front is asked in the step that writes - a tab left a moment before makes it unread at once`() = withTempHome {
    val store = ThreadStore()
    val id = store.create("/x", "replay", null, "T").id
    store.update(id) { it.copy(finishedAt = 50, outcome = TurnOutcome.DONE, readAt = 60) }
    // The menu was opened on the thread in front; by the time this is written its tab has been left, and read.
    store.markRead(id, at = 70, leaving = true)
    store.markUnread(id) { false }
    assertEquals(0L to false, store.get(id)!!.let { it.readAt to it.unreadWhenLeft })
    // A wish left over on a thread that is not in front is used up by marking it unread, not kept for later.
    store.markRead(id, at = 80)
    store.markUnread(id) { true }
    store.markUnread(id) { false }
    assertEquals(0L to false, store.get(id)!!.let { it.readAt to it.unreadWhenLeft })
  }

  @Test
  fun `a look that was noted for a thread in front is not written once the thread is no longer in front`() = withTempHome {
    val store = ThreadStore()
    val id = store.create("/x", "replay", null, "T").id
    store.update(id) { it.copy(finishedAt = 50, outcome = TurnOutcome.DONE, readAt = 60) }
    store.markUnread(id, visible = true)
    store.markRead(id, at = 70, leaving = true)
    // Queued while the thread was in front, run after its tab was left: it must not read the thread again.
    store.markRead(id, at = 80) { false }
    assertEquals(0L, store.get(id)!!.readAt)
    store.markRead(id, at = 90) { true }
    assertEquals(90L, store.get(id)!!.readAt)
  }

  @Test
  fun `a wish to be unread that the app closed on is applied when the app starts - nothing is in front then`() = withTempHome {
    val store = ThreadStore()
    val id = store.create("/x", "replay", null, "T").id
    store.update(id) { it.copy(finishedAt = 50, outcome = TurnOutcome.DONE, readAt = 60) }
    store.markUnread(id, visible = true)
    val loaded = ThreadStore()
    assertEquals(0L to false, loaded.get(id)!!.let { it.readAt to it.unreadWhenLeft })
    // On disk too, not only in the store that read it.
    assertEquals(0L to false, ThreadStore().get(id)!!.let { it.readAt to it.unreadWhenLeft })
    assertEquals(store.get(id)!!.updatedAt, loaded.get(id)!!.updatedAt)
  }

  @Test
  fun `marking unread for later needs a finished turn, and a thread that is not in front is unread at once as before`() = withTempHome {
    val store = ThreadStore()
    val fresh = store.create("/x", "replay", null, "New thread").id
    store.markUnread(fresh, visible = true)
    assertFalse(store.get(fresh)!!.unreadWhenLeft)
    val done = store.create("/x", "replay", null, "Done").id
    store.update(done) { it.copy(finishedAt = 50, outcome = TurnOutcome.DONE, readAt = 60) }
    store.markUnread(done, visible = false)
    assertEquals(0L to false, store.get(done)!!.let { it.readAt to it.unreadWhenLeft })
    // Leaving a thread nobody marked reads it, as before.
    store.markRead(done, at = 70, leaving = true)
    assertEquals(70L, store.get(done)!!.readAt)
    // Marked for later twice: once is enough, and nothing is written again.
    store.markUnread(done, visible = true)
    val revision = store.revision.value
    store.markUnread(done, visible = true)
    assertEquals(revision, store.revision.value)
    store.markUnread("no-such-thread", visible = true)
    store.markRead("no-such-thread", leaving = true)
  }

  @Test
  fun `only a thread that has finished a turn can be marked unread`() = withTempHome {
    val store = ThreadStore()
    val fresh = store.create("/x", "replay", null, "New thread").id
    store.markUnread(fresh)
    // Nothing was finished, so there is nothing to call unread, and no finished turn is made up.
    assertNull(store.get(fresh)!!.finishedAt)
    assertNull(store.get(fresh)!!.outcome)
    val done = store.create("/x", "replay", null, "New thread").id
    store.update(done) { it.copy(finishedAt = 50, outcome = TurnOutcome.DONE, readAt = 60) }
    store.markUnread(done)
    assertEquals(0, store.get(done)!!.readAt)
    assertEquals(50L, store.get(done)!!.finishedAt)
  }

  @Test
  fun `a transcript that is only peeked at is not kept in memory, and one that is in memory is peeked at as it is`() = j3.withTempHome { home ->
    val id = ThreadStore().let { store ->
      val id = store.create("/x", "replay", null, "T").id
      store.append(id, TranscriptItem.UserMessage("t1-u", "first"))
      store.flush(id)
      id
    }
    val store = ThreadStore()
    assertEquals(listOf("t1-u"), store.peekTranscript(id).map { it.key })
    // Read from the file each time: a line added to the file is seen by the next peek.
    val file = home.resolve("threads").resolve(id).resolve("transcript.jsonl")
    java.nio.file.Files.writeString(file, java.nio.file.Files.readString(file) + """{"type":"AgentMessage","key":"t1-a","text":"second"}""" + "\n")
    assertEquals(listOf("t1-u", "t1-a"), store.peekTranscript(id).map { it.key })
    // What the store holds in memory, written or not yet, is what a peek gives.
    store.append(id, TranscriptItem.AgentMessage("t2-a", "third, not yet on disk"))
    assertEquals(listOf("t1-u", "t1-a", "t2-a"), store.peekTranscript(id).map { it.key })
    assertEquals(store.transcript(id), store.peekTranscript(id))
    assertEquals(emptyList<TranscriptItem>(), store.peekTranscript("no-such-thread"))
  }

  @Test
  fun `peeking at a transcript that cannot be read gives nothing and does not fail`() = j3.withTempHome { home ->
    val store = ThreadStore()
    val id = store.create("/x", "replay", null, "T").id
    // A folder where the file should be: reading it fails, as it does when the thread is deleted at that moment.
    java.nio.file.Files.createDirectories(home.resolve("threads").resolve(id).resolve("transcript.jsonl"))
    assertEquals(emptyList<TranscriptItem>(), store.peekTranscript(id))
  }

  @Test
  fun `a thread found waiting at start-up waits on nothing`() = withTempHome {
    val id = ThreadStore().let { store ->
      val id = store.create("/tmp", "replay", null, "T").id
      store.update(id) { it.copy(state = ThreadState.WAITING, waitingOn = "t1-p1", question = true) }
      id
    }
    val loaded = ThreadStore().get(id)!!
    assertEquals(listOf<Any?>(ThreadState.IDLE, null, false), listOf(loaded.state, loaded.waitingOn, loaded.question))
  }

  private fun filesUnder(dir: java.nio.file.Path): List<String> =
    if (!dir.exists()) emptyList() else Files.walk(dir).use { all -> all.filter { Files.isRegularFile(it) }.map { dir.relativize(it).toString() }.sorted().toList() }

  @Test
  fun `a deletion whose files cannot all be removed still deletes the thread whole, and the rest goes at the next start`() = withTempHome { home ->
    // Removes one file and then fails, as a full removal that is cut off does.
    val store = ThreadStore(removeFolder = { folder ->
      Files.delete(folder.resolve("transcript.jsonl"))
      error("the disk does not answer")
    })
    val id = store.create("/repo", "replay", null, "First").id
    store.append(id, TranscriptItem.UserMessage("u1", "hello"))
    store.flushAll()
    store.delete(id)
    assertNull(store.get(id))
    // Nothing of the thread is left where threads are read from: no half of a thread comes back.
    assertFalse(home.resolve("threads").resolve(id).exists())
    assertEquals(emptyList<J3Thread>(), ThreadStore().list())
    // What could not be removed was j3's own to remove, and is gone soon after the next start.
    val until = System.currentTimeMillis() + 10_000
    // The folder is being removed while it is looked at: a look that fails is taken again.
    fun left() = try { filesUnder(home.resolve("trash")) } catch (_: Exception) { listOf("being removed") }
    var last = left()
    while (last.isNotEmpty() && System.currentTimeMillis() < until) {
      Thread.sleep(20)
      last = left()
    }
    assertEquals(emptyList<String>(), last)
  }

  @Test
  fun `a deletion that cannot begin leaves the thread with its whole transcript`() = withTempHome { home ->
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "First").id
    store.append(id, TranscriptItem.UserMessage("u1", "hello"))
    store.flushAll()
    val before = filesUnder(home.resolve("threads").resolve(id))
    // The place deleted threads are moved to cannot be made.
    Files.writeString(home.resolve("trash"), "in the way")
    org.junit.jupiter.api.Assertions.assertThrows(Exception::class.java) { store.delete(id) }
    assertEquals("First", store.get(id)?.title)
    assertEquals(before, filesUnder(home.resolve("threads").resolve(id)))
    assertEquals(listOf("hello"), ThreadStore().transcript(id).filterIsInstance<TranscriptItem.UserMessage>().map { it.text })
  }

  @Test
  fun `a start removes only what a deletion left behind`() = withTempHome { home ->
    val trash = Files.createDirectories(home.resolve("trash"))
    val left = Files.createDirectories(trash.resolve("thread-abc-0123456789abcdef0123456789abcdef"))
    Files.writeString(left.resolve("transcript.jsonl"), "x")
    Files.writeString(left.resolve(".j3-deleted"), "")
    // Named as a deletion names a folder, and not marked as one that a deletion moved: it is not j3's to remove.
    val unmarked = Files.createDirectories(trash.resolve("thread-abc-fedcba9876543210fedcba9876543210"))
    Files.writeString(unmarked.resolve("transcript.jsonl"), "x")
    val foreign = Files.createDirectories(trash.resolve("something else"))
    Files.writeString(foreign.resolve("keep.txt"), "x")
    Files.writeString(trash.resolve("note.txt"), "x")
    val kept = ThreadStore().create("/repo", "replay", null, "Kept").id
    val until = System.currentTimeMillis() + 10_000
    while (left.exists() && System.currentTimeMillis() < until) Thread.sleep(20)
    assertFalse(left.exists())
    assertTrue(unmarked.resolve("transcript.jsonl").exists())
    assertTrue(foreign.resolve("keep.txt").exists())
    assertTrue(trash.resolve("note.txt").exists())
    assertEquals("Kept", ThreadStore().get(kept)?.title)
  }

  @Test
  fun `a deletion does not write through a link that lies where its mark goes`() = withTempHome { home ->
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "First").id
    val outside = Files.writeString(home.resolve("outside.txt"), "the user's own file")
    Files.createSymbolicLink(home.resolve("threads").resolve(id).resolve(".j3-deleted"), outside)
    val failure = org.junit.jupiter.api.Assertions.assertThrows(java.io.IOException::class.java) { store.delete(id) }
    assertTrue(failure.message.orEmpty().contains("not a file that j3 made"), failure.message)
    assertEquals("the user's own file", Files.readString(outside))
    assertEquals("First", store.get(id)?.title)
    assertTrue(home.resolve("threads").resolve(id).resolve("thread.json").exists())
  }

  @Test
  fun `a mark that an earlier deletion left behind does not stop the next deletion`() = withTempHome { home ->
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "First").id
    // The mark that was left is a second name of a file elsewhere: what is written to it changes that file.
    val elsewhere = Files.writeString(home.resolve("elsewhere.txt"), "kept as it is")
    Files.createLink(home.resolve("threads").resolve(id).resolve(".j3-deleted"), elsewhere)
    store.delete(id)
    assertNull(store.get(id))
    assertFalse(home.resolve("threads").resolve(id).exists())
    assertEquals("kept as it is", Files.readString(elsewhere))
  }

  @Test
  fun `a thread whose folder is a link to another place is not deleted, and nothing is made in that place`() = withTempHome { home ->
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "First").id
    val folder = home.resolve("threads").resolve(id)
    val outside = home.resolve("outside")
    Files.move(folder, outside)
    Files.createSymbolicLink(folder, outside)
    val failure = org.junit.jupiter.api.Assertions.assertThrows(java.io.IOException::class.java) { store.delete(id) }
    assertTrue(failure.message.orEmpty().contains("is a link"), failure.message)
    assertEquals(listOf("thread.json"), filesUnder(outside))
    assertTrue(Files.isSymbolicLink(folder))
    assertEquals("First", store.get(id)?.title)
  }

  @Test
  fun `a move that fails while the thread's folder is there is a failed deletion - the thread and its snapshots stay`() = withTempHome { home ->
    val snapshotsRemoved = ArrayList<String>()
    val trash = home.resolve("trash")
    // The place deleted threads are moved to goes away between its making and the move.
    val store = ThreadStore(deleteCheckpoints = { snapshotsRemoved += it.id }, moveFolder = { from, to ->
      Files.delete(trash)
      Files.move(from, to, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
    })
    val id = store.create("/repo", "replay", null, "First").id
    store.append(id, TranscriptItem.UserMessage("u1", "hello"))
    store.flushAll()
    org.junit.jupiter.api.Assertions.assertThrows(java.nio.file.NoSuchFileException::class.java) { store.delete(id) }
    assertEquals("First", store.get(id)?.title)
    assertEquals(emptyList<String>(), snapshotsRemoved)
    assertEquals(listOf("thread.json", "transcript.jsonl"), filesUnder(home.resolve("threads").resolve(id)))
    assertEquals(listOf("hello"), ThreadStore().transcript(id).filterIsInstance<TranscriptItem.UserMessage>().map { it.text })
  }

  @Test
  fun `a thread whose folder is gone is deleted from the records`() = withTempHome { home ->
    val snapshotsRemoved = ArrayList<String>()
    val store = ThreadStore(deleteCheckpoints = { snapshotsRemoved += it.id })
    val id = store.create("/repo", "replay", null, "First").id
    removeWhole(home.resolve("threads").resolve(id))
    store.delete(id)
    assertNull(store.get(id))
    assertEquals(listOf(id), snapshotsRemoved)
  }

  private fun record(home: java.nio.file.Path, folder: String, id: String, title: String = "Planted", state: String = "IDLE"): java.nio.file.Path {
    val dir = Files.createDirectories(home.resolve("threads").resolve(folder))
    val quoted = kotlinx.serialization.json.JsonPrimitive(id).toString()
    Files.writeString(dir.resolve("thread.json"),
      """{"id":$quoted,"title":"$title","projectPath":"/repo","agentId":"replay","modelId":null,"state":"$state","sessionId":null,"createdAt":1,"updatedAt":2}""")
    return dir
  }

  @Test
  fun `a record whose id is not the name of its folder is not loaded, and stays on disk`() = withTempHome { home ->
    val real = ThreadStore().create("/repo", "replay", null, "Real").id
    val other = "00000000-0000-4000-8000-000000000002"
    // Each claims to be another thread, no thread, or a place outside its folder.
    val planted = listOf(record(home, other, real), record(home, "00000000-0000-4000-8000-000000000003", ""),
                         record(home, "00000000-0000-4000-8000-000000000004", ".."), record(home, "00000000-0000-4000-8000-000000000005", "a/b"),
                         record(home, "not-generated", "not-generated"))
    val records = planted.map { Files.readString(it.resolve("thread.json")) }
    val store = ThreadStore()
    assertEquals(listOf("Real"), store.list().map { it.title })
    assertEquals("Real", store.get(real)!!.title)
    assertEquals(planted.map { it.fileName.toString() }.sorted(), store.notLoaded.sorted())
    assertEquals(records, planted.map { Files.readString(it.resolve("thread.json")) })
  }

  @Test
  fun `a link in the store is not a thread's folder - nothing is loaded from where it leads, and nothing is written there`() = withTempHome { home ->
    val id = "00000000-0000-4000-8000-000000000006"
    val outside = Files.createDirectories(home.resolve("outside"))
    Files.createDirectories(home.resolve("threads"))
    val record = """{"id":"$id","title":"Linked","projectPath":"/repo","agentId":"replay","modelId":null,"state":"WORKING","sessionId":null,"createdAt":1,"updatedAt":2}"""
    Files.writeString(outside.resolve("thread.json"), record)
    Files.createSymbolicLink(home.resolve("threads").resolve(id), outside)
    val store = ThreadStore()
    assertNull(store.get(id))
    // A thread found working is written again as interrupted: this one was not.
    assertEquals(record, Files.readString(outside.resolve("thread.json")))
  }

  @Test
  fun `an id in other capitals is not the thread, also where the disk takes it for the same folder`() = withTempHome { home ->
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "Kept").id
    val shouted = id.uppercase()
    // Only a disk that takes both spellings for one folder is asked: on any other, the id names no folder at all.
    org.junit.jupiter.api.Assumptions.assumeTrue(shouted != id && Files.exists(home.resolve("threads").resolve(shouted)))
    org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException::class.java) { store.delete(shouted) }
    assertEquals("Kept", store.get(id)?.title)
    assertTrue(home.resolve("threads").resolve(id).resolve("thread.json").exists())
  }

  @Test
  fun `a record that names a place outside its folder is not written there when the store starts`() = withTempHome { home ->
    // A thread found working is written again as interrupted: to the place its id names.
    record(home, "00000000-0000-4000-8000-000000000004", "..", state = "WORKING")
    record(home, "00000000-0000-4000-8000-000000000003", "", state = "WORKING")
    ThreadStore()
    assertFalse(home.resolve("thread.json").exists())
    assertFalse(home.resolve("threads").resolve("thread.json").exists())
  }

  @Test
  fun `a deletion takes only a folder of that name in the store - an id that names another place is refused`() = withTempHome { home ->
    val store = ThreadStore()
    val kept = store.create("/repo", "replay", null, "Kept").id
    Files.createDirectories(home.resolve("worktrees"))
    for (id in listOf("", ".", "..", "../worktrees", "$kept/", "$kept/..", "/", home.resolve("worktrees").toString())) {
      org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException::class.java, { store.delete(id) }, "'$id'")
    }
    assertEquals(listOf("Kept"), store.list().map { it.title })
    assertTrue(home.resolve("threads").resolve(kept).resolve("thread.json").exists())
    assertTrue(home.resolve("worktrees").exists())
    assertFalse(home.resolve("trash").exists())
  }

  @Test
  fun `the notice about threads that were not loaded counts them, and there is none without any`() {
    assertNull(notLoadedNotice(0, java.nio.file.Path.of("/h/threads")))
    assertEquals("1 thread was not loaded: its record cannot be used. It is kept in /h/threads.", notLoadedNotice(1, java.nio.file.Path.of("/h/threads")))
    assertEquals("3 threads were not loaded: their records cannot be used. They are kept in /h/threads.", notLoadedNotice(3, java.nio.file.Path.of("/h/threads")))
  }

  @Test
  fun `a thread is deleted only if it is still what the caller took it for, asked in the step that deletes`() = withTempHome { home ->
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "First").id
    val folder = home.resolve("threads").resolve(id)
    store.update(id) { it.copy(title = "Renamed") }
    // Asked about the thread as it is now, not as it was listed.
    var asked: String? = null
    assertFalse(store.deleteIf(id) { asked = it.title; false })
    assertEquals("Renamed", asked)
    assertEquals("Renamed", store.get(id)?.title)
    assertTrue(folder.resolve("thread.json").exists())
    assertTrue(store.deleteIf(id) { true })
    assertNull(store.get(id))
    assertFalse(folder.exists())
    // A thread that is not there is not asked about.
    assertFalse(store.deleteIf(id) { error("asked") })
  }

  @Test
  fun `a file written to the folder of a thread while its deletion asks is seen by it, or comes too late`() = withTempHome { home ->
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "First").id
    val folder = home.resolve("threads").resolve(id)
    val inside = java.util.concurrent.CountDownLatch(1)
    val go = java.util.concurrent.CountDownLatch(1)
    // A draft is being written, as a view writes it: with the thread held in place.
    val writer = kotlin.concurrent.thread(isDaemon = true) {
      store.ifExists(id) {
        inside.countDown()
        go.await()
        Files.writeString(folder.resolve("draft.json"), "{}")
      }
    }
    assertTrue(inside.await(20, java.util.concurrent.TimeUnit.SECONDS))
    val deleted = java.util.concurrent.CompletableFuture<Boolean>()
    val deleter = kotlin.concurrent.thread(isDaemon = true) { deleted.complete(store.deleteIf(id) { !folder.resolve("draft.json").exists() }) }
    // The deletion stands at the store's lock: it does not look at the folder between the write's check and its file.
    val end = System.nanoTime() + 20_000_000_000L
    while (deleter.state != Thread.State.BLOCKED) {
      check(System.nanoTime() < end) { "The deletion did not reach the lock." }
      Thread.onSpinWait()
    }
    go.countDown()
    writer.join()
    assertFalse(deleted.get())
    assertTrue(folder.resolve("draft.json").exists())
    assertEquals("First", store.get(id)?.title)
  }

  // --- Codex on Task Z.6 -------------------------------------------------------------------------------------------

  @Test
  fun `an item that must be on the disk is written and shown in one step, or neither`() = j3.withTempHome {
    val store = ThreadStore()
    val id = store.create("/tmp/p", "replay", null, "t").id
    val log = j3.J3Paths.threads().resolve(id).resolve("transcript.jsonl")
    fun onDisk() = ThreadStore().transcript(id).map { it.key }
    store.append(id, TranscriptItem.Notice("n1", "one", isError = false))
    // What waited is written first, then the item, and both are on the disk when it returns.
    assertTrue(store.appendFlushed(id, TranscriptItem.Notice("n2", "two", isError = false)))
    assertEquals(listOf("n1", "n2"), onDisk())
    assertEquals(listOf("n1", "n2"), store.transcript(id).map { it.key })
    // A disk that takes nothing: nothing is shown that is not written, with something waiting and with nothing waiting.
    store.append(id, TranscriptItem.Notice("n3", "three", isError = false))
    val perms = java.nio.file.Files.getPosixFilePermissions(log)
    java.nio.file.Files.setPosixFilePermissions(log, setOf(java.nio.file.attribute.PosixFilePermission.OWNER_READ))
    try {
      assertFalse(store.appendFlushed(id, TranscriptItem.Notice("n4", "four", isError = false)))
      assertFalse(store.appendFlushed(id, TranscriptItem.Notice("n2", "two, changed", isError = false)))
      assertEquals(listOf("n1", "n2", "n3"), store.transcript(id).map { it.key })
      assertEquals("two", (store.transcript(id)[1] as TranscriptItem.Notice).text)
    }
    finally {
      java.nio.file.Files.setPosixFilePermissions(log, perms)
    }
    // The disk takes it again: what waited was not lost, and what was refused is not written after all.
    store.flush(id)
    assertEquals(listOf("n1", "n2", "n3"), onDisk())
    // Codex on the fix: a thread whose folder is gone has nothing written, and is not told that it has.
    val gone = store.create("/tmp/p", "replay", null, "gone").id
    j3.J3Paths.threads().resolve(gone).toFile().deleteRecursively()
    assertFalse(store.appendFlushed(gone, TranscriptItem.Notice("n1", "one", isError = false)))
    assertEquals(emptyList<String>(), store.transcript(gone).map { it.key })
  }

  @Test
  fun `Mark Read reads a thread now and takes back a wish to be unread when its tab is left`() = withTempHome {
    val store = ThreadStore()
    val id = store.create("/x", "replay", null, "T").id
    store.update(id) { it.copy(finishedAt = 50, outcome = TurnOutcome.DONE) }
    val updatedAt = store.get(id)!!.updatedAt
    store.markSeen(id, at = 70)
    assertEquals(70L to false, store.get(id)!!.let { it.readAt to it.unreadWhenLeft })
    // In front, marked unread, then marked read again: leaving the tab leaves it read.
    store.markUnread(id, visible = true)
    store.markSeen(id, at = 80)
    store.markRead(id, at = 90, leaving = true)
    assertEquals(90L to false, store.get(id)!!.let { it.readAt to it.unreadWhenLeft })
    assertEquals(90L to false, ThreadStore().get(id)!!.let { it.readAt to it.unreadWhenLeft })
    // Not a change of the thread itself.
    assertEquals(updatedAt, store.get(id)!!.updatedAt)
    store.markSeen("gone", at = 1)
  }

  @Test
  fun `a colour label is kept with the thread, by its name, and taken off again`() = withTempHome {
    val store = ThreadStore()
    val id = store.create("/x", "replay", null, "T").id
    val updatedAt = store.get(id)!!.updatedAt
    assertEquals(null, store.get(id)!!.label)
    store.setLabel(id, " purple ")
    assertEquals("Purple", store.get(id)!!.label)
    assertEquals("Purple", ThreadStore().get(id)!!.label)
    assertEquals(updatedAt, store.get(id)!!.updatedAt)
    // A name that is no label takes the label off, as the default does.
    store.setLabel(id, "Mauve")
    assertEquals(null, store.get(id)!!.label)
    store.setLabel(id, "Green")
    store.setLabel(id, null)
    assertEquals(null, ThreadStore().get(id)!!.label)
    store.setLabel("gone", "Red")
  }

  @Test
  fun `a turn cut off by a crash needs the user`() = withTempHome { home ->
    val id = "00000000-0000-4000-8000-000000000021"
    val dir = home.resolve("threads").resolve(id)
    Files.createDirectories(dir)
    Files.writeString(dir.resolve("thread.json"),
      """{"id":"$id","title":"New","projectPath":"/repo","agentId":"replay","modelId":null,"state":"WORKING","sessionId":null,"createdAt":1,"updatedAt":2}""")
    val thread = ThreadStore().get(id)!!
    assertEquals(2L, thread.finishedAt)
    assertEquals(listOf(id), j3.attention.needsYou(listOf(thread), null as String?).map { it.id })
  }

  @Test
  fun `a thread that was not cut off keeps its end`() = withTempHome { home ->
    val id = "00000000-0000-4000-8000-000000000022"
    val dir = home.resolve("threads").resolve(id)
    Files.createDirectories(dir)
    Files.writeString(dir.resolve("thread.json"),
      """{"id":"$id","title":"New","projectPath":"/repo","agentId":"replay","modelId":null,"state":"IDLE","sessionId":null,"createdAt":1,"updatedAt":2,"finishedAt":1}""")
    assertEquals(1L, ThreadStore().get(id)!!.finishedAt)
  }

  @Test
  fun `a transcript read for the first time does not hold the store's lock`() = withTempHome {
    val first = ThreadStore()
    val reading = first.create("/repo", "replay", null, "Reading").id
    val other = first.create("/repo", "replay", null, "Other").id
    first.append(reading, TranscriptItem.UserMessage("u1", "hello"))
    first.flush(reading)
    val inRead = java.util.concurrent.CountDownLatch(1)
    val release = java.util.concurrent.CountDownLatch(1)
    val store = object : ThreadStore() {
      override fun beforeFirstRead(id: String) {
        if (id != reading) return
        inRead.countDown()
        release.await()
      }
    }
    val result = java.util.concurrent.CompletableFuture<List<String>>()
    val reader = Thread { result.complete(store.transcript(reading).map { it.key }) }
    reader.start()
    try {
      assertTrue(inRead.await(10, java.util.concurrent.TimeUnit.SECONDS))
      val appended = java.util.concurrent.CompletableFuture<Unit>()
      Thread { store.append(other, TranscriptItem.UserMessage("o1", "meanwhile")); appended.complete(Unit) }.start()
      appended.get(10, java.util.concurrent.TimeUnit.SECONDS)
      // An append to the thread that is being read wins over the file that was read before it.
      store.append(reading, TranscriptItem.UserMessage("u2", "later"))
    }
    finally {
      release.countDown()
    }
    assertEquals(listOf("u1", "u2"), result.get(10, java.util.concurrent.TimeUnit.SECONDS))
    assertEquals(listOf("u1", "u2"), store.transcript(reading).map { it.key })
    assertEquals(listOf("o1"), store.transcript(other).map { it.key })
  }

  @Test
  fun `an item appended while a first read waits to be put in is not hidden by that read`() = withTempHome { home ->
    val first = ThreadStore()
    val id = first.create("/repo", "replay", null, "Reading").id
    first.append(id, TranscriptItem.UserMessage("u1", "hello"))
    first.append(id, TranscriptItem.UserMessage("u2", "again"))
    first.flush(id)
    val file = home.resolve("threads").resolve(id).resolve("transcript.jsonl")
    val read = java.util.concurrent.CountDownLatch(1)
    val resume = java.util.concurrent.CountDownLatch(1)
    val store = object : ThreadStore() {
      override fun afterFirstRead(id: String) {
        read.countDown()
        resume.await()
      }
    }
    val result = java.util.concurrent.CompletableFuture<List<String>>()
    Thread { result.complete(store.transcript(id).map { it.key }) }.start()
    try {
      assertTrue(read.await(10, java.util.concurrent.TimeUnit.SECONDS))
      // The file can be written but not read: the append cannot load the transcript, and writes its line to the disk.
      assertTrue(file.toFile().setReadable(false))
      try {
        store.append(id, TranscriptItem.UserMessage("u3", "meanwhile"))
      }
      finally {
        file.toFile().setReadable(true)
      }
    }
    finally {
      resume.countDown()
    }
    assertEquals(listOf("u1", "u2", "u3"), result.get(10, java.util.concurrent.TimeUnit.SECONDS))
    assertEquals(listOf("u1", "u2", "u3"), store.transcript(id).map { it.key })
    store.remove(id, "u1")
    assertEquals(listOf("u2", "u3"), store.transcript(id).map { it.key })
    assertEquals(listOf("u2", "u3"), ThreadStore().transcript(id).map { it.key })
  }

  @Test
  fun `a thread file and a transcript from before starting threads read with no link and no note`() = withTempHome { home ->
    val old = "00000000-0000-4000-8000-0000000000c1"
    val dir = home.resolve("threads").resolve(old)
    Files.createDirectories(dir)
    Files.writeString(dir.resolve("thread.json"),
      """{"id":"$old","title":"Old","projectPath":"/repo","agentId":"replay","modelId":null,"state":"IDLE","sessionId":null,"createdAt":1,"updatedAt":2}""")
    Files.writeString(dir.resolve("transcript.jsonl"), """{"type":"FromThread","key":"f1","fromThread":"x","fromTitle":"X","fromAgent":"replay","text":"hi"}""" + "\n")
    val store = ThreadStore()
    val thread = store.get(old)!!
    assertEquals(null, thread.startedBy)
    assertFalse(thread.firstTurnNoted)
    assertEquals(listOf(TranscriptItem.FromThread("f1", "x", "X", "replay", "hi")), store.transcript(old))
    assertFalse((store.transcript(old).single() as TranscriptItem.FromThread).note)
  }

  @Test
  fun `the link to the starter and the three items of starting are written and read back`() = withTempHome {
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "Child").id
    store.update(id) { it.copy(startedBy = StartedBy("t-1", "Parent"), firstTurnNoted = true) }
    val items = listOf(
      TranscriptItem.TalkStart("s1", "replay", "worktree", "SUPERVISED", "Review", "Look", 2, "started", "t-2", 5L),
      TranscriptItem.TalkStart("s2", "replay", "this folder", "AUTO", "Review", "Look", 1),
      TranscriptItem.StartedStopped("s3", "t-2", "Review", 7L),
      TranscriptItem.StoppedBy("s4", "t-1", "Parent", 8L),
      TranscriptItem.FromThread("s5", "t-2", "Review", "replay", "It ended.", note = true),
    )
    for (item in items) store.append(id, item)
    store.flush(id)
    val again = ThreadStore()
    assertEquals(StartedBy("t-1", "Parent"), again.get(id)!!.startedBy)
    assertTrue(again.get(id)!!.firstTurnNoted)
    assertEquals(items, again.transcript(id))
  }

  @Test
  fun `a line of a kind of a later build stays unread next to the starting items, and is kept in the file`() = withTempHome { home ->
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "First").id
    val file = home.resolve("threads").resolve(id).resolve("transcript.jsonl")
    val later = """{"type":"StartedLater","key":"k"}"""
    val stopped = kotlinx.serialization.json.Json.encodeToString(TranscriptItem.serializer(), TranscriptItem.StoppedBy("s4", "t-1", "Parent", 8L))
    Files.writeString(file, later + "\n" + stopped + "\n")
    assertEquals(listOf(TranscriptItem.StoppedBy("s4", "t-1", "Parent", 8L)), store.transcript(id))
    store.append(id, TranscriptItem.AgentMessage("a1", "b"))
    store.remove(id, "a1")
    assertEquals(listOf(later, stopped), Files.readAllLines(file))
  }

  @Test
  fun `issue 25 - createIf looks at a thread in the step that makes the new one, and a refusal makes nothing`() = withTempHome {
    val store = ThreadStore()
    val a = store.create("/p", "replay", null, "A")
    val (none, why) = store.createIf(a.id, { now -> if (now?.title == "A") "no" else null }, "/p", "replay", null, "B")
    assertEquals(null to "no", none to why)
    assertEquals(1, store.list().size)
    val (made, nothing) = store.createIf(a.id, { null }, "/p", "replay", null, "C")
    assertEquals(null, nothing)
    assertEquals("C", store.get(made!!.id)?.title)
    // A thread that is not there is looked at as null.
    assertEquals(null to "gone", store.createIf("t-none", { now -> if (now == null) "gone" else null }, "/p", "replay", null, "D"))
  }

  @Test
  fun `peekTranscriptOrNull is null for a file that cannot be read and peekTranscript still gives an empty list`() = withTempHome { home ->
    val id = ThreadStore().create("/repo", "replay", null, "T").id
    val file = home.resolve("threads").resolve(id).resolve("transcript.jsonl")
    Files.deleteIfExists(file)
    // A folder in the place of the file: it is there, and it cannot be read as a file.
    Files.createDirectories(file)
    val store = ThreadStore()
    assertNull(store.peekTranscriptOrNull(id))
    assertEquals(emptyList<TranscriptItem>(), store.peekTranscript(id))
    // A thread that has no transcript yet has nothing in it: that is not a failed read.
    val fresh = store.create("/repo", "replay", null, "New").id
    assertEquals(emptyList<TranscriptItem>(), store.peekTranscriptOrNull(fresh))
    // A thread that is not there has nothing either.
    assertEquals(emptyList<TranscriptItem>(), store.peekTranscriptOrNull("gone"))
  }

  @Test
  fun `a transcript whose folder cannot be looked into is not read as empty`() = withTempHome { home ->
    val id = ThreadStore().create("/repo", "replay", null, "T").id
    val folder = home.resolve("threads").resolve(id)
    val store = ThreadStore()
    val before = Files.getPosixFilePermissions(folder)
    Files.setPosixFilePermissions(folder, emptySet())
    try {
      // Whether the file is there cannot be told: j3 does not know what the thread asks.
      assertNull(store.peekTranscriptOrNull(id))
    }
    finally {
      Files.setPosixFilePermissions(folder, before)
    }
  }

  @Test
  fun `the reviewer of a thread is on the disk first, moves nothing in the list, and stays when the thread changes its agent`() = withTempHome { home ->
    val store = ThreadStore()
    val thread = store.create("/repo", "claude", null, "T")
    assertNull(thread.reviewer)
    val codex = ReviewerPick(AgentIdentity("codex"), "Codex")
    val picked = store.setReviewer(thread.id, codex)!!
    assertEquals(codex to thread.updatedAt, picked.reviewer to picked.updatedAt)
    assertNull(store.setReviewer(thread.id, codex), "nothing changed")
    assertNull(store.setReviewer("gone", codex))
    assertEquals(codex, ThreadStore().get(thread.id)?.reviewer)
    val definitions = j3.agents.AgentDefinitions
    val switched = j3.sessions.switched(picked, definitions.claude, definitions.codex, j3.permissions.PermissionMode.SUPERVISED, emptyList()) { 1L }
    assertEquals("codex" to codex, switched.agentId to switched.reviewer)
    // A disk that refuses leaves the pick from before, in memory too.
    val folder = home.resolve("threads").resolve(thread.id)
    val open = Files.getPosixFilePermissions(folder)
    Files.setPosixFilePermissions(folder, java.nio.file.attribute.PosixFilePermissions.fromString("r-x------"))
    try { org.junit.jupiter.api.assertThrows<java.io.IOException> { store.setReviewer(thread.id, null) } }
    finally { Files.setPosixFilePermissions(folder, open) }
    assertEquals(codex, store.get(thread.id)?.reviewer)
    assertNull(store.setReviewer(thread.id, null)!!.reviewer)
    // A review is not reviewed again.
    val review = store.create("/repo", "codex", null, "Review: T", review = ReviewMark(of = j3.review.ReviewOf(thread.id, "T", ""), reviewer = AgentIdentity("codex")))
    assertNull(store.setReviewer(review.id, codex))
    assertEquals(true to AgentIdentity("codex"), ThreadStore().get(review.id)!!.let { it.isReview to it.openingAs })
  }

  @Test
  fun `picks of two windows go one after the other, and the last one is on the disk`() = withTempHome { _ ->
    val store = ThreadStore()
    val id = store.create("/repo", "claude", null, "T").id
    val names = List(24) { "A$it" }
    val pool = java.util.concurrent.Executors.newFixedThreadPool(8)
    try { names.map { name -> pool.submit { store.setReviewer(id, ReviewerPick(AgentIdentity(name), name)) } }.forEach { it.get() } }
    finally { pool.shutdown() }
    val last = store.get(id)?.reviewer
    assertTrue(last?.name in names)
    assertEquals(last, ThreadStore().get(id)?.reviewer)
  }
}
