package j3.ui.details

import j3.artifacts.ArtifactFacts
import j3.artifacts.FileFacts
import j3.artifacts.PageFacts
import j3.artifacts.artifactsOf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Details › Artifacts (board `ArtifactsMore`, 3): the three newest, then `All artifacts…`. */
class DetailsArtifactsTest {
  @Test
  fun `the block says how many there are and lists the three newest, after Documents`() {
    val rows = artifactsOf(listOf(ArtifactFacts("t1", "Fix paste",
      pages = listOf(PageFacts("https://claude.ai/artifact/r", "Release checklist", 4), PageFacts("https://claude.ai/artifact/d", "Paste flow diagram", 6)),
      pictures = listOf(FileFacts("screens/paste-after.png", "", 6)), documents = listOf(FileFacts("docs/a.md", "A", 1)))))
    val artifacts = detailsArtifacts(rows)!!
    assertEquals(4, artifacts.count)
    assertEquals(listOf("Paste flow diagram", "screens/paste-after.png", "Release checklist"), artifacts.newest.map { it.title })
    assertEquals(null, detailsArtifacts(emptyList()))
    assertEquals("All artifacts…", ALL_ARTIFACTS)
    val facts = DetailsFacts(title = "T", threadId = "t1", documents = listOf(DocumentRow("A", "docs/a.md", 1, j3.threads.DocState.THERE)), artifacts = artifacts)
    val blocks = detailsBlocks(facts, emptySet()).map { it.id to it.summary }
    assertEquals(listOf(BlockId.DOCUMENTS to "1", BlockId.ARTIFACTS to "4"), blocks.filter { it.first == BlockId.DOCUMENTS || it.first == BlockId.ARTIFACTS })
    assertEquals("Artifacts", BlockId.ARTIFACTS.title)
  }
}
