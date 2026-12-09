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
}
