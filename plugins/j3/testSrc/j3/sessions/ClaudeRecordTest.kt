package j3.sessions

import j3.threads.BackgroundState
import j3.threads.TRIAL_PATH
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

private const val SESSION = "406ae945-834c-41fb-8951-8ed0d0d8dd48"
private const val PROJECT = "-private-tmp-j3-spike-work"
private const val TASK = "bii5195wh"

/** The line of Claude's record that the spec quotes: the end of the task of the trial of 2026-12-10. */
internal const val RECORDED_END =
  """{"type":"queue-operation","operation":"enqueue","timestamp":"2026-12-09T22:10:53.626Z","sessionId":"406ae945-…","content":"<task-notification>\n<task-id>bii5195wh</task-id>\n<tool-use-id>toolu_01Hs…</tool-use-id>\n<output-file>…/tasks/bii5195wh.output</output-file>\n<status>completed</status>\n<summary>Background command \"Wait 25 seconds, then print a marker\" completed (exit code 0)</summary>\n</task-notification>"}"""

class ClaudeRecordTest {
  @TempDir lateinit var temp: Path

  private val place = TaskPlace(PROJECT, SESSION, TASK)

  /** A config folder with the record of the trial's session in it. */
  private fun config(): Path {
    val config = temp.resolve("config")
    Files.createDirectories(config.resolve("projects").resolve(PROJECT))
    Files.writeString(config.resolve("projects").resolve(PROJECT).resolve("$SESSION.jsonl"), "{}\n")
    return config
  }

  @Test
  fun `a single name is one name of a folder or a file`() {
    for (name in listOf("a", PROJECT, SESSION, "a b", "...", "x".repeat(255))) assertTrue(singleName(name), name)
    for (name in listOf("", ".", "..", "a/b", "/", "a\\b", "a\nb", "a\u0000b", "\t", "x".repeat(256))) assertFalse(singleName(name), name)
  }

  @Test
  fun `the output path of the trial gives the project, the session and the task`() {
    assertEquals(place, taskPlace(TRIAL_PATH, TASK, SESSION))
  }

  @Test
  fun `an output path of any other shape gives no place`() {
    assertNull(taskPlace(TRIAL_PATH, TASK, "another-session"))
    assertNull(taskPlace(TRIAL_PATH, TASK, null))
    assertNull(taskPlace("/tmp/$PROJECT/$SESSION/tasks/other.output", TASK, SESSION))
    assertNull(taskPlace("/tmp/$PROJECT/$SESSION/tasks/$TASK.txt", TASK, SESSION))
    assertNull(taskPlace("/tmp/$PROJECT/$SESSION/task/$TASK.output", TASK, SESSION))
    assertNull(taskPlace("tmp/$PROJECT/$SESSION/tasks/$TASK.output", TASK, SESSION))
    assertNull(taskPlace("/tmp/$PROJECT/../$PROJECT/$SESSION/tasks/$TASK.output", TASK, SESSION))
    assertNull(taskPlace("/tmp/$PROJECT/$SESSION/tasks/../tasks/$TASK.output", TASK, SESSION))
    assertNull(taskPlace("/tmp/$PROJECT/./$SESSION/tasks/$TASK.output", TASK, SESSION))
    assertNull(taskPlace("/tmp/$PROJECT//$SESSION/tasks/$TASK.output", TASK, SESSION))
    assertNull(taskPlace("/tmp/../$SESSION/tasks/$TASK.output", TASK, SESSION))
    assertNull(taskPlace("/tmp/a\\b/$SESSION/tasks/$TASK.output", TASK, SESSION))
    // Too short to have a project.
    assertNull(taskPlace("/$SESSION/tasks/$TASK.output", TASK, SESSION))
    assertNull(taskPlace("", TASK, SESSION))
    assertNull(taskPlace("/tmp/$PROJECT/$SESSION/tasks/..output", ".", SESSION))
  }

