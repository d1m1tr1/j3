package j3.actions

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files

class ProjectActionsAddTest {
  private fun ok(result: AddScript): String = (result as? AddScript.Ok)?.text ?: error("refused: $result")
  private fun refused(result: AddScript): String = (result as? AddScript.Refused)?.reason ?: error("written: $result")

  @Test
  fun `with no file the script is the only one of a new file, indented by two spaces`() {
    val text = ok(withScript(null, " test ", " ./gradlew test "))
    assertEquals("{\n  \"scripts\": [\n    {\n      \"name\": \"test\",\n      \"command\": \"./gradlew test\"\n    }\n  ]\n}\n", text)
    assertEquals(ProjectActions(listOf(ProjectScript("test", "./gradlew test")), null), ProjectActions.parse(text))
  }

  @Test
  fun `the keys j3 does not know, the keys of each script and their order stay, and the new script is the last`() {
    val was = """{"version":2,"scripts":[{"name":"Setup","command":"npm install","runOnWorktreeCreate":true,"icon":"gear"},{"note":"x","name":"Test","command":"npm test"}],"owner":{"team":"a"}}"""
    val text = ok(withScript(was, "dev", "npm run dev"))
    val root = kotlinx.serialization.json.Json.parseToJsonElement(text) as kotlinx.serialization.json.JsonObject
    assertEquals(listOf("version", "scripts", "owner"), root.keys.toList())
    val scripts = root["scripts"] as kotlinx.serialization.json.JsonArray
    assertEquals(listOf(listOf("name", "command", "runOnWorktreeCreate", "icon"), listOf("note", "name", "command"), listOf("name", "command")),
                 scripts.map { (it as kotlinx.serialization.json.JsonObject).keys.toList() })
    assertEquals("""{"team":"a"}""", root["owner"].toString())
    assertEquals(
      listOf(ProjectScript("Setup", "npm install", true), ProjectScript("Test", "npm test"), ProjectScript("dev", "npm run dev")),
      ProjectActions.parse(text).scripts,
    )
    // The script that was added is never one that runs by itself.
    assertFalse("runOnWorktreeCreate" in (scripts.last() as kotlinx.serialization.json.JsonObject))
  }

  @Test
  fun `a file with no list of scripts gets one at its end`() {
    val text = ok(withScript("{\n    \"other\": true\n}", "test", "make test"))
    // Indented as the file was, and without a line break at its end as the file was.
    assertEquals("{\n    \"other\": true,\n    \"scripts\": [\n        {\n            \"name\": \"test\",\n            \"command\": \"make test\"\n        }\n    ]\n}", text)
  }

  @Test
  fun `a script without a name or a command, and a name the file has, are refused`() {
    assertEquals("A quick action needs a name and a command.", refused(withScript(null, " ", "make")))
    assertEquals("A quick action needs a name and a command.", refused(withScript(null, "make", "")))
    assertEquals("j3.json already has a script called \"Test\".", refused(withScript("""{"scripts":[{"name":"Test","command":"t"}]}""", " Test ", "other")))
  }

  @Test
  fun `a file with a problem is not changed - the problem is the answer`() {
    assertEquals("j3.json could not be read: it is not valid JSON.", refused(withScript("{ not json", "a", "b")))
    assertEquals("j3.json could not be read: it must be an object with a \"scripts\" list.", refused(withScript("[]", "a", "b")))
    assertEquals("j3.json could not be read: \"scripts\" must be a list of scripts.", refused(withScript("""{"scripts":{}}""", "a", "b")))
    assertEquals("j3.json: script 1 needs a name and a command.", refused(withScript("""{"scripts":[{"name":"x"}]}""", "a", "b")))
    assertEquals("j3.json: two scripts are called \"x\".", refused(withScript("""{"scripts":[{"name":"x","command":"1"},{"name":"x","command":"2"}]}""", "a", "b")))
  }

  @Test
  fun `the indent of a file is the white space of its first indented line`() {
    assertEquals("  ", indentOf(null))
    assertEquals("  ", indentOf("""{"scripts":[]}"""))
    assertEquals("\t", indentOf("{\n\t\"scripts\": []\n}"))
    assertEquals("    ", indentOf("{\n    \"a\": 1\n}"))
  }

  @Test
  fun `add writes the file, and a second add keeps the first`() {
    val dir = Files.createTempDirectory("j3-add")
    assertNull(ProjectActions.add(dir.toString(), "test", "make test", readText = null))
    val first = Files.readString(dir.resolve("j3.json"))
    assertNull(ProjectActions.add(dir.toString(), "lint", "make lint", readText = first))
    assertEquals(listOf(ProjectScript("test", "make test"), ProjectScript("lint", "make lint")), ProjectActions.load(dir.toString()).scripts)
    // Nothing is left beside the file.
    assertEquals(listOf("j3.json"), Files.list(dir).use { files -> files.map { it.fileName.toString() }.toList() })
  }

