package j3.changes

import j3.withTempHome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.nio.file.Files

class JunkTest {
  @Test
  fun `each kind of junk is covered by one line of a gitignore file`() {
    val lines = mapOf(
      ".DS_Store" to ".DS_Store", "src/.DS_Store" to ".DS_Store", "Thumbs.db" to "Thumbs.db", "a/desktop.ini" to "desktop.ini",
      "._Composer.kt" to "._*", "src/._x" to "._*", "notes.txt~" to "*~", "a/.Composer.kt.swp" to "*.swp", "b.swo" to "*.swo",
      "Composer.kt.orig" to "*.orig", "Composer.kt.rej" to "*.rej", "tools/x.pyc" to "*.pyc",
      "node_modules/left-pad/index.js" to "node_modules/", "web/node_modules/a/b.js" to "node_modules/",
      "tools/__pycache__/x.cpython-312.pyc" to "__pycache__/", ".gradle/8.0/file.lock" to ".gradle/",
    )
    for ((path, line) in lines) assertEquals(line, junkLine(path), path)
  }

  @Test
  fun `what only looks like junk is none`() {
    for (path in listOf("a.swpx", "node_modules", "src/node_modules", "__pycache__", "DS_Store", "x.DS_Store", "thumbs.db", "a.orig.kt", "_.x", "src/pyc", "a.gradle", "gradle/x.kt", "~", "._", "")) {
      assertNull(junkLine(path), path)
    }
  }

  @Test
  fun `the line says how many junk files are hidden or shown`() {
    assertNull(junkText(0, shown = false))
    assertNull(junkText(0, shown = true))
    assertEquals("1 junk file hidden", junkText(1, shown = false))
    assertEquals("2 junk files hidden", junkText(2, shown = false))
    assertEquals("2 junk files shown", junkText(2, shown = true))
    assertEquals("1 junk file shown", junkText(1, shown = true))
    assertEquals("Show", junkToggle(shown = false))
    assertEquals("Hide", junkToggle(shown = true))
  }

  @Test
  fun `the lines that are missing are added to the text of a gitignore file, and its bytes stay`() {
    assertEquals(".DS_Store\n*.orig\n", gitignoreWith(null, listOf(".DS_Store", "*.orig")))
    assertEquals(".DS_Store\n", gitignoreWith("", listOf(".DS_Store")))
    // The last line has no end: it gets one, and is not joined with the new line.
    assertEquals("out/\n.DS_Store\n", gitignoreWith("out/", listOf(".DS_Store")))
    assertEquals("out/\n\n# mine\n.DS_Store\n", gitignoreWith("out/\n\n# mine\n", listOf(".DS_Store")))
    // A file with the line ends of Windows keeps them.
    assertEquals("out/\r\nbuild/\r\n.DS_Store\r\n*.orig\r\n", gitignoreWith("out/\r\nbuild/\r\n", listOf(".DS_Store", "*.orig")))
    assertEquals("out/\r\nbuild/\r\n.DS_Store\r\n", gitignoreWith("out/\r\nbuild/", listOf(".DS_Store")))
    // A line that is there is not added again, whatever stands around it; each line is added once.
    assertEquals(".DS_Store  \n*.orig\n", gitignoreWith(".DS_Store  \n", listOf(".DS_Store", "*.orig", "*.orig")))
    // Spaces before a line are part of what git reads: such a line is another line.
    assertEquals("  .DS_Store\n.DS_Store\n", gitignoreWith("  .DS_Store\n", listOf(".DS_Store")))
    assertNull(gitignoreWith(".DS_Store\n*.orig\n", listOf(".DS_Store", "*.orig")))
    assertNull(gitignoreWith("*.orig\r\n.DS_Store", listOf(".DS_Store")))
    assertNull(gitignoreWith("anything", emptyList()))
    // A line that is only named in a comment, or taken back, is not there.
    assertEquals("# .DS_Store\n!.DS_Store\n.DS_Store\n", gitignoreWith("# .DS_Store\n!.DS_Store\n", listOf(".DS_Store")))
  }

  @Test
  fun `the lines are written to the gitignore file of the folder, after what is there`() = withTempHome { home ->
    val folder = Files.createDirectories(home.toRealPath().resolve("work"))
    assertEquals(GitignoreWrite.Added(2), addToGitignore(folder, listOf(".DS_Store", "*.orig")))
    assertEquals(".DS_Store\n*.orig\n", Files.readString(folder.resolve(".gitignore")))
    assertEquals(GitignoreWrite.Added(1), addToGitignore(folder, listOf(".DS_Store", "node_modules/")))
    assertEquals(".DS_Store\n*.orig\nnode_modules/\n", Files.readString(folder.resolve(".gitignore")))
    assertEquals(GitignoreWrite.Nothing, addToGitignore(folder, listOf("*.orig")))
    assertEquals("Added 2 lines to .gitignore.", gitignoreNote(GitignoreWrite.Added(2)))
    assertEquals("Added 1 line to .gitignore.", gitignoreNote(GitignoreWrite.Added(1)))
    assertEquals(".gitignore has these lines already.", gitignoreNote(GitignoreWrite.Nothing))
  }

