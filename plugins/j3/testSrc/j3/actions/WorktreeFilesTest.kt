package j3.actions

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** The tab "Files for worktrees" of the dialog "Project commands". */
class WorktreeFilesTest {
  @TempDir lateinit var temp: Path
  private fun write(path: Path, text: String = "x"): Path = Files.writeString(Files.createDirectories(path.parent).resolve(path.fileName), text)

  @Test
  fun `the listed files are ticked, what was found and is not listed is offered without a tick, and an environment file keeps its warning`() {
    val tab = filesTab(listOf("CLAUDE.local.md", ".claude/settings.local.json", "CLAUDE.local.md"), listOf(".claude/settings.local.json", ".mcp.json", ".codex/config.toml", ".env", ".env.local"))
    assertEquals(listOf(FileRow("CLAUDE.local.md", true, "your own instructions", false), FileRow(".claude/settings.local.json", true, "agent settings, yours", false)), tab.copied)
    assertEquals(
      listOf(FileRow(".mcp.json", false, "MCP servers", false), FileRow(".codex/config.toml", false, "agent settings", false),
             FileRow(".env", false, SECRETS_NOTE, true), FileRow(".env.local", false, SECRETS_NOTE, true)),
      tab.found,
    )
    assertEquals("Files for worktrees" to "2", filesTabTitle(tab))
    assertEquals("Files for worktrees" to null, filesTabTitle(filesTab(emptyList(), listOf(".env"))))
    // Ticked by the user, or listed in the file: the warning stays beside it.
    assertEquals(FileRow(".env", true, "may contain secrets; copied as is", true), toggled(tab, ".env").found[2])
    assertEquals(listOf(FileRow("config/.env.production", true, SECRETS_NOTE, true)), filesTab(listOf("config/.env.production"), emptyList()).copied)
    // An entry that is no path of the project and names an environment file says both.
    assertEquals(listOf(FileRow("../.env", true, "${j3.worktrees.NOT_A_PATH} · $SECRETS_NOTE", true)), filesTab(listOf("../.env"), emptyList()).copied)
    // A file with no word of its own, and an entry of the list that is no path of the project.
    assertEquals(listOf(FileRow("tools/local.cfg", true, null, false), FileRow("../x", true, j3.worktrees.NOT_A_PATH, true)), filesTab(listOf("tools/local.cfg", "../x"), emptyList()).copied)
  }

  @Test
  fun `a click turns one tick, the row stays in its place, and the list to write is the ticked paths in the order of the rows - nothing when it is the list of the file`() {
    val listed = listOf("CLAUDE.local.md", ".claude/settings.local.json")
    val tab = filesTab(listed, listOf(".mcp.json", ".env"))
    assertNull(copyListToSave(tab, listed))
    val one = toggled(toggled(tab, "CLAUDE.local.md"), ".mcp.json")
    assertEquals(listOf("CLAUDE.local.md", ".claude/settings.local.json"), one.copied.map { it.path })
    assertEquals(listOf(false, true), one.copied.map { it.ticked })
    assertEquals(listOf(".claude/settings.local.json", ".mcp.json"), copyListToSave(one, listed))
    assertEquals("Files for worktrees" to "2", filesTabTitle(one))
    // Turned back: nothing to write.
    assertNull(copyListToSave(toggled(toggled(one, "CLAUDE.local.md"), ".mcp.json"), listed))
    assertEquals(emptyList<String>(), copyListToSave(toggled(toggled(tab, "CLAUDE.local.md"), ".claude/settings.local.json"), listed))
    // A path nobody has a row for changes nothing.
    assertEquals(tab, toggled(tab, "none"))
  }