  @Test
  fun `the shortest path that has all four names gives a place`() {
    assertEquals(TaskPlace("p", "s", "t"), taskPlace("/p/s/tasks/t.output", "t", "s"))
  }

  @Test
  fun `the config folder is the variable when it is an absolute path, else the folder in the home`() {
    val home = Path.of("/home/u")
    assertEquals(Path.of("/etc/claude"), claudeConfigDir(mapOf("CLAUDE_CONFIG_DIR" to "/etc/claude"), home))
    assertEquals(home.resolve(".claude"), claudeConfigDir(mapOf("CLAUDE_CONFIG_DIR" to "relative/claude"), home))
    assertEquals(home.resolve(".claude"), claudeConfigDir(mapOf("CLAUDE_CONFIG_DIR" to ""), home))
    assertEquals(home.resolve(".claude"), claudeConfigDir(mapOf("CLAUDE_CONFIG_DIR" to "/etc/\u0000"), home))
    assertEquals(home.resolve(".claude"), claudeConfigDir(emptyMap(), home))
  }

  @Test
  fun `the record file of a session is found in its project folder`() {
    val config = config()
    assertEquals(config.toRealPath().resolve("projects").resolve(PROJECT).resolve("$SESSION.jsonl"), recordFile(config, place))
  }

  @Test
  fun `a record that is not there, or is a folder, is no file`() {
    val config = config()
    assertNull(recordFile(config, place.copy(sessionId = "missing")))
    assertNull(recordFile(config, place.copy(project = "missing")))
    Files.createDirectories(config.resolve("projects").resolve(PROJECT).resolve("folder.jsonl"))
    assertNull(recordFile(config, place.copy(sessionId = "folder")))
    assertNull(recordFile(temp.resolve("no-config"), place))
  }

  @Test
  fun `a record that a link takes out of the projects folder is no file`() {
    val config = config()
    val outside = Files.createDirectories(temp.resolve("outside"))
    Files.writeString(outside.resolve("linked.jsonl"), "{}\n")
    Files.createSymbolicLink(config.resolve("projects").resolve(PROJECT).resolve("linked.jsonl"), outside.resolve("linked.jsonl"))
    assertNull(recordFile(config, place.copy(sessionId = "linked")))
    // The project folder is a link to a folder outside.
    Files.createSymbolicLink(config.resolve("projects").resolve("away"), outside)
    assertNull(recordFile(config, TaskPlace("away", "linked", TASK)))
  }

  @Test
  fun `a record reached through a link that stays inside the projects folder is found`() {
    val config = config()
    val projects = config.resolve("projects")
    // The answer is the real path: it has no link in it at the moment of the check.
    val real = projects.toRealPath().resolve(PROJECT).resolve("$SESSION.jsonl")
    Files.createSymbolicLink(projects.resolve("alias"), projects.resolve(PROJECT))
    assertEquals(real, recordFile(config, TaskPlace("alias", SESSION, TASK)))
    Files.createSymbolicLink(projects.resolve(PROJECT).resolve("again.jsonl"), projects.resolve(PROJECT).resolve("$SESSION.jsonl"))
    assertEquals(real, recordFile(config, place.copy(sessionId = "again")))
  }

  @Test
  fun `a record whose real file is not two names under the projects folder is no file`() {
    val config = config()
    val projects = config.resolve("projects")
    // Deeper: the folder that is opened first would not be the projects folder.
    val deep = Files.createDirectories(projects.resolve(PROJECT).resolve("deep"))
    Files.writeString(deep.resolve("d.jsonl"), "{}\n")
    Files.createSymbolicLink(projects.resolve(PROJECT).resolve("deeper.jsonl"), deep.resolve("d.jsonl"))
    assertNull(recordFile(config, place.copy(sessionId = "deeper")))
    Files.createSymbolicLink(projects.resolve("deep-project"), deep)
    assertNull(recordFile(config, TaskPlace("deep-project", "d", TASK)))
    // Less deep: a file of the projects folder itself.
    Files.writeString(projects.resolve("top.jsonl"), "{}\n")
    Files.createSymbolicLink(projects.resolve(PROJECT).resolve("upper.jsonl"), projects.resolve("top.jsonl"))
    assertNull(recordFile(config, place.copy(sessionId = "upper")))
  }

