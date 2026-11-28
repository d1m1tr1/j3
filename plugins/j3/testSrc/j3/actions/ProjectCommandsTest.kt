package j3.actions

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files

class ProjectCommandsTest {
  private fun names(scripts: List<ProjectScript>) = scripts.map { it.name }
  private fun commands(scripts: List<ProjectScript>) = scripts.map { it.command }

  @Test
  fun `the scripts of package json are suggested with the package manager of the lock file, and install as Setup for a new worktree`() {
    val pack = """{"name":"x","scripts":{"lint":"eslint .","test":"vitest","build":"vite build","dev":"vite","format":"prettier -w ."}}"""
    val npm = suggestScripts(mapOf("package.json" to pack))
    assertEquals(listOf(ProjectScript("Setup", "npm install", runOnWorktreeCreate = true), ProjectScript("dev", "npm run dev"), ProjectScript("build", "npm run build"),
                        ProjectScript("test", "npm run test"), ProjectScript("lint", "npm run lint"), ProjectScript("format", "npm run format")), npm)
    assertEquals("pnpm install", suggestScripts(mapOf("package.json" to pack, "pnpm-lock.yaml" to "")).first().command)
    assertEquals(listOf("yarn install", "yarn run dev"), commands(suggestScripts(mapOf("package.json" to pack, "yarn.lock" to ""))).take(2))
    assertEquals("bun run test", commands(suggestScripts(mapOf("package.json" to pack, "bun.lock" to "")))[3])
    // No scripts: the install alone. A file that is no JSON: nothing.
    assertEquals(listOf("npm install"), commands(suggestScripts(mapOf("package.json" to """{"name":"x"}"""))))
    assertEquals(emptyList<ProjectScript>(), suggestScripts(mapOf("package.json" to "{ nope")))
  }

  @Test
  fun `the plain targets of a Makefile are suggested, and patterns, PHONY and variables are not`() {
    val make = ".PHONY: test build\nCC := gcc\nOUT = bin\n%.o: %.c\n\tcc $<\nbuild: deps\n\tgo build\ntest:\n\tgo test\nclean-all:\n\trm -rf bin\n\$(OUT)/x: y\n\ttrue\n"
    assertEquals(listOf(ProjectScript("build", "make build"), ProjectScript("test", "make test"), ProjectScript("clean-all", "make clean-all")), suggestScripts(mapOf("Makefile" to make)))
  }

  @Test
  fun `the wrappers and manifests of other tools give their usual commands`() {
    assertEquals(listOf("./gradlew build", "./gradlew test"), commands(suggestScripts(mapOf("gradlew" to ""))))
    assertEquals(listOf("./mvnw test"), commands(suggestScripts(mapOf("mvnw" to "", "pom.xml" to "<project/>"))))
    assertEquals(listOf("mvn test"), commands(suggestScripts(mapOf("pom.xml" to "<project/>"))))
    assertEquals(listOf("cargo build", "cargo test"), commands(suggestScripts(mapOf("Cargo.toml" to "[package]"))))
    assertEquals(listOf("go build ./...", "go test ./..."), commands(suggestScripts(mapOf("go.mod" to "module x"))))
    assertEquals(listOf(ProjectScript("Setup", "pip install -r requirements.txt", true), ProjectScript("test", "pytest")), suggestScripts(mapOf("requirements.txt" to "requests\npytest==8.1\n")))
    assertEquals(listOf("pip install -r requirements.txt"), commands(suggestScripts(mapOf("requirements.txt" to "requests\n"))))
    assertEquals(listOf("pip install -e .", "pytest"), commands(suggestScripts(mapOf("pyproject.toml" to "[project]\ndependencies = [\"pytest\"]"))))
    assertEquals(listOf(ProjectScript("Setup", "composer install", true), ProjectScript("test", "composer test"), ProjectScript("cs", "composer cs")),
                 suggestScripts(mapOf("composer.json" to """{"scripts":{"cs":"phpcs","test":"phpunit"}}""")))
    assertEquals(emptyList<ProjectScript>(), suggestScripts(emptyMap()))
    assertEquals(emptyList<ProjectScript>(), suggestScripts(mapOf("README.md" to "make test")))
  }