  @Test
  fun `Add path takes a path inside the project as a ticked row, ticks the row a path has already, and says why it takes another not`() {
    val tab = filesTab(listOf("a.txt"), listOf(".env"))
    val added = (addPath(tab, "  cfg/local.json ") as AddPath.Added).tab
    assertEquals(listOf(FileRow("a.txt", true, null, false), FileRow("cfg/local.json", true, null, false)), added.copied)
    assertEquals(tab.found, added.found)
    // Has a row: ticked where it stands, no second row.
    assertEquals(listOf(FileRow(".env", true, SECRETS_NOTE, true)), (addPath(tab, ".env") as AddPath.Added).tab.found)
    assertEquals(tab.copied, (addPath(toggled(tab, "a.txt"), "a.txt") as AddPath.Added).tab.copied)
    assertEquals(AddPath.No(ADD_PATH_EMPTY), addPath(tab, "  "))
    for (bad in listOf("../x", "/etc/hosts", "~/.ssh/id", ".git/config", "sub/.git/config", "a//b", "a\\b")) assertEquals(AddPath.No(ADD_PATH_REFUSED), addPath(tab, bad), bad)
  }

  @Test
  fun `the files a worktree would lack are found by name - regular files that git does not track, no link followed, no file opened`() {
    val project = Files.createDirectories(temp.resolve("app"))
    val outside = Files.createDirectories(temp.resolve("outside"))
    write(project.resolve(".claude/settings.local.json"))
    write(project.resolve("CLAUDE.local.md"))
    write(project.resolve(".mcp.json"))
    write(project.resolve(".codex/config.toml"))
    write(project.resolve(".codex/auth.json"))
    Files.createDirectories(project.resolve(".codex/sessions"))
    write(project.resolve(".env"))
    write(project.resolve(".env.local"))
    write(project.resolve(".env.example"))
    write(project.resolve("README.md"))
    // What is no regular file is not offered: a folder, and a link, also one to a file of the project.
    Files.createDirectories(project.resolve(".envs"))
    Files.createSymbolicLink(project.resolve(".env.link"), outside.resolve("secret"))
    Files.createSymbolicLink(project.resolve(".env.inside"), project.resolve(".env"))
    // A file that cannot be read at all is named all the same: nothing is opened to find it.
    val locked = write(project.resolve(".env.locked"))
    Files.setPosixFilePermissions(locked, emptySet())
    val asked = ArrayList<List<String>>()
    val found = findWorktreeFiles(project) { paths -> asked += paths; setOf(".env.example", ".mcp.json") }
    assertEquals(listOf(".claude/settings.local.json", "CLAUDE.local.md", ".codex/auth.json", ".codex/config.toml", ".env", ".env.local", ".env.locked"), found.names)
    assertNull(found.problem)
    assertEquals(listOf(listOf(".claude/settings.local.json", "CLAUDE.local.md", ".mcp.json", ".codex/auth.json", ".codex/config.toml", ".env", ".env.example", ".env.local", ".env.locked")), asked)
  }

  @Test
  fun `a folder of agent settings that is a link is not looked into, git that cannot say gives no suggestion and a reason, and a folder with none of these files is not asked about`() {
    val project = Files.createDirectories(temp.resolve("app"))
    val outside = Files.createDirectories(temp.resolve("outside"))
    write(outside.resolve("config.toml"))
    write(outside.resolve("settings.local.json"))
    Files.createSymbolicLink(project.resolve(".codex"), outside)
    Files.createSymbolicLink(project.resolve(".claude"), outside)
    var asked = 0
    assertEquals(FoundFiles(), findWorktreeFiles(project) { asked++; emptySet() })
    assertEquals(0, asked)
    write(project.resolve(".env"))
    assertEquals(FoundFiles(problem = GIT_NOT_ASKED), findWorktreeFiles(project) { null })
    assertEquals(FoundFiles(problem = GIT_NOT_ASKED), findWorktreeFiles(project) { error("no git") })
    assertEquals(FoundFiles(listOf(".env")), findWorktreeFiles(project) { emptySet() })
    assertEquals(FoundFiles(problem = SCAN_FAILED), findWorktreeFiles(temp.resolve("not-there")) { emptySet() })
    // A folder of agent settings that becomes a link while it is looked into: what was listed there is not offered.
    Files.delete(project.resolve(".codex"))
    Files.delete(project.resolve(".claude"))
    write(project.resolve(".codex/config.toml"))
    val swapped = findWorktreeFiles(project, afterLook = { name ->
      if (name == ".codex") {
        Files.move(project.resolve(".codex"), project.resolve("codex-was"))
        Files.createSymbolicLink(project.resolve(".codex"), outside)
      }
    }) { emptySet() }
    assertEquals(FoundFiles(listOf(".env")), swapped)
    // More files than are offered: a few, and the look ends.
    for (index in 1..SUGGESTIONS_MAX + 9) write(project.resolve(".env.n%03d".format(index)))
    assertEquals(SUGGESTIONS_MAX, findWorktreeFiles(project) { emptySet() }.names.size)
  }