  private fun read(file: Path): String = openRecord(file).use { channel ->
    val bytes = java.nio.ByteBuffer.allocate(64)
    channel.read(bytes)
    String(bytes.array(), 0, bytes.position())
  }

  @Test
  fun `the record that was found is opened and read`() {
    val config = config()
    assertEquals("{}\n", read(recordFile(config, place)!!))
  }

  @Test
  fun `a record whose name became a link after the check is not opened`() {
    val config = config()
    val found = recordFile(config, place)!!
    val secret = Files.writeString(temp.resolve("secret.txt"), "secret\n")
    Files.delete(found)
    Files.createSymbolicLink(found, secret)
    assertThrows(java.io.IOException::class.java) { read(found) }
  }

  @Test
  fun `a record whose project folder became a link after the check is not opened`() {
    val config = config()
    val found = recordFile(config, place)!!
    val outside = Files.createDirectories(temp.resolve("outside"))
    Files.writeString(outside.resolve("$SESSION.jsonl"), "secret\n")
    Files.move(found.parent, temp.resolve("moved"))
    Files.createSymbolicLink(found.parent, outside)
    assertThrows(java.io.IOException::class.java) { read(found) }
  }

  @Test
  fun `a record that is named by a path with a link in it is not opened`() {
    val config = config()
    val found = recordFile(config, place)!!
    Files.createSymbolicLink(temp.resolve("way"), found.parent.parent)
    assertThrows(java.io.IOException::class.java) { read(temp.resolve("way").resolve(PROJECT).resolve(found.fileName)) }
    assertEquals("{}\n", read(found))
  }

  @Test
  fun `a record that became a folder, or went away, is not opened`() {
    val config = config()
    val found = recordFile(config, place)!!
    Files.delete(found)
    assertThrows(java.io.IOException::class.java) { read(found) }
    Files.createDirectories(found)
    assertThrows(java.io.IOException::class.java) { read(found) }
  }

  @Test
  fun `a folder whose name only starts as the projects folder does is outside`() {
    val config = config()
    val beside = Files.createDirectories(config.resolve("projects-other"))
    Files.writeString(beside.resolve("x.jsonl"), "{}\n")
    Files.createSymbolicLink(config.resolve("projects").resolve("beside"), beside)
    assertNull(recordFile(config, TaskPlace("beside", "x", TASK)))
  }

  /** A line of Claude's record that says how a task ended, in the shape of [RECORDED_END]. */
  private fun endLine(task: String = TASK, status: String = "completed", summary: String = "Background command \"x\" completed (exit code 0)") =
    """{"type":"queue-operation","operation":"enqueue","timestamp":"2026-12-09T22:10:53.626Z","sessionId":"s","content":"<task-notification>\n<task-id>$task</task-id>\n<tool-use-id>toolu_1</tool-use-id>\n<output-file>/tmp/p/s/tasks/$task.output</output-file>\n<status>$status</status>\n<summary>${summary.replace("\"", "\\\"")}</summary>\n</task-notification>"}"""

  private val running = setOf(TASK)

  @Test
  fun `the recorded line says that the task finished with exit code 0`() {
    assertEquals(TaskEnd(TASK, BackgroundState.FINISHED, 0), taskEnd(RECORDED_END, running))
    assertEquals(TaskEnd(TASK, BackgroundState.FINISHED, 0), taskEnd(endLine(), running))
  }

