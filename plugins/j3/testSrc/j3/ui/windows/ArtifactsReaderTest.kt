package j3.ui.windows

import j3.agents.FileDiff
import j3.agents.ToolStatus
import j3.artifacts.ArtifactPlace
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.nio.file.Files

class ArtifactsReaderTest {
  private fun edit(key: String, path: String, after: String) = TranscriptItem.ToolCall(key, "Write $path", "edit", ToolStatus.DONE, diff = FileDiff(path, null, after), paths = listOf(path))

  @Test
  fun `the rows are read from the conversations, the notes and the folders as they are - nothing is copied`() = withTempHome { home ->
    val project = Files.createDirectories(home.resolve("work/site"))
    val other = Files.createDirectories(home.resolve("work/api"))
    Files.createDirectories(project.resolve("docs"))
    Files.writeString(project.resolve("docs/design.md"), "# Design\n")
    val store = ThreadStore()
    val a = store.create(project.toString(), "replay", null, "Fix paste").id
    store.append(a, TranscriptItem.UserMessage("u1", "go"))
    store.append(a, edit("a1", "docs/design.md", "# Paste images: design\n"))
    store.append(a, edit("a2", "docs/gone.md", "# Gone\n"))
    Files.writeString(store.notesFile(a), "## Decisions\n- one\n- two\n\n## Open\n- three\n")
    val b = store.create(other.toString(), "replay", null, "Other work").id
    store.append(b, TranscriptItem.UserMessage("u1", "go"))
    store.append(b, edit("b1", "README.md", "# Api\n"))
    var now = 1_000L
    val reader = ArtifactsReader(store, clock = { now })

    val rows = reader.rows(ArtifactPlace.Thread(a, project.toString()))!!
    assertEquals(
      listOf("Notes|Notes of this thread|2 decisions · 1 open|false", "Doc|Paste images: design|docs/design.md|false", "Doc|Gone|docs/gone.md · removed|true"),
      rows.map { "${it.mark}|${it.title}|${it.detail}|${it.dim}" },
    )
    assertEquals(setOf<String?>(project.toString()), rows.map { it.folder }.toSet())
    assertEquals(setOf(a), reader.rows(ArtifactPlace.Project(project.toString()))!!.map { it.threadId }.toSet())
    assertEquals(setOf(a, b), reader.rows(ArtifactPlace.All)!!.map { it.threadId }.toSet())
    assertEquals("u1", reader.turnKey(rows[1]))

    // A file that goes while its thread stands still: seen at the next look after what was read is no longer kept.
    Files.delete(project.resolve("docs/design.md"))
    now += 1_000
    assertEquals(listOf(false, true), reader.rows(ArtifactPlace.Thread(a, project.toString()))!!.filter { it.mark == "Doc" }.map { it.dim })
    now += 60_000
    assertEquals(listOf(true, true), reader.rows(ArtifactPlace.Thread(a, project.toString()))!!.filter { it.mark == "Doc" }.map { it.dim })
    // What a thread wrote since is read at once.
    store.append(a, TranscriptItem.UserMessage("u2", "more"))
    store.append(a, edit("a3", "docs/new.md", "# New\n"))
    store.update(a) { it.copy(updatedAt = it.updatedAt + 1) }
    assertEquals(3, reader.rows(ArtifactPlace.Thread(a, project.toString()))!!.count { it.mark == "Doc" })

    // A thread that is being deleted, and one that is gone, give nothing; nothing was written anywhere.
    assertEquals(emptyList<String>(), ArtifactsReader(store, deleting = { it == a }).rows(ArtifactPlace.Thread(a, project.toString()))!!.map { it.id })
    store.delete(b)
    assertNull(reader.turnKey(reader.rows(ArtifactPlace.All)!!.first().copy(threadId = b)))
    assertEquals(setOf(a), reader.rows(ArtifactPlace.All)!!.map { it.threadId }.toSet())
    assertEquals(listOf("docs"), Files.list(project).use { files -> files.map { it.fileName.toString() }.toList() })
  }

  @Test
  fun `what a turn appends is read at the next look, a row carries its folder, and a look that is given up reads no further`() = withTempHome { home ->
    val project = Files.createDirectories(home.resolve("work/site"))
    val store = ThreadStore()
    val a = store.create(project.toString(), "replay", null, "First").id
    store.append(a, TranscriptItem.UserMessage("u1", "go"))
    store.append(a, edit("a1", "one.md", "# One\n"))
    val b = store.create(project.toString(), "replay", null, "Second").id
    store.append(b, TranscriptItem.UserMessage("u1", "go"))
    store.append(b, edit("b1", "two.md", "# Two\n"))
    val reader = ArtifactsReader(store, clock = { 1_000L })
    val place = ArtifactPlace.Thread(a, project.toString())
    assertEquals(listOf("One"), reader.rows(place)!!.map { it.title })
    assertEquals(listOf<String?>(project.toString()), reader.rows(place)!!.map { it.folder })
    // Appended, with the thread itself as it was: the store does not touch the thread for an item.
    store.append(a, edit("a2", "more.md", "# More\n"))
    assertEquals(listOf("One", "More"), reader.rows(place)!!.map { it.title })
    // Given up after the first thread: no rows, and the second thread was not read.
    var asked = 0
    assertNull(reader.rows(ArtifactPlace.All) { asked++ < 1 })
    assertEquals(2, asked)
  }
}
