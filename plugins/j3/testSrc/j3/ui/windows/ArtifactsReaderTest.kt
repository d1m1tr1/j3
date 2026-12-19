package j3.ui.windows

import j3.agents.FileDiff
import j3.agents.ToolStatus
import j3.artifacts.ArtifactPlace
import j3.artifacts.PlacePick
import j3.artifacts.placeShown
import j3.repos.Place
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.nio.file.Files

class ArtifactsReaderTest {
  @Test
  fun aPictureTabKeepsTheSameThreadRowsAndHeaderChoice() = withTempHome { home ->
    val root = Files.createDirectory(home.resolve("site")).toRealPath()
    val project = root.toString()
    val store = ThreadStore()
    fun picture(name: String): String {
      val id = store.create(project, "replay", null, name).id
      Files.createFile(root.resolve(name))
      store.append(id, TranscriptItem.UserMessage("u", "Draw a picture"))
      store.append(id, edit("draw", name, ""))
      return id
    }
    val first = picture("first.png")
    val second = picture("second.png")
    val reader = ArtifactsReader(store)
    val thread = ArtifactPlace.Thread(first, project)
    val chat = artifactPlaceOf(Place.Thread(first, project, project, emptyList()))
    val image = artifactPlaceOf(Place.All(emptyList()), thread)
    assertEquals(chat, image)
    assertEquals(listOf("first.png"), reader.rows(image)!!.map { it.path })
    assertEquals(thread, artifactPlaceOf(Place.Project(project, emptyList()), thread))
    val all = PlacePick(chat, ArtifactPlace.All)
    assertEquals(setOf(first, second), reader.rows(placeShown(image, all))!!.map { it.threadId }.toSet())
    val other = artifactPlaceOf(Place.Thread(second, project, project, emptyList()), thread)
    assertEquals(ArtifactPlace.Thread(second, project), placeShown(other, all))
    assertEquals(ArtifactPlace.Project("/other"), artifactPlaceOf(Place.Project("/other", emptyList()), thread))
    assertEquals(ArtifactPlace.All, artifactPlaceOf(Place.All(emptyList()), null))
  }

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
      listOf("Doc|Paste images: design|||false", "Doc|Gone||removed|true"),
      rows.filter { it.mark == "Doc" }.map { "${it.mark}|${it.title}|${it.detail}|${it.fact}|${it.dim}" },
    )
    assertEquals(
      listOf("Notes|Notes of this thread||false", "Doc|Paste images: design||false", "Doc|Gone||true"),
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

  @Test
  fun `7b - pages of the hosts asked, pictures inside the folder through no link, and the links left out`() = withTempHome { home ->
    val project = Files.createDirectories(home.resolve("work/site"))
    Files.createDirectories(project.resolve("screens"))
    Files.write(project.resolve("screens/before.png"), byteArrayOf(1))
    val outside = Files.createDirectories(home.resolve("elsewhere"))
    Files.write(outside.resolve("secret.png"), byteArrayOf(1))
    // A link inside the folder that leads out of it: not listed.
    Files.createSymbolicLink(project.resolve("screens/link.png"), outside.resolve("secret.png"))
    val store = ThreadStore()
    val a = store.create(project.toString(), "replay", null, "Fix paste").id
    store.append(a, TranscriptItem.UserMessage("u1", "go"))
    val many = (1..60).joinToString(" ") { "https://claude.ai/artifact/p$it" }
    store.append(a, TranscriptItem.AgentMessage("m1", "[Release checklist](https://claude.ai/artifact/r1) and https://other.example/artifact/x $many. See screens/before.png, screens/gone.png, screens/link.png and $outside/secret.png"))
    var hosts = listOf("claude.ai")
    val reader = ArtifactsReader(store, hosts = { hosts })
    val read = reader.read(ArtifactPlace.Thread(a, project.toString()))!!
    val pages = read.rows.filter { it.kind == j3.artifacts.ArtifactKind.PAGE }
    assertEquals(50, pages.size)
    assertEquals("Release checklist", pages.first().title)
    assertEquals(listOf("before.png|false", "gone.png|true"), read.rows.filter { it.kind == j3.artifacts.ArtifactKind.PICTURE }.map { "${it.title}|${it.dim}" })
    assertEquals(listOf(a to "and 11 more links in «Fix paste»"), read.more)
    // Another host asked: read again at once, not kept from before.
    hosts = listOf("other.example")
    assertEquals(listOf("other.example"), reader.read(ArtifactPlace.Thread(a, project.toString()))!!.rows.filter { it.kind == j3.artifacts.ArtifactKind.PAGE }.map { it.detail })
  }

  @Test
  fun `Codex on 697facac90 - a picture whose place could not be checked is not listed`() = withTempHome { home ->
    // The thread's folder is not there: nothing can be checked, and nothing is listed.
    val store = ThreadStore()
    val a = store.create(home.resolve("work/gone").toString(), "replay", null, "Gone folder").id
    store.append(a, TranscriptItem.UserMessage("u1", "go"))
    store.append(a, TranscriptItem.AgentMessage("m1", "See screens/a.png"))
    val read = ArtifactsReader(store, hosts = { listOf("claude.ai") }).read(ArtifactPlace.Thread(a, null))!!
    assertEquals(emptyList<String>(), read.rows.filter { it.kind == j3.artifacts.ArtifactKind.PICTURE }.map { it.title })
  }
}