  /**
   * The line of Claude's record that tells the end of the subagent of the trial of 2026-12-10 (line 45 of the record),
   * with only the fields that [taskEnd] reads. The note, the result and the usage are texts of the test.
   */
  private fun agentEnd(status: String = "completed") =
    """{"type":"queue-operation","operation":"enqueue","timestamp":"2026-12-10T10:30:05.000Z","sessionId":"s","content":"<task-notification>\n<task-id>a2c56e17aeb4150b0</task-id>\n<tool-use-id>toolu_017W</tool-use-id>\n<output-file>/tmp/p/s/tasks/a2c56e17aeb4150b0.output</output-file>\n<status>$status</status>\n<summary>Agent \"Wait and say ok\" finished</summary>\n<note>A note of the test (exit code 3).</note>\n<result>A result of the test.</result>\n<usage><subagent_tokens>25181</subagent_tokens><tool_uses>1</tool_uses><duration_ms>14713</duration_ms></usage>\n</task-notification>"}"""

  @Test
  fun `the recorded end of a subagent says that it finished, with no exit code`() {
    val agents = setOf("a2c56e17aeb4150b0")
    assertEquals(TaskEnd("a2c56e17aeb4150b0", BackgroundState.FINISHED, null), taskEnd(agentEnd(), agents))
    assertEquals(TaskEnd("a2c56e17aeb4150b0", BackgroundState.FAILED, null), taskEnd(agentEnd("failed"), agents))
    assertEquals(TaskEnd("a2c56e17aeb4150b0", BackgroundState.STOPPED, null), taskEnd(agentEnd("killed"), agents))
    // The line with the report of the subagent (line 43 of the record) is no notification of an end.
    val handBack = """{"type":"queue-operation","operation":"enqueue","timestamp":"2026-12-10T10:30:04.000Z","sessionId":"s","content":"<agent-message from=\"a2c56e17aeb4150b0\">\nA report of the test.\n</agent-message>"}"""
    assertNull(taskEnd(handBack, agents))
    // The end of a subagent that is not followed gives nothing.
    assertNull(taskEnd(agentEnd(), running))
  }

  @Test
  fun `the output path of the subagent of the trial gives its project`() {
    val path = "/private/tmp/claude-501/-private-tmp-j3-spike-work/7fe19570-f72a-4562-a388-35e6101bec79/tasks/a2c56e17aeb4150b0.output"
    assertEquals(
      TaskPlace("-private-tmp-j3-spike-work", "7fe19570-f72a-4562-a388-35e6101bec79", "a2c56e17aeb4150b0"),
      taskPlace(path, "a2c56e17aeb4150b0", "7fe19570-f72a-4562-a388-35e6101bec79"),
    )
  }

  @Test
  fun `the status word gives the state`() {
    assertEquals(TaskEnd(TASK, BackgroundState.FAILED, 1), taskEnd(endLine(status = "failed", summary = "Background command \"x\" failed (exit code 1)"), running))
    assertEquals(TaskEnd(TASK, BackgroundState.STOPPED, null), taskEnd(endLine(status = "killed", summary = "Background command \"x\" was killed"), running))
    assertEquals(BackgroundState.STOPPED, taskEnd(endLine(status = "stopped"), running)?.state)
    assertEquals(BackgroundState.FINISHED, taskEnd(endLine(status = "paused"), running)?.state)
    // A line with no status word says only that the task ended.
    assertEquals(BackgroundState.FINISHED, taskEnd(endLine().replace(Regex("<status>.*?</status>"), ""), running)?.state)
  }

  @Test
  fun `the exit code is the number in the summary, when there is one`() {
    assertNull(taskEnd(endLine(summary = "Background command \"x\" completed"), running)!!.exit)
    assertEquals(137, taskEnd(endLine(status = "failed", summary = "Background command \"x\" failed (exit code 137)"), running)!!.exit)
    assertNull(taskEnd(endLine(summary = "done (exit code 99999999999)"), running)!!.exit)
    // A number outside the summary is not the exit code.
    assertNull(taskEnd(endLine(summary = "done").replace("</summary>", "</summary>(exit code 3)"), running)!!.exit)
  }