  @Test
  fun `the usual ones come first, a name is used once, and there are at most twelve`() {
    val pack = """{"scripts":{"zeta":"z","lint":"l","test":"t","build":"b","start":"s"}}"""
    val make = "test:\n\tx\nbuild:\n\tx\ndeploy:\n\tx\n"
    val both = suggestScripts(mapOf("package.json" to pack, "Makefile" to make))
    // Setup, dev or start, build, test, lint, then the rest. A second "build" goes by its command.
    assertEquals(listOf("Setup", "start", "build", "make build", "test", "make test", "lint", "zeta", "deploy"), names(both))
    assertEquals(both.size, names(both).toSet().size)
    val many = """{"scripts":{${(1..30).joinToString(",") { "\"s$it\":\"x\"" }}}}"""
    val capped = suggestScripts(mapOf("package.json" to many, "Makefile" to "test:\n\tx\n"))
    assertEquals(12, capped.size)
    // What is cut is the rest, not the usual ones.
    assertTrue("test" in names(capped) && "Setup" in names(capped))
  }

  private fun ok(result: AddScript): String = (result as? AddScript.Ok)?.text ?: error("refused: $result")
  private fun refused(result: AddScript): String = (result as? AddScript.Refused)?.reason ?: error("written: $result")
  private fun row(name: String, command: String, run: Boolean = false, was: String? = null) = CommandRow(name, command, run, was)

  @Test
  fun `the list of the dialog is written over the list of the file, and what j3 does not know stays`() {
    val was = """{"version":2,"scripts":[{"name":"Setup","command":"npm install","runOnWorktreeCreate":true,"icon":"gear"},{"note":"x","name":"Test","command":"npm test"},{"name":"Old","command":"o"}],"owner":{"team":"a"}}"""
    // Test moved up, renamed and ticked; Setup changed and unticked; Old removed; one new.
    val text = ok(withScripts(was, listOf(row("Tests", "npm test -- --run", run = true, was = "Test"), row("Setup", "pnpm install", was = "Setup"), row("dev", "npm run dev"))))
    val root = kotlinx.serialization.json.Json.parseToJsonElement(text) as kotlinx.serialization.json.JsonObject
    assertEquals(listOf("version", "scripts", "owner"), root.keys.toList())
    assertEquals("""{"team":"a"}""", root["owner"].toString())
    assertEquals(
      listOf("""{"note":"x","name":"Tests","command":"npm test -- --run","runOnWorktreeCreate":true}""", """{"name":"Setup","command":"pnpm install","icon":"gear"}""", """{"name":"dev","command":"npm run dev"}"""),
      (root["scripts"] as kotlinx.serialization.json.JsonArray).map { it.toString() },
    )
    assertEquals(listOf(ProjectScript("Tests", "npm test -- --run", true), ProjectScript("Setup", "pnpm install"), ProjectScript("dev", "npm run dev")), ProjectActions.parse(text).scripts)
    // No file: a new one.
    assertEquals(listOf(ProjectScript("a", "b", true)), ProjectActions.parse(ok(withScripts(null, listOf(row(" a ", " b ", run = true))))).scripts)
    // No rows: an empty list, and the other keys stay.
    assertEquals("""{"version":2,"scripts":[]}""", ok(withScripts("""{"version":2,"scripts":[{"name":"a","command":"b"}]}""", emptyList())).replace(Regex("\\s"), ""))
  }

  @Test
  fun `rows that cannot be written, and a file with a problem, are refused`() {
    assertEquals("Every command needs a name and a command.", refused(withScripts(null, listOf(row("a", " "))))) 
    assertEquals("Every command needs a name and a command.", refused(withScripts(null, listOf(row("", "x")))))
    assertEquals("Two commands are called \"a\".", refused(withScripts(null, listOf(row("a", "x"), row(" a ", "y")))))
    assertEquals("j3.json could not be read: it is not valid JSON.", refused(withScripts("{ nope", listOf(row("a", "x")))))
  }

  @Test
  fun `with no row left the file goes only if j3 made it and nobody added to it`() {
    assertEquals(LastRow.REMOVE_FILE, afterLastRow(createdByJ3 = true, otherKeys = false))
    assertEquals(LastRow.EMPTY_LIST, afterLastRow(createdByJ3 = true, otherKeys = true))
    assertEquals(LastRow.EMPTY_LIST, afterLastRow(createdByJ3 = false, otherKeys = false))
    assertTrue(hasOtherKeys("""{"scripts":[],"x":1}"""))
    assertFalse(hasOtherKeys("""{"scripts":[]}"""))
    assertFalse(hasOtherKeys("{}"))
  }

  private fun home() = Files.createTempDirectory("j3-commands-home")

