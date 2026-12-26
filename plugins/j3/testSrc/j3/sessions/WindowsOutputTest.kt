package j3.sessions

import j3.agents.acp.subagentStart
import j3.threads.BackgroundKind
import j3.threads.BackgroundStart
import j3.threads.LAUNCH_RECEIPT
import j3.threads.parseBackgroundStart
import j3.threads.parseSubagentStart
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

private const val TASKS = "C:\\Users\\test\\AppData\\Local\\Temp\\claude\\C--work-shop\\s-1\\tasks"
private const val FORM = "C:/Users/test/AppData/Local/Temp/claude/C--work-shop/s-1/tasks"

/** Where the output of background work lies on Windows, as the agent says it. These run on any system. */
class WindowsOutputTest {
  private fun said(path: String) = "Command running in background with ID: b1. Output is being written to: $path. You will be notified when it completes."

  @Test
  fun `the start of a command names its file on a drive`() {
    assertEquals(BackgroundStart("b1", "$FORM/b1.output"), parseBackgroundStart(said("$TASKS\\b1.output"), windows = true))
    assertEquals(BackgroundStart("b1", "$FORM/b1.output"), parseBackgroundStart(said("$FORM/b1.output"), windows = true))
    for (part in listOf("tasks\\b1.output", "C:b1.output", "\\tasks\\b1.output", "/tasks/b1.output")) assertNull(parseBackgroundStart(said(part), windows = true), part)
    assertNull(parseBackgroundStart(said("$TASKS\\b1.output"), windows = false))
  }

  @Test
  fun `the start of a subagent names its file on a drive`() {
    val receipt = "$LAUNCH_RECEIPT.\nagentId: a1\noutput_file: "
    assertEquals(BackgroundStart("a1", "$FORM/a1.output", BackgroundKind.SUBAGENT), parseSubagentStart("$receipt$TASKS\\a1.output\n", windows = true))
    assertEquals("", parseSubagentStart("${receipt}tasks\\a1.output\n", windows = true)?.outputPath)
    assertEquals("", parseSubagentStart("$receipt$TASKS\\a1.output\n", windows = false)?.outputPath)
    val meta = Json.parseToJsonElement("""{"claudeCode":{"toolResponse":{"isAsync":true,"agentId":"a1","outputFile":"${"$TASKS\\a1.output".replace("\\", "\\\\")}"}}}""")
    assertEquals("$FORM/a1.output", subagentStart(meta, null, windows = true)?.outputPath)
    assertEquals("", subagentStart(meta, null, windows = false)?.outputPath)
  }

  @Test
  fun `the file of a task is known by its last four names`() {
    val place = TaskPlace("C--work-shop", "s-1", "b1")
    for (path in listOf("$TASKS\\b1.output", "$FORM/b1.output")) assertEquals(place, taskPlace(path, "b1", "s-1", windows = true), path)
    assertEquals(TaskPlace("p", "s-1", "b1"), taskPlace("\\\\server\\share\\p\\s-1\\tasks\\b1.output", "b1", "s-1", windows = true))
    for (path in listOf(
      "$TASKS\\..\\tasks\\b1.output", "$TASKS\\.\\b1.output", "$TASKS\\\\b1.output", "$TASKS\\b2.output", "$TASKS\\b1.output:hidden",
      "C:\\Users:x\\p\\s-1\\tasks\\b1.output", "\\p\\s-1\\tasks\\b1.output", "p\\s-1\\tasks\\b1.output", "C:\\s-1\\tasks\\b1.output",
    )) assertNull(taskPlace(path, "b1", "s-1", windows = true), path)
    assertNull(taskPlace("$TASKS\\b1.output", "b1", "s-2", windows = true))
    assertNull(taskPlace("$TASKS\\b1.output", "b1", "s-1", windows = false))
  }
}