  @Test
  fun `a line that is not the end of a running task gives nothing`() {
    assertNull(taskEnd(endLine(task = "zzz"), running))
    assertNull(taskEnd(endLine(), emptySet()))
    assertNull(taskEnd("not json", running))
    assertNull(taskEnd("", running))
    assertNull(taskEnd("[]", running))
    assertNull(taskEnd("\"<task-notification><task-id>$TASK</task-id>\"", running))
    assertNull(taskEnd(endLine().replace("\"type\":\"queue-operation\"", "\"type\":\"user\""), running))
    assertNull(taskEnd(endLine().replace("\"operation\":\"enqueue\"", "\"operation\":\"dequeue\""), running))
    assertNull(taskEnd("""{"type":"queue-operation","operation":"enqueue","content":["<task-notification><task-id>$TASK</task-id></task-notification>"]}""", running))
    assertNull(taskEnd("""{"type":"queue-operation","operation":"enqueue","content":7}""", running))
    assertNull(taskEnd("""{"type":"queue-operation","operation":"enqueue"}""", running))
    // The id is there, but not in a notification.
    assertNull(taskEnd("""{"type":"queue-operation","operation":"enqueue","content":"<task-id>$TASK</task-id>"}""", running))
    assertNull(taskEnd("""{"type":7,"operation":"enqueue","content":"<task-notification><task-id>$TASK</task-id></task-notification>"}""", running))
  }

  private fun line(content: String) = kotlinx.serialization.json.buildJsonObject {
    put("type", kotlinx.serialization.json.JsonPrimitive("queue-operation"))
    put("operation", kotlinx.serialization.json.JsonPrimitive("enqueue"))
    put("content", kotlinx.serialization.json.JsonPrimitive(content))
  }.toString()

  @Test
  fun `the state and the exit code of another notification are not given to a running task`() {
    val other = "<task-notification><task-id>zzz</task-id><status>failed</status><summary>x (exit code 9)</summary></task-notification>"
    val mine = "<task-notification><task-id>$TASK</task-id><status>completed</status><summary>y (exit code 0)</summary></task-notification>"
    // Only the first notification of a line is read. The task of the trial is the second here.
    assertNull(taskEnd(line(other + mine), running))
    assertEquals(TaskEnd(TASK, BackgroundState.FINISHED, 0), taskEnd(line(mine + other), running))
    // Tags outside the notification are not read.
    assertNull(taskEnd(line("<task-id>$TASK</task-id><task-notification><status>failed</status></task-notification>"), running))
    assertEquals(
      TaskEnd(TASK, BackgroundState.FINISHED, null),
      taskEnd(line("<status>failed</status><summary>(exit code 9)</summary><task-notification><task-id>$TASK</task-id></task-notification>"), running),
    )
    // A notification with no end is none.
    assertNull(taskEnd(line("<task-notification><task-id>$TASK</task-id><status>failed</status>"), running))
  }

  @Test
  fun `a long line of open tags is read in a short time`() {
    val hostile = line("<task-notification><task-id>$TASK</task-id>" + "<summary>".repeat(100_000) + "</task-notification>")
    val started = System.nanoTime()
    assertEquals(TaskEnd(TASK, BackgroundState.FINISHED, null), taskEnd(hostile, running))
    val ms = (System.nanoTime() - started) / 1_000_000
    assertTrue(ms < 2_000, "took $ms ms")
  }

  @Test
  fun `a line that writes the angle bracket as a JSON escape counts`() {
    val escaped = endLine().replace("<", "\\u003c")
    assertFalse("<" in escaped)
    assertEquals(TaskEnd(TASK, BackgroundState.FINISHED, 0), taskEnd(escaped, running))
  }

  /** A file two folders deep, as a record is, by its real path, as [recordFile] gives it. */
  private fun record(text: String = ""): Path {
    val folder = Files.createDirectories(temp.toRealPath().resolve("projects").resolve("p"))
    return Files.writeString(folder.resolve("r.jsonl"), text)
  }

  private fun add(file: Path, text: String) {
    Files.writeString(file, text, java.nio.file.StandardOpenOption.APPEND)
  }