  @Test
  fun `saving writes the file, notes that j3 made it, approves exactly the setup it saved, and removes it again when its last row goes`() {
    val repo = Files.createTempDirectory("j3-commands-repo")
    val state = home()
    val created = CreatedCommands(state.resolve("created.txt"))
    val approvals = j3.worktrees.SetupApprovals(state.resolve("approved.json"))
    val rows = listOf(row("Setup", "npm install", run = true), row("test", "npm test"), CommandRow("skipped", "x", false, null, include = false))
    val saved = saveCommands(repo.toString(), null, folderId(repo.toString()), rows, approveFor = repo.toString(), created, approvals)
    assertEquals(CommandsSaved(null, newFile = true), saved)
    assertEquals(listOf(ProjectScript("Setup", "npm install", true), ProjectScript("test", "npm test")), ProjectActions.load(repo.toString()).scripts)
    assertTrue(approvals.isApproved(repo.toString(), listOf("npm install")))
    assertFalse(approvals.isApproved(repo.toString(), listOf("npm install", "npm test")))
    // The last row goes: the file j3 made goes with it.
    val text = Files.readString(repo.resolve("j3.json"))
    assertTrue(created.isCreated(repo.resolve("j3.json"), text))
    assertEquals(CommandsSaved(null, newFile = false), saveCommands(repo.toString(), text, folderId(repo.toString()), emptyList(), approveFor = repo.toString(), created, approvals))
    assertFalse(Files.exists(repo.resolve("j3.json")))
    assertFalse(created.isCreated(repo.resolve("j3.json"), text))
  }

  @Test
  fun `a file j3 did not make keeps an empty list, a file with a problem is not written over, and nothing is approved when nothing was written`() {
    val repo = Files.createTempDirectory("j3-commands-repo")
    val state = home()
    val created = CreatedCommands(state.resolve("created.txt"))
    val approvals = j3.worktrees.SetupApprovals(state.resolve("approved.json"))
    val file = repo.resolve("j3.json")
    Files.writeString(file, """{"scripts":[{"name":"a","command":"b"}]}""")
    assertNull(saveCommands(repo.toString(), Files.readString(file), folderId(repo.toString()), emptyList(), approveFor = repo.toString(), created, approvals).problem)
    assertEquals("""{"scripts":[]}""", Files.readString(file).replace(Regex("\\s"), ""))
    Files.writeString(file, "{ nope")
    val refused = saveCommands(repo.toString(), "{ nope", folderId(repo.toString()), listOf(row("Setup", "rm -rf /", run = true)), approveFor = repo.toString(), created, approvals)
    assertEquals("j3.json could not be read: it is not valid JSON.", refused.problem)
    assertEquals("{ nope", Files.readString(file))
    assertFalse(approvals.isApproved(repo.toString(), listOf("rm -rf /")))
    // Changed since the dialog read it.
    Files.writeString(file, """{"scripts":[]}""")
    assertEquals("j3.json changed on disk. Try again.", saveCommands(repo.toString(), "{}", folderId(repo.toString()), listOf(row("a", "b")), approveFor = null, created, approvals).problem)
    // No row and no file: nothing to do, and no file is made.
    val empty = Files.createTempDirectory("j3-commands-empty")
    assertEquals(CommandsSaved(null, newFile = false), saveCommands(empty.toString(), null, folderId(empty.toString()), emptyList(), approveFor = null, created, approvals))
    assertFalse(Files.exists(empty.resolve("j3.json")))
  }

  @Test
  fun `the files a repository declares its commands in are read for the suggestions, each up to a limit`() {
    val repo = Files.createTempDirectory("j3-commands-read")
    Files.writeString(repo.resolve("package.json"), """{"scripts":{"test":"t"}}""")
    Files.writeString(repo.resolve("yarn.lock"), "lots")
    Files.writeString(repo.resolve("other.txt"), "x")
    Files.createDirectory(repo.resolve("Makefile"))
    val read = readSuggestionFiles(repo.toString())
    assertEquals(setOf("package.json", "yarn.lock"), read.keys)
    assertEquals(listOf("yarn install", "yarn run test"), commands(suggestScripts(read)))
  }

  @Test
  fun `a name that is more than a plain word is not made into a command line`() {
    val pack = """{"scripts":{"test; touch /tmp/x":"t","ok:unit":"t","-rf":"t","a b":"t","quo'te":"t","build":"b"}}"""
    assertEquals(listOf("npm install", "npm run build", "npm run ok:unit"), commands(suggestScripts(mapOf("package.json" to pack))))
    assertEquals(listOf("composer install", "composer cs-fix"), commands(suggestScripts(mapOf("composer.json" to """{"scripts":{"cs-fix":"x","a;b":"y","${'$'}(x)":"z"}}"""))))
  }

  @Test
  fun `a file is j3's only while it is the text j3 wrote - another file at its place is somebody's`() {
    val repo = Files.createTempDirectory("j3-commands-own")
    val created = CreatedCommands(home().resolve("created.txt"))
    val file = repo.resolve("j3.json")
    created.note(file, "one")
    assertTrue(created.isCreated(file, "one"))
    assertFalse(created.isCreated(file, "two"))
    assertFalse(created.isCreated(repo.resolve("other.json"), "one"))
    // j3 wrote it again: the text it wrote last is the one that counts.
    created.note(file, "two")
    assertTrue(created.isCreated(file, "two"))
    assertFalse(created.isCreated(file, "one"))
    created.forget(file)
    assertFalse(created.isCreated(file, "two"))
  }