  @Test
  fun `a gitignore file that changes between its read and its write is not written from what was read`() = withTempHome { home ->
    val top = home.toRealPath()
    // Written over, by an agent, after j3 read it: the new lines would be joined to a line j3 never saw.
    val folder = Files.createDirectories(top.resolve("work"))
    val file = Files.writeString(folder.resolve(".gitignore"), "out/\n")
    assertEquals(GitignoreWrite.Failed, addToGitignore(folder, listOf(".DS_Store")) { step -> if (step == "read") Files.writeString(file, "build/") })
    assertEquals("build/", Files.readString(file))
    // Changed for another file of that name: the other file is not written, and j3 does not say that it was.
    val other = Files.createDirectories(top.resolve("other"))
    val swapped = Files.writeString(other.resolve(".gitignore"), "out/\n")
    assertEquals(GitignoreWrite.Failed, addToGitignore(other, listOf(".DS_Store")) { step ->
      if (step != "read") return@addToGitignore
      Files.delete(swapped)
      Files.writeString(swapped, "mine\n")
    })
    assertEquals("mine\n", Files.readString(swapped))
    // Changed for a link.
    val linked = Files.createDirectories(top.resolve("linked"))
    val target = Files.writeString(top.resolve("target.txt"), "kept\n")
    val name = Files.writeString(linked.resolve(".gitignore"), "out/\n")
    assertEquals(GitignoreWrite.Failed, addToGitignore(linked, listOf(".DS_Store")) { step ->
      if (step != "read") return@addToGitignore
      Files.delete(name)
      Files.createSymbolicLink(name, target)
    })
    assertEquals("kept\n", Files.readString(target))
    // A new file that is changed for another one as soon as it is made: the other one is not j3's, and j3 does not say it wrote.
    val fresh = Files.createDirectories(top.resolve("fresh"))
    assertEquals(GitignoreWrite.Failed, addToGitignore(fresh, listOf(".DS_Store")) { step ->
      if (step != "opened") return@addToGitignore
      Files.delete(fresh.resolve(".gitignore"))
      Files.writeString(fresh.resolve(".gitignore"), "mine\n")
    })
    assertEquals("mine\n", Files.readString(fresh.resolve(".gitignore")))
    // Lines that another writer adds at the last moment are not written over: j3's lines come after them.
    val busy = Files.createDirectories(top.resolve("busy"))
    val shared = Files.writeString(busy.resolve(".gitignore"), "out/\n")
    assertEquals(GitignoreWrite.Added(1), addToGitignore(busy, listOf(".DS_Store")) { step ->
      if (step == "compared") Files.writeString(shared, "theirs\n", java.nio.file.StandardOpenOption.APPEND)
    })
    assertEquals("out/\ntheirs\n.DS_Store\n", Files.readString(shared))
    // Left alone, the write goes through.
    val calm = Files.createDirectories(top.resolve("calm"))
    assertEquals(GitignoreWrite.Added(1), addToGitignore(calm, listOf(".DS_Store")) {})
    assertEquals(".DS_Store\n", Files.readString(calm.resolve(".gitignore")))
  }

  @Test
  fun `a gitignore file that is a link is not written, and neither is what it leads to`() = withTempHome { home ->
    val top = home.toRealPath()
    val folder = Files.createDirectories(top.resolve("work"))
    val target = Files.writeString(top.resolve("elsewhere.txt"), "kept\n")
    Files.createSymbolicLink(folder.resolve(".gitignore"), target)
    assertEquals(GitignoreWrite.Link, addToGitignore(folder, listOf(".DS_Store")))
    assertEquals("kept\n", Files.readString(target))
    assertEquals(".gitignore is a link, so j3 did not write it.", gitignoreNote(GitignoreWrite.Link))
    // A link that leads nowhere is a link too: nothing is made where it points.
    val dangling = Files.createDirectories(top.resolve("dangling"))
    Files.createSymbolicLink(dangling.resolve(".gitignore"), top.resolve("not-there"))
    assertEquals(GitignoreWrite.Link, addToGitignore(dangling, listOf(".DS_Store")))
    assertEquals(false, Files.exists(top.resolve("not-there")))
    // A folder of that name, and a folder that is not there.
    val odd = Files.createDirectories(top.resolve("odd"))
    Files.createDirectories(odd.resolve(".gitignore"))
    assertEquals(GitignoreWrite.Failed, addToGitignore(odd, listOf(".DS_Store")))
    assertEquals(GitignoreWrite.Failed, addToGitignore(top.resolve("no-folder"), listOf(".DS_Store")))
    assertEquals(".gitignore could not be written.", gitignoreNote(GitignoreWrite.Failed))
    // Something that is no file and would hold an open for good.
    val pipe = Files.createDirectories(top.resolve("pipe"))
    check(ProcessBuilder("mkfifo", pipe.resolve(".gitignore").toString()).start().waitFor() == 0)
    assertEquals(GitignoreWrite.Failed, addToGitignore(pipe, listOf(".DS_Store")))
    // The folder itself is a link: what it leads to is not the thread's folder, and is not written.
    val real = Files.createDirectories(top.resolve("real"))
    Files.createSymbolicLink(top.resolve("linked"), real)
    assertEquals(GitignoreWrite.FolderLink, addToGitignore(top.resolve("linked"), listOf(".DS_Store")))
    assertEquals(false, Files.exists(real.resolve(".gitignore")))
    assertEquals("The folder of this thread is a link, so j3 did not write .gitignore.", gitignoreNote(GitignoreWrite.FolderLink))
    // A file too long to read as a list of lines is left as it is.
    val long = Files.createDirectories(top.resolve("long"))
    Files.writeString(long.resolve(".gitignore"), "x\n".repeat(600_000))
    assertEquals(GitignoreWrite.Failed, addToGitignore(long, listOf(".DS_Store")))
    assertEquals(1_200_000L, Files.size(long.resolve(".gitignore")))
  }
}