  @Test
  fun `the list of the file is written as it is ticked - a path taken out is gone, the other keys stay, and an empty list takes the key away`() {
    fun ok(result: AddScript) = (result as AddScript.Ok).text
    val was = """{"version":2,"copyToWorktree":["a.txt","b.txt"],"scripts":[{"name":"t","command":"x"}]}"""
    val text = ok(withCopyPaths(was, listOf("b.txt", "c/d.txt"), replace = true))
    assertEquals(listOf("b.txt", "c/d.txt"), ProjectActions.parse(text).copyToWorktree)
    assertEquals(listOf("version", "copyToWorktree", "scripts"), (kotlinx.serialization.json.Json.parseToJsonElement(text) as kotlinx.serialization.json.JsonObject).keys.toList())
    assertEquals(listOf(ProjectScript("t", "x")), ProjectActions.parse(text).scripts)
    val none = ok(withCopyPaths(was, emptyList(), replace = true))
    assertEquals(listOf("version", "scripts"), (kotlinx.serialization.json.Json.parseToJsonElement(none) as kotlinx.serialization.json.JsonObject).keys.toList())
    // No file yet: one with the list alone. Nothing ticked and no file: nothing is made.
    assertEquals("{\n  \"copyToWorktree\": [\n    \".env\"\n  ]\n}\n", ok(withCopyPaths(null, listOf(".env"), replace = true)))
    assertTrue(withCopyPaths(null, emptyList(), replace = true) is AddScript.Refused)
    // An entry the file had stays as it is written while it is ticked; a new one must be a path of the project.
    assertEquals(listOf("../old", "a.txt"), ProjectActions.parse(ok(withCopyPaths("""{"copyToWorktree":["../old"]}""", listOf("../old", "a.txt", "../new"), replace = true))).copyToWorktree)
    assertEquals("j3.json could not be read: it is not valid JSON.", (withCopyPaths("{", listOf("a"), replace = true) as AddScript.Refused).reason)
    // The same list: the text as it is, to the letter.
    assertEquals(was, ok(withCopyPaths(was, listOf("a.txt", "b.txt"), replace = true)))
    // A key with an empty list goes when nothing is ticked.
    assertEquals(listOf("version"), (kotlinx.serialization.json.Json.parseToJsonElement(ok(withCopyPaths("""{"version":2,"copyToWorktree":[]}""", emptyList(), replace = true))) as kotlinx.serialization.json.JsonObject).keys.toList())
  }

