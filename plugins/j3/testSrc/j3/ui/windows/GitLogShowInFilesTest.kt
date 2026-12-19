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
  fun requireOneFile() {
    val file = Change(null, revision("/repo/a.txt"))
    assertNull(logFile(null))
    assertNull(logFile(emptyArray()))
    assertNull(logFile(arrayOf(file, Change(null, revision("/repo/b.txt")))))
    assertNull(logFile(arrayOf(Change(null, revision("/repo/folder", true)))))
  }
}
