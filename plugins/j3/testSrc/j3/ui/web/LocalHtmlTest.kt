package j3.ui.web

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class LocalHtmlTest {
  @TempDir lateinit var dir: Path

  @Test
  fun projectRowUsesOnlyTheSelectedThreadInItsCheckout() {
    val row = j3.ui.files.Owner(null, "/project", "/project")
    val selected = j3.threads.J3Thread("active", "Task", "/project", "replay", null, sessionId = null, createdAt = 0, updatedAt = 0)
    assertEquals("active", htmlThread(row, selected))
    assertNull(htmlThread(row, null))
    assertNull(htmlThread(row, selected.copy(worktreePath = "/other")))
    assertNull(htmlThread(row, selected.copy(projectPath = "/another", worktreePath = row.folder)))
    assertEquals("explicit", htmlThread(row.copy(threadId = "explicit"), selected))
  }

  @Test
  fun onlyOrdinaryThreadOpensUseTheBrowser() {
    for (name in listOf("demo.html", "path/to/Index.HTM", "design.dc.HTML")) {
      assertTrue(renderHtml(name, true, "thread", false, null, false))
      assertFalse(renderHtml(name, false, "thread", false, null, false))
      assertFalse(renderHtml(name, true, null, false, null, false))
      assertFalse(renderHtml(name, true, "thread", true, null, false))
      assertFalse(renderHtml(name, true, "thread", false, 1, false))
      assertFalse(renderHtml(name, true, "thread", false, null, true))
    }
    assertFalse(renderHtml("demo.html.txt", true, "thread", false, null, false))
  }

  @Test
  fun reloadReadsTheSavedFileAndEachTabOwnsItsResources() {
    val file = Files.writeString(dir.resolve("a #?% + ü.HTML"), "one")
    val page = checkNotNull(LocalHtml.from(file))
    val other = checkNotNull(LocalHtml.from(file))
    assertNull(other.read(page.url))
    assertEquals(page.url, browserUrl(page.url))
    assertNull(savedAddress(page.url))
    assertEquals("one", page.read(page.url)!!.bytes.decodeToString())
    Files.writeString(file, "two")
    assertEquals("two", page.read(page.url + "?v=2#title")!!.bytes.decodeToString())
    val folder = Files.createDirectory(dir.resolve("my assets"))
    Files.writeString(folder.resolve("style.css"), "body {}")
    val css = page.read(page.url.substringBeforeLast('/') + "/my%20assets/style.css?v=3")!!
    assertEquals("text/css", css.mime)
    assertEquals("body {}", css.bytes.decodeToString())
  }

  @Test
  fun theFileOfAnAddressStaysInsideTheFolderOfThePage() {
    val root = Files.createDirectory(dir.resolve("site"))
    val file = Files.writeString(Files.createDirectories(root.resolve("docs/a")).resolve("one.html"), "page")
    val page = checkNotNull(LocalHtml.from(file, root.toString()))
    assertEquals(file, page.fileAt("docs/a/one.html"))
    assertEquals(root.resolve("docs/two.html"), page.fileAt("docs/two.html"))
    for (path in listOf("../outside.html", "docs/../../outside.html", "/etc/hosts", "/", "", "a\u0000b")) assertEquals(file, page.fileAt(path), path)
  }

  @Test
  fun nestedBoardLoadsSharedStylesOnlyInsideItsCheckout() {
    val root = Files.createDirectory(dir.resolve("project"))
    val board = Files.createDirectories(root.resolve("docs/board #1"))
    val system = Files.createDirectories(root.resolve("docs/design/system"))
    val file = Files.writeString(board.resolve("PullRequests.html"), "page")
    val css = Files.writeString(system.resolve("tokens.css"), "body {}")
    Files.writeString(system.resolve("private.js"), "secret")
    Files.writeString(dir.resolve("outside.css"), "secret")
    val page = checkNotNull(LocalHtml.from(file, root.toString()))
    fun read(path: String) = page.read(java.net.URI(page.url).resolve(path).toASCIIString())
    val link = "../design/system/tokens.css?v=1"
    assertEquals("body {}", read(link)!!.bytes.decodeToString())
    assertEquals("page", page.read(page.url)!!.bytes.decodeToString())
    assertNull(read("../design/system/private.js"))
    assertNull(read("../../../outside.css"))
    Files.writeString(system.resolve(".private.css"), "secret")
    assertNull(read("../design/system/.private.css"))
    if (java.io.File.separatorChar == '/') {
      Files.createSymbolicLink(root.resolve("link"), dir)
      assertNull(read("../../link/outside.css"))
      Files.delete(css)
      Files.createSymbolicLink(css, dir.resolve("outside.css"))
      assertNull(read(link))
    }
    Files.move(board, board.resolveSibling("old"))
    Files.createDirectory(board)
    Files.writeString(file, "replacement")
    assertNull(page.read(page.url))
  }

  @Test
  fun refuseOtherOriginsEscapesLinksAndNonWebFiles() {
    val folder = Files.createDirectory(dir.resolve("site"))
    val file = Files.writeString(folder.resolve("demo.html"), "page")
    val page = checkNotNull(LocalHtml.from(file))
    assertNull(LocalHtml.from(file, Files.createDirectory(dir.resolve("other")).toString()))
    val outside = Files.writeString(dir.resolve("secret.js"), "secret")
    Files.writeString(folder.resolve("notes.txt"), "private")
    Files.writeString(folder.resolve(".hidden.js"), "private")
    val root = page.url.substringBeforeLast('/')
    for (name in listOf("../secret.js", "%2e%2e/secret.js", "..%2fsecret.js", "%5Csecret.js", "notes.txt", ".hidden.js", "%00.js")) {
      assertNull(page.read("$root/$name"), name)
    }
    assertNull(page.read(page.url.replace("https:", "http:")))
    assertNull(page.read(page.url.replace("https://", "https://other@")))
    assertNull(page.read(page.url.replace(".invalid/", ".invalid:8080/")))
    assertNull(page.read(file.toUri().toString()))
    Files.delete(file)
    assertNull(page.read(page.url))
    if (java.io.File.separatorChar == '/') {
      Files.createSymbolicLink(file, outside)
      Files.createSymbolicLink(folder.resolve("link"), dir)
      assertNull(page.read(page.url))
      assertNull(page.read("$root/link/secret.js"))
    }
  }

  @Test
  fun expectedStampBlocksReplacementBeforeFirstLoadThenAllowsLiveReload() {
    val folder = Files.createDirectory(dir.resolve("offer"))
    val file = Files.writeString(folder.resolve("page.html"), "<h1>v1</h1>")
    val stamp = j3.talk.artifactStamp(folder, file)!!.revision
    // Wrong stamp rejected at construction.
    assertNull(LocalHtml.from(file, folder.toString(), expectedStamp = "wrong-stamp"))
    // Replacement between construction and first load is rejected.
    val replacedBeforeLoad = checkNotNull(LocalHtml.from(file, folder.toString(), expectedStamp = stamp))
    val tmp = Files.writeString(folder.resolve("page.v2.html"), "<h1>v2</h1>")
    Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
    assertNull(replacedBeforeLoad.read(replacedBeforeLoad.url))
    // Matching first load succeeds, and subsequent edits live-reload.
    val stampV2 = j3.talk.artifactStamp(folder, file)!!.revision
    val matched = checkNotNull(LocalHtml.from(file, folder.toString(), expectedStamp = stampV2))
    assertEquals("<h1>v2</h1>", matched.read(matched.url)!!.bytes.decodeToString())
    Files.writeString(file, "<h1>v3</h1>")
    assertEquals("<h1>v3</h1>", matched.read(matched.url)!!.bytes.decodeToString())
  }
}