  @Test
  fun `only the lines added after the start are given, each once`() {
    val file = record("old 1\nold 2\n")
    val reader = RecordReader(Files.size(file), readMax = 64, lookBack = 0)
    assertEquals(emptyList<String>(), reader.read(file))
    add(file, "new 1\n")
    assertEquals(listOf("new 1"), reader.read(file))
    add(file, "new 2\nnew 3\n")
    assertEquals(listOf("new 2", "new 3"), reader.read(file))
    assertEquals(emptyList<String>(), reader.read(file))
  }

  @Test
  fun `a reader that starts at 0 gives the first line`() {
    val file = record("a\nb\n")
    assertEquals(listOf("a", "b"), RecordReader(0, readMax = 64, lookBack = 16).read(file))
    // A start that is shorter than the look back begins at 0 too.
    assertEquals(listOf("a", "b"), RecordReader(4, readMax = 64, lookBack = 16).read(file))
  }

  @Test
  fun `a line written in two halves is given once, after the second half`() {
    val file = record()
    val reader = RecordReader(0, readMax = 64, lookBack = 0)
    add(file, "first ha")
    assertEquals(emptyList<String>(), reader.read(file))
    assertEquals(emptyList<String>(), reader.read(file))
    add(file, "lf\nnext")
    assertEquals(listOf("first half"), reader.read(file))
    add(file, " é\r\n\n")
    assertEquals(listOf("next é"), reader.read(file))
    assertEquals(emptyList<String>(), reader.read(file))
  }

  @Test
  fun `a line longer than one read is skipped, and the line after it is given`() {
    val max = 32
    val file = record("before\n" + "x".repeat(max + 10) + "\nafter\n")
    val reader = RecordReader(0, readMax = max, lookBack = 0)
    val given = ArrayList<String>()
    repeat(4) { given += reader.read(file) }
    assertEquals(listOf("before", "after"), given)
    // A line of many reads is skipped too, and no part of it is given.
    add(file, "y".repeat(max * 5 + 3) + "\nlast\n")
    repeat(8) { given += reader.read(file) }
    assertEquals(listOf("before", "after", "last"), given)
  }

  @Test
  fun `a line of exactly one read is given`() {
    val max = 32
    val file = record("x".repeat(max - 1) + "\n" + "y".repeat(max) + "\nz\n")
    val reader = RecordReader(0, readMax = max, lookBack = 0)
    val given = ArrayList<String>()
    repeat(4) { given += reader.read(file) }
    assertEquals(listOf("x".repeat(max - 1), "y".repeat(max), "z"), given)
  }

  @Test
  fun `new bytes of three reads take three reads, none longer than the limit`() {
    val max = 100
    val file = record()
    val reader = RecordReader(0, readMax = max, lookBack = 0)
    // 30 lines of 10 bytes each.
    val lines = (0 until 30).map { "line %04d".format(it) }
    add(file, lines.joinToString("") { it + "\n" })
    val given = ArrayList<String>()
    repeat(3) { round ->
      val before = reader.place
      given += reader.read(file)
      assertEquals(max.toLong(), reader.place - before, "read ${round + 1}")
    }
    assertEquals(lines, given)
    assertEquals(emptyList<String>(), reader.read(file))
    assertEquals(300L, reader.place)
  }

  @Test
  fun `a look back gives the last whole line before the start and no part line`() {
    val file = record("line one\nline two\nline three\n")
    // The start is the size. 15 bytes back is inside `line two`.
    val reader = RecordReader(Files.size(file), readMax = 64, lookBack = 15)
    assertEquals(listOf("line three"), reader.read(file))
    add(file, "line four\n")
    assertEquals(listOf("line four"), reader.read(file))
  }

  @Test
  fun `a file cut to 0 and written again gives the new lines`() {
    val file = record("one\ntwo\n")
    val reader = RecordReader(0, readMax = 64, lookBack = 0)
    assertEquals(listOf("one", "two"), reader.read(file))
    add(file, "part of a li")
    assertEquals(emptyList<String>(), reader.read(file))
    Files.writeString(file, "")
    assertEquals(emptyList<String>(), reader.read(file))
    assertEquals(0L, reader.place)
    add(file, "three\n")
    // The part line of the old file is not put in front of the new line.
    assertEquals(listOf("three"), reader.read(file))
  }

