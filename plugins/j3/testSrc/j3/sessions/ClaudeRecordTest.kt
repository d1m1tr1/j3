package j3.sessions

import j3.threads.TRIAL_PATH
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

private const val SESSION = "406ae945-834c-41fb-8951-8ed0d0d8dd48"
private const val PROJECT = "-private-tmp-j3-spike-work"
private const val TASK = "bii5195wh"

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
    assertEquals(config.resolve("projects").resolve(PROJECT).resolve("$SESSION.jsonl"), recordFile(config, place))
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
    Files.createSymbolicLink(projects.resolve("alias"), projects.resolve(PROJECT))
    assertEquals(projects.resolve("alias").resolve("$SESSION.jsonl"), recordFile(config, TaskPlace("alias", SESSION, TASK)))
    Files.createSymbolicLink(projects.resolve(PROJECT).resolve("again.jsonl"), projects.resolve(PROJECT).resolve("$SESSION.jsonl"))
    assertEquals(projects.resolve(PROJECT).resolve("again.jsonl"), recordFile(config, place.copy(sessionId = "again")))
  }

  @Test
  fun `a folder whose name only starts as the projects folder does is outside`() {
    val config = config()
    val beside = Files.createDirectories(config.resolve("projects-other"))
    Files.writeString(beside.resolve("x.jsonl"), "{}\n")
    Files.createSymbolicLink(config.resolve("projects").resolve("beside"), beside)
    assertNull(recordFile(config, TaskPlace("beside", "x", TASK)))
  }
}
