package j3.threads

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ArchiveTest {
  private fun facts(id: String, at: Long?, project: String = "/w/j3", title: String = "Thread $id") = ArchiveFacts(id, title, project, at)
  private val ago: (Long, Long) -> String = { then, now -> "${now - then} ago" }

  @Test
  fun canArchive() {
    assertTrue(canArchive(ThreadState.SETTLED, null))
    assertFalse(canArchive(ThreadState.IDLE, null))
    assertFalse(canArchive(ThreadState.WORKING, null))
    assertFalse(canArchive(ThreadState.WAITING, null))
    assertFalse(canArchive(ThreadState.SETTLED, 5), "archived already")
  }

  @Test
  fun `archiving and restoring, decided on the thread as it is at the write`() {
    assertEquals(ArchiveStep.Write(100, ThreadState.SETTLED), archiveStep(ThreadState.SETTLED, null, archive = true, now = 100))
    // A thread that began a turn between the look and the write is left as it is.
    for (state in listOf(ThreadState.WORKING, ThreadState.WAITING, ThreadState.IDLE)) assertEquals(ArchiveStep.Leave, archiveStep(state, null, archive = true, now = 100), "$state")
    assertEquals(ArchiveStep.Leave, archiveStep(ThreadState.SETTLED, 50, archive = true, now = 100), "archived once: the first time stays")
    // Restore gives the thread back as Settled, whatever its state says.
    assertEquals(ArchiveStep.Write(null, ThreadState.SETTLED), archiveStep(ThreadState.SETTLED, 50, archive = false, now = 100))
    assertEquals(ArchiveStep.Write(null, ThreadState.SETTLED), archiveStep(ThreadState.IDLE, 50, archive = false, now = 100))
    assertEquals(ArchiveStep.Leave, archiveStep(ThreadState.SETTLED, null, archive = false, now = 100), "nothing to restore")
    assertEquals(ArchiveStep.Leave, archiveStep(ThreadState.WORKING, null, archive = false, now = 100))
    // What the caller is told: the thread when it is now in the asked state.
    assertTrue(archiveDone(100, archive = true))
    assertFalse(archiveDone(null, archive = true))
    assertTrue(archiveDone(null, archive = false))
    assertFalse(archiveDone(100, archive = false))
  }

  @Test
  fun `the link, the rows and what the list is built from`() {
    assertEquals("Archived · 14", archivedLink(14))
    assertNull(archivedLink(0))
    assertNull(archivedLink(-3))
    val threads = listOf(facts("a", 1), facts("b", 3), facts("c", 2), facts("d", null), facts("e", 5, project = "/w/other"))
    assertEquals(listOf("e", "b", "c", "a"), archivedRows(threads, null, 10, ago).map { it.id }, "newest archived first, and only the archived")
    assertEquals(listOf("b", "c", "a"), archivedRows(threads, "/w/j3", 10, ago).map { it.id })
    assertEquals(ArchivedRow("b", "Thread b", "j3", "7 ago"), archivedRows(threads, "/w/j3", 10, ago)[0])
    assertEquals(emptyList<ArchivedRow>(), archivedRows(threads, "/w/none", 10, ago))
    assertEquals(listOf("d"), listed(threads) { it.archivedAt }.map { it.id })
    assertEquals(4, archivedCount(threads) { it.archivedAt })
    assertEquals("\"Fix paste\" was not archived: it is working again.", notArchivedNotice("Fix paste"))
    assertEquals(ARCHIVED_EMPTY, "Nothing is archived.")
  }

  @Test
  fun `a title or a path of any shape makes one row of one line, in time`() {
    val row = archivedRows(listOf(facts("a", 1, project = "/w/a\nb/", title = "t\n" + "x".repeat(5_000))), null, 2, { _, _ -> "now\nlater" + "z".repeat(500) })[0]
    assertTrue(row.title.none { it.isISOControl() } && row.title.length <= 300)
    assertEquals("a b", row.project)
    assertTrue(row.ago.none { it.isISOControl() } && row.ago.length <= 40)
    assertEquals("", archivedRows(listOf(facts("a", 1, project = "///")), null, 2, ago)[0].project)
    assertEquals("\"a b\" was not archived: it is working again.", notArchivedNotice("a\nb"))
    val began = System.nanoTime()
    val many = List(200_000) { facts("t$it", (it % 1_000).toLong(), project = "/w/p${it % 7}", title = "\n".repeat(100)) }
    assertEquals(200_000, archivedRows(many, null, 5_000, ago).size)
    assertEquals(0, listed(many) { it.archivedAt }.size)
    assertTrue((System.nanoTime() - began) / 1_000_000 < 5_000)
    assertEquals("x", archivedRows(listOf(facts("a", 1)), null, 2, { _, _ -> throw IllegalStateException("no clock") }).let { "x" }, "a clock that fails loses no row")
  }

  @Test
  fun `archiveInStore - archived, left, restored, gone`() = j3.withTempHome {
    val store = ThreadStore()
    val settled = store.create("/w/j3", "replay", null, "Settled").id
    store.update(settled) { it.copy(state = ThreadState.SETTLED) }
    val idle = store.create("/w/j3", "replay", null, "Idle").id
    assertTrue(canArchive(store.get(settled)!!))
    assertFalse(canArchive(store.get(idle)!!))
    assertEquals(100L, archiveInStore(store, settled, archive = true, now = 100)?.archivedAt)
    assertFalse(canArchive(store.get(settled)!!), "archived already")
    // A thread that began a turn between the look and the write: null, and it is as it was.
    val before = store.get(idle)
    assertNull(archiveInStore(store, idle, archive = true, now = 100))
    assertEquals(before, store.get(idle))
    val restored = archiveInStore(store, settled, archive = false, now = 200)
    assertEquals(null, restored?.archivedAt)
    assertEquals(ThreadState.SETTLED, restored?.state)
    assertNull(archiveInStore(store, "gone", archive = true, now = 1))
  }

  @Test
  fun `Codex on 921dc87710 - a link to an archived thread opens no tab and says why`() {
    assertEquals("\"Routes spike\" is archived: restore it from Archived to open it.", archivedOpenNotice("Routes spike"))
    assertEquals("\"a b\" is archived: restore it from Archived to open it.", archivedOpenNotice("a\nb"))
  }

  @Test
  fun `Codex on 1692c11 - a clock that fails in any way loses no row`() {
    val rows = archivedRows(listOf(facts("a", 1), facts("b", 2)), null, 5, { _, _ -> throw java.io.IOException("clock") })
    assertEquals(listOf(ArchivedRow("b", "Thread b", "j3", ""), ArchivedRow("a", "Thread a", "j3", "")), rows)
  }
}
