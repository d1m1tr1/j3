package j3.ui.windows

import com.intellij.openapi.vcs.LocalFilePath
import com.intellij.openapi.vcs.changes.Change
import com.intellij.openapi.vcs.changes.SimpleContentRevision
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class GitLogShowInFilesTest {
  private fun revision(path: String, directory: Boolean = false) =
    SimpleContentRevision("", LocalFilePath(path, directory), "HEAD")

  @Test
  fun useTheLocalNameForEachKindOfChange() {
    val old = revision("/repo/old.txt")
    val new = revision("/repo/nested/new.txt")
    assertEquals(new.file, logFile(arrayOf(Change(null, new))))
    assertEquals(new.file, logFile(arrayOf(Change(old, new))))
    assertEquals(old.file, logFile(arrayOf(Change(old, null))))
    assertEquals("Show in Files", bottomWords("log.showInFiles"))
  }

  @Test
  fun `the button over the changed files keeps its place and is grey, and the entry of the menu goes`() {
    val file = logFile(arrayOf(Change(null, revision("/repo/a.txt"))))
    fun button(file: com.intellij.openapi.vcs.FilePath?, onDisk: Boolean, workspace: Boolean = true) = showInFiles(workspace, inMenu = false, file) { onDisk }
    fun entry(file: com.intellij.openapi.vcs.FilePath?, onDisk: Boolean, workspace: Boolean = true) = showInFiles(workspace, inMenu = true, file) { onDisk }
    assertEquals(true to true, button(file, onDisk = true))
    // Gone from the disk; no file, or more than one.
    assertEquals(true to false, button(file, onDisk = false))
    assertEquals(true to false, showInFiles(workspace = true, inMenu = false, null) { error("The disk is not asked.") })
    assertEquals(false to false, button(file, onDisk = true, workspace = false))
    assertEquals(true to true, entry(file, onDisk = true))
    assertEquals(true to false, entry(file, onDisk = false))
    assertEquals(false to false, entry(null, onDisk = true))
    assertEquals(false to false, entry(file, onDisk = true, workspace = false))
  }

  @Test
  fun `it is the first button after Show Diff, and the first entry of the menu`() {
    val plugin = javaClass.classLoader.getResources("META-INF/plugin.xml").asSequence().map { it.readText() }.first { "<id>j3</id>" in it }
    val action = plugin.substringAfter("<action id=\"j3.GitLog.ShowInFiles\"").substringBefore("</action>")
    val groups = Regex("""<add-to-group group-id="([^"]+)" anchor="([^"]+)"/>""").findAll(action).map { it.groupValues[1] to it.groupValues[2] }.toList()
    assertEquals(listOf("Vcs.Log.ChangesBrowser.Popup" to "first", "Vcs.Log.ChangesBrowser.Toolbar" to "first"), groups)
  }

  @Test
  fun requireOneFile() {
    val file = Change(null, revision("/repo/a.txt"))
    assertNull(logFile(null))
    assertNull(logFile(emptyArray()))
    assertNull(logFile(arrayOf(file, Change(null, revision("/repo/b.txt")))))
    assertNull(logFile(arrayOf(Change(null, revision("/repo/folder", true)))))
  }
}