  @Test
  fun `a file that became shorter moves the place to its end`() {
    val file = record("one\ntwo\nthree\n")
    val reader = RecordReader(0, readMax = 64, lookBack = 0)
    reader.read(file)
    Files.writeString(file, "x\n")
    assertEquals(emptyList<String>(), reader.read(file))
    assertEquals(2L, reader.place)
    add(file, "four\n")
    assertEquals(listOf("four"), reader.read(file))
  }

  @Test
  fun `a missing file throws, and the file that is back gives its lines`() {
    val file = record("one\n")
    val reader = RecordReader(0, readMax = 64, lookBack = 0)
    Files.delete(file)
    assertThrows(java.io.IOException::class.java) { reader.read(file) }
    assertEquals(0L, reader.place)
    Files.writeString(file, "one\ntwo\n")
    assertEquals(listOf("one", "two"), reader.read(file))
  }

  @Test
  fun `the limits of a real read are 1 MB and 64 KB`() {
    assertEquals(1024 * 1024, RECORD_READ_MAX)
    assertEquals(64 * 1024, RECORD_LOOK_BACK)
    val file = record("a\n")
    assertEquals(listOf("a"), RecordReader(0).read(file))
  }

  @Test
  fun `a file cut to a part line gives no part of that line`() {
    val file = record("one\ntwo\nthree\n")
    val reader = RecordReader(0, readMax = 64, lookBack = 0)
    reader.read(file)
    // The new end is inside a line.
    Files.writeString(file, "ab")
    assertEquals(emptyList<String>(), reader.read(file))
    add(file, "cd\n")
    assertEquals(emptyList<String>(), reader.read(file))
    add(file, "ef\n")
    assertEquals(listOf("ef"), reader.read(file))
  }

  @Test
  fun `a close that fails loses no line`() {
    val file = record("one\ntwo\n")
    var failing = true
    val reader = RecordReader(0, readMax = 64, lookBack = 0) { path ->
      val real = openRecord(path)
      object : java.nio.channels.SeekableByteChannel by real {
        override fun close() {
          real.close()
          if (failing) throw java.io.IOException("close failed")
        }
      }
    }
    assertThrows(java.io.IOException::class.java) { reader.read(file) }
    assertEquals(0L, reader.place)
    failing = false
    assertEquals(listOf("one", "two"), reader.read(file))
  }
  @Test
  fun `a summary line of the stop hooks tells the time at which a turn ended`() {
    val time = "2026-12-09T22:29:25.347Z"
    assertEquals(java.time.Instant.parse(time).toEpochMilli(), turnEndAt("""{"type":"system","subtype":"stop_hook_summary","timestamp":"$time"}"""))
    // The order of the fields does not count.
    assertEquals(java.time.Instant.parse(time).toEpochMilli(), turnEndAt("""{"timestamp":"$time","subtype":"stop_hook_summary","type":"system"}"""))
  }

  @Test
  fun `each other line tells no end of a turn`() {
    val time = "2026-12-09T22:29:25.347Z"
    for (line in listOf(
      """{"type":"user","subtype":"stop_hook_summary","timestamp":"$time"}""",
      """{"type":"system","subtype":"compact_boundary","timestamp":"$time"}""",
      """{"type":"system","subtype":"stop_hook_summary"}""",
      """{"type":"system","subtype":"stop_hook_summary","timestamp":"x"}""",
      """{"type":"system","subtype":"stop_hook_summary","timestamp":1765319365347}""",
      // A time that milliseconds cannot say.
      """{"type":"system","subtype":"stop_hook_summary","timestamp":"+999999999-12-31T23:59:59Z"}""",
      """{"type":"system","subtype":"stop_hook_summary","timestamp":"$time"""",
      """["system","stop_hook_summary","$time"]""",
      "stop_hook_summary",
      // The words of the agent can hold the name. Such a line is no summary.
      """{"type":"assistant","text":"stop_hook_summary","timestamp":"$time"}""",
      """{"type":"system","subtype":"other","text":"stop_hook_summary","timestamp":"$time"}""",
      "",
    )) assertNull(turnEndAt(line), line)
  }
  /** A `projects` folder with the folders [names]. The record of the trial's session is in the folder [with]. */
  private fun projects(names: List<String>, with: String?): Path {
    val config = temp.resolve("search-${System.nanoTime()}")
    for (name in names) Files.createDirectories(config.resolve("projects").resolve(name))
    if (with != null) Files.writeString(config.resolve("projects").resolve(with).resolve("$SESSION.jsonl"), "{}\n")
    return config
  }