  @Test
  fun `a file that was put in the place of the one j3 made keeps an empty list when its last row goes`() {
    val repo = Files.createTempDirectory("j3-commands-replaced")
    val state = home()
    val created = CreatedCommands(state.resolve("created.txt"))
    val approvals = j3.worktrees.SetupApprovals(state.resolve("approved.json"))
    saveCommands(repo.toString(), null, folderId(repo.toString()), listOf(row("a", "b")), approveFor = null, created, approvals)
    val file = repo.resolve("j3.json")
    val theirs = """{"scripts":[{"name":"mine","command":"x"}]}"""
    Files.writeString(file, theirs)
    assertNull(saveCommands(repo.toString(), theirs, folderId(repo.toString()), emptyList(), approveFor = null, created, approvals).problem)
    assertTrue(Files.exists(file))
    assertEquals("""{"scripts":[]}""", Files.readString(file).replace(Regex("\\s"), ""))
  }

  @Test
  fun `the rows written to the main checkout keep the keys of the main checkout's own scripts`() {
    val rows = listOf(row("Tests", "t", was = "Test"), row("dev", "d"), row("Setup", "s", was = "Setup"), row("new", "n", was = "gone"))
    // Main has Setup and dev, and no Test: a row goes by the name main knows it under, or is new there.
    assertEquals(listOf(null, "dev", "Setup", null), rowsFor(rows, setOf("Setup", "dev")).map { it.was })
  }

  @Test
  fun `a worktree with no file starts from the commands of the main checkout, and from suggestions when there is none anywhere`() {
    val main = ProjectActions(listOf(ProjectScript("test", "make test", true)), null)
    assertEquals(listOf(CommandRow("test", "make test", true)), dialogRows(null, ProjectActions(emptyList(), null), listOf(ProjectScript("x", "y")), main))
    assertEquals(listOf(CommandRow("x", "y")), dialogRows(null, ProjectActions(emptyList(), null), listOf(ProjectScript("x", "y")), null))
    assertEquals(listOf(CommandRow("x", "y")), dialogRows(null, ProjectActions(emptyList(), null), listOf(ProjectScript("x", "y")), ProjectActions(emptyList(), "broken")))
    assertEquals(listOf(CommandRow("a", "b", false, was = "a")), dialogRows("{}", ProjectActions(listOf(ProjectScript("a", "b")), null), emptyList(), main))
  }

  @Test
  fun `a thread in a worktree edits the worktree's file, whichever folder has one`() {
    assertEquals("/w" to "/p", editFolders("/p", "/w"))
    assertEquals("/p" to "/p", editFolders("/p", null))
  }

  @Test
  fun `a file larger than any list of commands is not read`() {
    val repo = Files.createTempDirectory("j3-commands-big")
    Files.writeString(repo.resolve("j3.json"), "{\"scripts\":[],\"x\":\"" + "y".repeat(1_100_000) + "\"}")
    assertEquals("j3.json is larger than 1 MB, so j3 does not read it.", ProjectActions.load(repo.toString()).problem)
    assertEquals("j3.json is larger than 1 MB, so j3 does not read it.", ProjectActions.add(repo.toString(), "a", "b", readText = null))
    assertNull(ProjectActions.readBounded(repo.resolve("j3.json")))
    assertEquals("{}", ProjectActions.readBounded(repo.resolve("small.json").also { Files.writeString(it, "{}") }))
  }

  @Test
  fun `what j3 notes as its own is the text it wrote, not what is at the place a moment later`() {
    val repo = Files.createTempDirectory("j3-commands-noted")
    val state = home()
    val created = CreatedCommands(state.resolve("created.txt"))
    val approvals = j3.worktrees.SetupApprovals(state.resolve("approved.json"))
    val file = repo.resolve("j3.json")
    // Somebody puts a file of their own in the place right after j3's write.
    val theirs = """{"scripts":[{"name":"mine","command":"x"}]}"""
    saveCommands(repo.toString(), null, folderId(repo.toString()), listOf(row("a", "b")), approveFor = null, created, approvals, afterWrite = { Files.writeString(file, theirs) })
    assertFalse(created.isCreated(file, theirs))
    assertEquals(LastRow.EMPTY_LIST, afterLastRow(created.isCreated(file, theirs), hasOtherKeys(theirs)))
  }
}
