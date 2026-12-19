package j3.ui.details

import j3.artifacts.ArtifactFacts
import j3.artifacts.FileFacts
import j3.artifacts.PageFacts
import j3.artifacts.artifactsOf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test


class DetailsArtifactsTest {
  @Test
  fun `the file count includes older artifacts and counts a document only once`() {
    val rows = artifactsOf(listOf(ArtifactFacts("t1", "Fix paste",
      pages = listOf(PageFacts("https://claude.ai/artifact/r", "Release checklist", 4), PageFacts("https://claude.ai/artifact/d", "Paste flow diagram", 6)),
      pictures = listOf(FileFacts("screens/paste-after.png", "", 6)), documents = listOf(FileFacts("docs/a.md", "A", 1)))))
    val artifacts = detailsArtifacts(rows)!!
    assertEquals(4, artifacts.count)
    assertEquals(listOf("Paste flow diagram", "paste-after.png", "Release checklist", "A"), artifacts.newest.map { it.title })
    assertEquals(null, detailsArtifacts(emptyList()))
    assertEquals("Open Artifacts panel…", ALL_ARTIFACTS)
    val facts = DetailsFacts(title = "T", threadId = "t1", documents = listOf(DocumentRow("A", "docs/a.md", 1, j3.threads.DocState.THERE)), artifacts = artifacts)
    val blocks = detailsBlocks(facts, emptySet()).map { it.id to it.summary }
    assertEquals(listOf(BlockId.FILES to "4"), blocks)
  }
}