  @Test
  fun `a save writes the list to the project's own checkout, in one step with its commands, and never to the file of a worktree`() {
    val project = Files.createDirectories(temp.resolve("app"))
    val tree = Files.createDirectories(temp.resolve("tree"))
    val created = CreatedCommands(temp.resolve("created.txt"))
    val approvals = j3.worktrees.SetupApprovals(temp.resolve("approved.json"))
    val file = project.resolve(ProjectActions.FILE_NAME)
    fun read(folder: Path = project) = readCommandsTarget(folder.toString(), project.toString()) { emptySet() }
    // No file, no command, one file ticked: a file with the list alone.
    assertEquals(CommandsSaved(null, newFile = true), saveTarget(read(), emptyList(), alsoMain = false, created, approvals, copy = listOf(".env")))
    assertEquals("{\n  \"copyToWorktree\": [\n    \".env\"\n  ]\n}\n", Files.readString(file))
    // Commands and the list, in one write.
    var target = read()
    assertEquals(project.toString() to listOf(".env"), target.files.folder to target.files.listed)
    assertNull(target.files.elsewhere)
    assertNull(saveTarget(target, listOf(CommandRow("dev", "npm run dev")), alsoMain = false, created, approvals, copy = listOf(".env", "CLAUDE.local.md")).problem)
    assertEquals(listOf("dev") to listOf(".env", "CLAUDE.local.md"), ProjectActions.load(project.toString()).let { it.scripts.map { script -> script.name } to it.copyToWorktree })
    // A list that was not changed is left alone, and the last command going does not take a file that lists files.
    target = read()
    assertNull(saveTarget(target, emptyList(), alsoMain = false, created, approvals, copy = null).problem)
    assertEquals(listOf(".env", "CLAUDE.local.md"), ProjectActions.load(project.toString()).copyToWorktree)
    // A file j3 made itself, with one command: its last command goes while a file is ticked, and the file stays.
    val own = Files.createDirectories(temp.resolve("own"))
    fun readOwn() = readCommandsTarget(own.toString(), own.toString()) { emptySet() }
    assertNull(saveTarget(readOwn(), listOf(CommandRow("dev", "x")), alsoMain = false, created, approvals).problem)
    assertNull(saveTarget(readOwn(), emptyList(), alsoMain = false, created, approvals, copy = listOf("a.txt")).problem)
    assertEquals(listOf("a.txt"), ProjectActions.load(own.toString()).copyToWorktree)
    // A thread in a worktree: the list is the main checkout's, also when the commands go to the worktree alone.
    Files.writeString(tree.resolve(ProjectActions.FILE_NAME), """{"scripts":[{"name":"t","command":"x"}]}""")
    target = read(tree)
    assertEquals(project.toString() to listOf(".env", "CLAUDE.local.md"), target.files.folder to target.files.listed)
    assertTrue(target.files.elsewhere!!.startsWith("This list is kept in the j3.json of the main checkout, "), target.files.elsewhere)
    assertNull(saveTarget(target, listOf(CommandRow("t", "x", was = "t")), alsoMain = false, created, approvals, copy = listOf("CLAUDE.local.md")).problem)
    assertEquals(listOf("CLAUDE.local.md"), ProjectActions.load(project.toString()).copyToWorktree)
    assertEquals(emptyList<String>(), ProjectActions.load(tree.toString()).copyToWorktree)
    // With the commands written to both: the main checkout gets its commands and the list in one write.
    target = read(tree)
    assertNull(saveTarget(target, listOf(CommandRow("t", "x", was = "t")), alsoMain = true, created, approvals, copy = listOf("b.txt")).problem)
    assertEquals(listOf("t") to listOf("b.txt"), ProjectActions.load(project.toString()).let { it.scripts.map { script -> script.name } to it.copyToWorktree })
    assertEquals(emptyList<String>(), ProjectActions.load(tree.toString()).copyToWorktree)
    // The main checkout's file was saved by someone since it was read: said, and not written over.
    target = read(tree)
    Files.writeString(file, """{"copyToWorktree":["theirs.txt"]}""")
    val late = saveTarget(target, listOf(CommandRow("t", "x", was = "t")), alsoMain = false, created, approvals, copy = listOf("mine.txt")).problem
    assertTrue(late!!.startsWith("The worktree's j3.json was saved. The main checkout's was not: "), late)
    assertEquals(listOf("theirs.txt"), ProjectActions.load(project.toString()).copyToWorktree)
    // A file that cannot be read: the tab says why, and no file is offered to add to it.
    Files.writeString(file, "{ \"copyToWorktree\": [")
    Files.writeString(project.resolve(".env"), "x")
    var asked = 0
    val broken = readCommandsTarget(project.toString(), project.toString()) { asked++; emptySet() }
    assertEquals(Triple(true, emptyList<String>(), 0), Triple(broken.files.problem != null, broken.files.found.names, asked))
    // What was found is offered: names only.
    Files.delete(file)
    assertEquals(listOf(".env"), read().files.found.names)
  }