  @Test
  fun `add refuses a file that changed since it was read, and a file that appeared`() {
    val dir = Files.createTempDirectory("j3-add")
    val file = dir.resolve("j3.json")
    Files.writeString(file, """{"scripts":[]}""")
    assertEquals("j3.json changed on disk. Try again.", ProjectActions.add(dir.toString(), "a", "b", readText = """{"scripts": []}"""))
    assertEquals("j3.json changed on disk. Try again.", ProjectActions.add(dir.toString(), "a", "b", readText = null))
    assertEquals("""{"scripts":[]}""", Files.readString(file))
    Files.delete(file)
    // The file was there when the user was asked, and is gone.
    assertEquals("j3.json changed on disk. Try again.", ProjectActions.add(dir.toString(), "a", "b", readText = """{"scripts":[]}"""))
    assertFalse(Files.exists(file))
  }

  @Test
  fun `add does not write over a file with a problem, and not through a link`() {
    val dir = Files.createTempDirectory("j3-add")
    val file = dir.resolve("j3.json")
    Files.writeString(file, "{ not json")
    assertEquals("j3.json could not be read: it is not valid JSON.", ProjectActions.add(dir.toString(), "a", "b", readText = "{ not json"))
    assertEquals("{ not json", Files.readString(file))
    Files.delete(file)
    val target = Files.createTempDirectory("j3-add-target").resolve("elsewhere.json")
    Files.writeString(target, """{"scripts":[]}""")
    Files.createSymbolicLink(file, target)
    assertEquals("j3.json is a link, and j3 does not write through a link.", ProjectActions.add(dir.toString(), "a", "b", readText = """{"scripts":[]}"""))
    assertEquals("""{"scripts":[]}""", Files.readString(target))
    assertTrue(Files.isSymbolicLink(file))
  }

  @Test
  fun `add does not write into a folder that is a link, and not into a folder that is no longer the one that was read`() {
    val real = Files.createTempDirectory("j3-add-real")
    val link = Files.createTempDirectory("j3-add-links").resolve("repo")
    Files.createSymbolicLink(link, real)
    assertEquals("j3.json was not written: its folder is a link.", ProjectActions.add(link.toString(), "a", "b", readText = null))
    assertFalse(Files.exists(real.resolve("j3.json")))
    // The folder the dialog read was another one: a folder of the same name stands in its place now.
    val other = folderId(Files.createTempDirectory("j3-add-other").toString())!!
    assertEquals("j3.json changed on disk. Try again.", ProjectActions.write(real.toString(), null, expectedFolder = other) { withScript(it, "a", "b") })
    assertFalse(Files.exists(real.resolve("j3.json")))
    assertNull(ProjectActions.write(real.toString(), null, expectedFolder = folderId(real.toString())) { withScript(it, "a", "b") })
    assertEquals(listOf(ProjectScript("a", "b")), ProjectActions.load(real.toString()).scripts)
  }

  @Test
  fun `a folder that was removed and made again under the same name is another folder`() {
    val parent = Files.createTempDirectory("j3-add-again")
    val folder = Files.createDirectory(parent.resolve("repo"))
    val read = folderId(folder.toString())!!
    assertEquals(read, folderId(folder.toString()))
    // Kept, so the new folder cannot get the place on the disk that the old one had.
    Files.move(folder, parent.resolve("old"))
    Files.createDirectory(folder)
    assertEquals(read.real, folderId(folder.toString())!!.real)
    assertEquals("j3.json changed on disk. Try again.", ProjectActions.write(folder.toString(), null, expectedFolder = read) { withScript(it, "a", "b") })
    assertFalse(Files.exists(folder.resolve("j3.json")))
    assertNull(folderId(parent.resolve("none").toString()))
  }

  @Test
  fun `of several adds that read the same file at the same time one is written and the others are refused`() {
    val dir = Files.createTempDirectory("j3-add-race")
    Files.writeString(dir.resolve("j3.json"), """{"scripts":[]}""")
    val start = java.util.concurrent.CountDownLatch(1)
    val pool = java.util.concurrent.Executors.newFixedThreadPool(8)
    try {
      val results = (1..8).map { n -> pool.submit<String?> { start.await(); ProjectActions.add(dir.toString(), "s$n", "c$n", readText = """{"scripts":[]}""") } }
      start.countDown()
      val answers = results.map { it.get() }
      assertEquals(1, answers.count { it == null }) { "$answers" }
      assertEquals(7, answers.count { it == "j3.json changed on disk. Try again." }) { "$answers" }
      assertEquals(1, ProjectActions.load(dir.toString()).scripts.size)
      assertEquals(listOf("j3.json"), Files.list(dir).use { files -> files.map { it.fileName.toString() }.toList() })
    }
    finally {
      pool.shutdownNow()
    }
  }

  @Test
  fun `a file that changes while its new text is made ready is not written over`() {
    val dir = Files.createTempDirectory("j3-add-late")
    val file = dir.resolve("j3.json")
    Files.writeString(file, """{"scripts":[]}""")
    val answer = ProjectActions.write(dir.toString(), """{"scripts":[]}""") { text ->
      // Somebody else saves the file after it was compared and before its new text takes its place.
      Files.writeString(file, """{"scripts":[],"theirs":true}""")
      withScript(text, "a", "b")
    }
    assertEquals("j3.json changed on disk. Try again.", answer)
    assertEquals("""{"scripts":[],"theirs":true}""", Files.readString(file))
    assertEquals(listOf("j3.json"), Files.list(dir).use { files -> files.map { it.fileName.toString() }.toList() })
  }
}
