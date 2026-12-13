package j3.projects

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** A temporary folder stands in for the home folder; the store's file is in another temporary folder. */
class BroadToldStoreTest {
  @Test
  fun `a broad project is told once`(@TempDir dir: Path) {
    val home = dir.resolve("home").toString()
    val store = BroadToldStore(dir.resolve("j3/broad-told.json"))
    val projects = listOf(home, "$home/work", "/")
    assertEquals(listOf(home, "/"), store.untold(projects, home))
    store.markTold(home)
    assertEquals(listOf("/"), store.untold(projects, home))
    // Another store on the same file: it is kept on the disk.
    assertEquals(listOf("/"), BroadToldStore(dir.resolve("j3/broad-told.json")).untold(projects, home))
  }

  @Test
  fun `a file that cannot be read is not known, and is not written over`(@TempDir dir: Path) {
    val home = dir.resolve("home").toString()
    val file = Files.writeString(dir.resolve("broad-told.json"), "not json")
    val store = BroadToldStore(file)
    assertNull(store.untold(listOf(home), home))
    store.markTold(home)
    assertEquals("not json", Files.readString(file))
  }
}
