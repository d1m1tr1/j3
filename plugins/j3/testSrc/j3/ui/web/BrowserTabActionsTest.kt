package j3.ui.web

import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.LightVirtualFile
import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.ui.chat.ThreadVirtualFile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** The rows that the tab of a page has in its menu (#94, B5). */
class BrowserTabActionsTest {
  @TempDir lateinit var folder: Path
  private fun html(path: String): LocalHtml {
    val file = folder.resolve(path)
    Files.createDirectories(file.parent)
    Files.writeString(file, "<p>x")
    return LocalHtml.from(file, folder.toString())!!
  }

  private val done = mutableListOf<String>()
  private val threads = mutableMapOf("t" to J3Thread("t", "Round the cart totals", "/x", "claude", null, ThreadState.IDLE, null, 0, 0))
  private var open: List<VirtualFile> = emptyList()
  private val host = BrowserTabHost(
    thread = { threads[it] }, reload = { done += "reload $it" }, newTab = { done += "new $it" }, live = { it != "gone" },
    openThread = { done += "thread $it" }, files = { open }, close = { done += "close ${(it as BrowserTabFile).tabId}" }, copy = { done += "copy $it" },
  )
  private fun tab(id: String, thread: String = "t", address: String = "http://localhost:5173/shop", local: LocalHtml? = null) = BrowserTabFile(thread, false, address, id, local)

  @Test
  fun `hidden for a thread, a diff and a file`() {
    for (file in listOf(ThreadVirtualFile("t"), LightVirtualFile("a.txt"), null)) for (row in TabRow.entries) {
      assertNull(row.look(file, host), "$row $file")
      row.press(file, host)
    }
    assertEquals(emptyList<String>(), done)
  }

  @Test
  fun `they act on the tab that was clicked, and have their words and icons`() {
    val clicked = tab("one")
    open = listOf(tab("two"), clicked)
    val rows = TabRow.entries - TabRow.CLOSE_ALL
    assertEquals(listOf("Go to thread", "New tab", "Reload", "Copy address"), rows.map { it.look(clicked, host)!!.also { look -> assertTrue(look.enabled) }.words })
    for (row in rows) for (theme in listOf("", "_dark")) assertNotNull(javaClass.getResource("/icons/j3/browser/${row.icon}$theme.svg"), "$row")
    for (row in rows) row.press(clicked, host)
    assertEquals(listOf("thread t", "new one", "reload one", "copy http://localhost:5173/shop"), done)
  }

  @Test
  fun `Go to thread says which one, and is dim for a deleted thread`() {
    assertEquals("Go to Round the cart totals", TabRow.THREAD.look(tab("one"), host)!!.tip)
    threads.clear()
    assertEquals(TabRowLook("Go to thread", false, "The thread of this tab was deleted"), TabRow.THREAD.look(tab("one"), host))
    TabRow.THREAD.press(tab("one"), host)
    assertEquals(emptyList<String>(), done)
  }

  @Test
  fun `closing the thread's tabs leaves those of other threads, and pages from files of this one go too`() {
    open = listOf(tab("one"), ThreadVirtualFile("t"), tab("other", thread = "u"), tab("page", local = html("a.html")), LightVirtualFile("a.txt"))
    assertEquals("Close this thread's browser tabs", TabRow.CLOSE_ALL.look(open.first(), host)!!.words)
    TabRow.CLOSE_ALL.press(open.first(), host)
    assertEquals(listOf("close one", "close page"), done)
  }

  @Test
  fun `Copy address is Copy path for a file, and what cannot be done is dim`() {
    val file = html("docs/my a.html")
    val page = tab("page", address = file.url, local = file)
    assertEquals("Copy path", TabRow.COPY.look(page, host)!!.words)
    TabRow.COPY.press(page, host)
    assertEquals(listOf("copy docs/my a.html"), done)
    for (row in listOf(TabRow.COPY, TabRow.RELOAD)) assertFalse(row.look(tab("one", address = ""), host)!!.enabled, "$row")
    for (row in listOf(TabRow.NEW, TabRow.RELOAD)) assertFalse(row.look(tab("gone"), host)!!.enabled, "its page is not there any more")
  }
}
