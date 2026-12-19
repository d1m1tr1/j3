package j3.talk

import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.nio.file.Path

class ShownArtifactTest {
  @Test
  fun aSavedActionUsesTheIdAndRejectsAStaleFile() = withTempHome {
    val store = ThreadStore()
    val root = Path.of("/repo").toAbsolutePath()
    val id = store.create(root.toString(), "replay", null, "First").id
    showArtifact(store, id, "file-1", "The\nboard")
    val restarted = ThreadStore()
    val notice = restarted.transcript(id).single() as TranscriptItem.Notice
    assertEquals("The board", notice.text)
    assertEquals("file-1", notice.artifactId)
    assertNull(notice.opens)
    assertNull(notice.link)

    var file: Path? = root.resolve("docs/board.html")
    fun target() = shownArtifact(restarted, id, notice) { _, owner, artifact ->
      assertEquals(id, owner)
      assertEquals("file-1", artifact)
      file
    }
    assertEquals(ShownArtifact(root.toString(), root.toString(), "docs/board.html"), target())
    file = root.resolveSibling("other/board.html")
    assertNull(target())
    file = root.resolve("docs/../../other/board.html")
    assertNull(target())
    file = null
    assertNull(target())
  }

  @Test
  fun removalAndRewindDisableTheActionBeforeAnyFileLookup() = withTempHome {
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "First").id
    showArtifact(store, id, "file-1", "Board")
    val notice = store.transcript(id).single() as TranscriptItem.Notice
    assertNull(shownArtifact(store, id, notice, removed = { setOf("/repo") }) { _, _, _ -> error("Removed") })
    store.append(id, TranscriptItem.Cut("cut", notice.key, 42))
    assertNull(shownArtifact(store, id, notice) { _, _, _ -> error("Hidden") })
  }
}