  @Test
  fun `the project folder of a session is found among the folders of projects`() {
    val config = projects(listOf("-a", "-b", "-c"), with = "-b")
    assertEquals("-b", recordProject(config, SESSION))
    // The file that the name gives is the record, by the rules of part 28.
    assertEquals(config.toRealPath().resolve("projects").resolve("-b").resolve("$SESSION.jsonl"), recordFile(config, TaskPlace("-b", SESSION, "")))
    assertNull(recordProject(config, "another-session"))
    assertNull(recordProject(projects(listOf("-a"), with = null), SESSION))
  }

  @Test
  fun `a session id that is no single name finds no folder`() {
    val config = projects(listOf("-a"), with = "-a")
    Files.writeString(config.resolve("projects").resolve("x.jsonl"), "{}\n")
    for (id in listOf("../x", "-a/$SESSION", "", ".", "..")) assertNull(recordProject(config, id), id)
  }

  @Test
  fun `a folder that is a link is not entered, and a file that is a link is not counted`() {
    val outside = Files.createDirectories(temp.resolve("outside-${System.nanoTime()}"))
    Files.writeString(outside.resolve("$SESSION.jsonl"), "{}\n")
    val linked = projects(listOf("-a"), with = null)
    Files.createSymbolicLink(linked.resolve("projects").resolve("-link"), outside)
    assertNull(recordProject(linked, SESSION))
    val file = projects(listOf("-a"), with = null)
    Files.createSymbolicLink(file.resolve("projects").resolve("-a").resolve("$SESSION.jsonl"), outside.resolve("$SESSION.jsonl"))
    assertNull(recordProject(file, SESSION))
    // A folder with the name of the record is no record.
    val folder = projects(listOf("-a"), with = null)
    Files.createDirectories(folder.resolve("projects").resolve("-a").resolve("$SESSION.jsonl"))
    assertNull(recordProject(folder, SESSION))
  }

  @Test
  fun `the search looks at no more folders than its limit`() {
    val names = (1..6).map { "-p$it" }
    val config = projects(names, with = "-p4")
    // The order of the folders is that of the file system. The record is found from one limit on, and never under it.
    val found = (0..6).map { recordProject(config, SESSION, max = it) }
    assertNull(found[0])
    assertEquals("-p4", found[6])
    val first = found.indexOfFirst { it != null }
    assertTrue(first >= 1)
    assertEquals(List(first) { null } + List(7 - first) { "-p4" }, found)
    // With the record in each folder but one, a limit of 1 looks at one folder only.
    val one = projects(listOf("-x", "-y"), with = "-x")
    val seen = recordProject(one, SESSION, max = 1)
    val order = Files.newDirectoryStream(one.resolve("projects")).use { it.first().fileName.toString() }
    assertEquals(if (order == "-x") "-x" else null, seen)
    assertEquals(2_000, RECORD_PROJECTS_MAX)
  }

  @Test
  fun `with no projects folder, and with a file in its place, the search finds nothing`() {
    assertNull(recordProject(temp.resolve("no-config"), SESSION))
    val config = Files.createDirectories(temp.resolve("file-config"))
    Files.writeString(config.resolve("projects"), "x")
    assertNull(recordProject(config, SESSION))
  }
}