  @Test
  fun `Add path takes no path that leads out of the project through a link, however it is spelled`() {
    val project = Files.createDirectories(temp.resolve("add/app"))
    val outside = Files.createDirectories(temp.resolve("add/outside"))
    write(outside.resolve("secret"))
    write(project.resolve("cfg/there.json"))
    Files.createSymbolicLink(project.resolve("link"), outside)
    Files.createSymbolicLink(project.resolve("inner"), project.resolve("cfg"))
    Files.createSymbolicLink(project.resolve("out.txt"), outside.resolve("secret"))
    Files.createSymbolicLink(project.resolve("broken"), temp.resolve("add/nowhere"))
    for (bad in listOf("link/secret", "link/not/there/yet", "out.txt", "broken", "broken/x", "../outside/secret", "")) assertFalse(staysInside(project, bad), bad)
    // A file that is not there yet is one of the project when the folders that are there are.
    for (good in listOf("cfg/there.json", "cfg/local.json", "new/folder/file", "inner/there.json")) assertTrue(staysInside(project, good), good)
    // A project that is not there holds nothing.
    assertFalse(staysInside(temp.resolve("add/none"), "a.txt"))
    val tab = filesTab(listOf("link/secret"), listOf("out.txt"))
    assertEquals(AddPath.No(ADD_PATH_REFUSED), addPath(filesTab(emptyList(), emptyList()), "link/secret") { staysInside(project, it) })
    // A row that is there is not ticked through it either.
    assertEquals(AddPath.No(ADD_PATH_REFUSED), addPath(toggled(tab, "link/secret"), "link/secret") { staysInside(project, it) })
    assertEquals(AddPath.No(ADD_PATH_REFUSED), addPath(tab, "out.txt") { staysInside(project, it) })
    var asked = 0
    assertTrue(addPath(tab, "cfg/local.json") { asked++; staysInside(project, it) } is AddPath.Added)
    // What the text already says no to is not asked of the disk.
    assertEquals(AddPath.No(ADD_PATH_REFUSED), addPath(tab, "../x") { asked++; true })
    assertEquals(AddPath.No(ADD_PATH_EMPTY), addPath(tab, " ") { asked++; true })
    assertEquals(1, asked)
  }

  @Test
  fun `an answer of the disk about a path is of the press that asked for it - an older press adds nothing`() {
    val asked = ArrayList<Pair<String, (Boolean) -> Unit>>()
    var changes = 0
    val panel = WorktreeFilesPanel(FilesTarget(folder = temp.toString()), 520, askInside = { path, then -> asked += path to then }) { changes++ }
    assertNull(panel.add("first.txt"))
    assertNull(panel.add("second.txt"))
    assertEquals(listOf("first.txt", "second.txt"), asked.map { it.first })
    // The answer for the first press comes late: the press after it is the one that counts.
    asked[0].second(true)
    assertEquals(emptyList<String>() to 0, panel.tab.copied.map { it.path } to changes)
    asked[1].second(true)
    assertEquals(listOf("second.txt") to 1, panel.tab.copied.map { it.path } to changes)
    // A no for the press that counts is said, and the answer of an older press does not hide it.
    panel.add("third.txt")
    panel.add("fourth.txt")
    asked[3].second(false)
    assertEquals(ADD_PATH_REFUSED, panel.refused)
    asked[2].second(true)
    assertEquals(ADD_PATH_REFUSED to listOf("second.txt"), panel.refused to panel.tab.copied.map { it.path })
  }
}
