package j3.dev

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class WorktreeCleanRealTest {
  @Test
  fun `the commands that make threads and pictures are not run outside the dev home, and the others are`() {
    val same: (String) -> String = { it }
    for (command in listOf("p7k", "p7l", "p7l skills", "p7m run", "p7m resources", "p8a setup", "p8a queue", "p8a detached", "p8a commands-window", "p8a plan")) {
      assertNull(devOnlyProblem(command, "/Users/u/.j3-dev", "/Users/u", same), command)
      assertEquals("the j3 home is the user's .j3", devOnlyProblem(command, "/Users/u/.j3", "/Users/u", same), command)
      assertNotNull(devOnlyProblem(command, null, "/Users/u", same), command)
      assertNotNull(devOnlyProblem(command, "/Users/u/elsewhere", "/Users/u", same), command)
    }
    // The commands of the background work make threads and pictures, and one of them sends a prompt to a real agent.
    for (command in listOf("background", "background-shots", "background-real", "own-turn", "own-turn-shots", "own-turn-real", "own-turn-real-supervised", "subagents", "subagents-shots", "subagents-real", "worklog-shots", "files-calm", "files-calm-own", "files-keep", "files-terminal")) {
      assertNull(devOnlyProblem(command, "/Users/u/.j3-dev", "/Users/u", same), command)
      assertEquals("the j3 home is the user's .j3", devOnlyProblem(command, "/Users/u/.j3", "/Users/u", same), command)
      assertNotNull(devOnlyProblem(command, null, "/Users/u", same), command)
    }
    // Codex on bdd3f5b9e61b: `model-start` starts the real agents and makes threads of its own.
    assertEquals("the j3 home is the user's .j3", devOnlyProblem("model-start", "/Users/u/.j3", "/Users/u", same))
    assertNotNull(devOnlyProblem("model-start", null, "/Users/u", same))
    assertNull(devOnlyProblem("model-start", "/Users/u/.j3-dev", "/Users/u", same))
    // Codex on 45bcd8a335: the Copy pictures make a thread and draw every Copy button another way.
    assertEquals("the j3 home is the user's .j3", devOnlyProblem("m6-copy", "/Users/u/.j3", "/Users/u", same))
    assertNotNull(devOnlyProblem("m6-copy", null, "/Users/u", same))
    assertNotNull(devOnlyProblem("m5-html", null, "/Users/u", same))
    // Codex on the closing review: the commands of the restyle make a repository, threads or a setting of their own.
    for (command in listOf("pulls-rows", "pulls-none", "changes-turn", "changes-empty", "changes-more", "changes-grouped", "changes-amend", "changes-long", "threads-filter-on", "threads-scroll 4", "tab-icons")) {
      assertEquals("the j3 home is the user's .j3", devOnlyProblem(command, "/Users/u/.j3", "/Users/u", same), command)
      assertNull(devOnlyProblem(command, "/Users/u/.j3-dev", "/Users/u", same), command)
    }
    // Final review of part 36: the pictures of the panels are written into the j3 home.
    for (command in listOf("panels-artifacts", "panels-details")) {
      assertNull(devOnlyProblem(command, "/Users/u/.j3-dev", "/Users/u", same), command)
      assertNull(devOnlyProblem(command, "/Users/u/.j3-dev-panels", "/Users/u", same), command)
      assertEquals("the j3 home is the user's .j3", devOnlyProblem(command, "/Users/u/.j3", "/Users/u", same), command)
      assertNotNull(devOnlyProblem(command, null, "/Users/u", same), command)
      assertNotNull(devOnlyProblem(command, "/Users/u/elsewhere", "/Users/u", same), command)
    }
    // A command that only looks is not held back by this.
    assertNull(devOnlyProblem("wheel", "/Users/u/.j3", "/Users/u", same))
    // A name that only begins like one of them is another command.
    assertNull(devOnlyProblem("p7kx", "/Users/u/.j3", "/Users/u", same))
  }

  @Test
  fun `the command runs in the dev home only`() {
    val same: (String) -> String = { it }
    assertNull(devHomeProblem("/Users/u/.j3-dev", "/Users/u", same))
    assertEquals("the j3.home property is not set: this is not the dev home", devHomeProblem(null, "/Users/u", same))
    assertNotNull(devHomeProblem(" ", "/Users/u", same))
    assertEquals("the j3 home is the user's .j3", devHomeProblem("/Users/u/.j3", "/Users/u", same))
    assertEquals("the j3 home is the user's .j3", devHomeProblem("/Users/u/.j3/dev", "/Users/u", same))
    assertNotNull(devHomeProblem("/Users/u/.j3-other", "/Users/u", same))
    assertNotNull(devHomeProblem("/Users/u/.j3-dev/inner", "/Users/u", same))
  }

  @Test
  fun `each checkout has a dev home of its own beside the user's j3`() {
    val same: (String) -> String = { it }
    // `tools/dev-app.sh <checkout>`: the main checkout keeps `.j3-dev`, another one `.j3-dev-<its name>`.
    assertNull(devHomeProblem("/Users/u/.j3-dev-nav", "/Users/u", same))
    assertNull(devHomeProblem("/Users/u/.j3-dev-b2", "/Users/u", same))
    for (other in listOf("/Users/u/.j3-dev-", "/Users/u/.j3-dev-nav/inner", "/Users/u/.j3-dev-Nav", "/Users/u/.j3-dev-a.b", "/Users/u/.j3-dev-a b",
                         "/Users/u/x/.j3-dev-nav", "/Users/u/.j3-dev-" + "n".repeat(33))) {
      assertNotNull(devHomeProblem(other, "/Users/u", same), other)
    }
    // A dev home that is a link into the user's .j3 is the user's .j3.
    assertEquals("the j3 home is the user's .j3", devHomeProblem("/Users/u/.j3-dev-nav", "/Users/u") { if (it.endsWith("-nav")) "/Users/u/.j3/x" else it })
  }

  @Test
  fun `a dev home that is a link to the user's home does not pass`(@TempDir dir: Path) {
    val live = Files.createDirectories(dir.resolve(".j3"))
    Files.createSymbolicLink(dir.resolve(".j3-dev"), live)
    assertEquals("the j3 home is the user's .j3", devHomeProblem(dir.resolve(".j3-dev").toString(), dir.toString()))
  }

  private fun thread(id: String, project: String, session: String? = null) =
    j3.threads.J3Thread(id, "New thread", project, "replay", null, j3.threads.ThreadState.IDLE, session, 1, 1)

  @Test
  fun `a thread the app made for a dev folder and nobody started is the dev run's to remove, in the dev home only`() {
    val threads = listOf(
      thread("recorded", "/dev/many"), thread("stray", "/dev/many"), thread("started", "/dev/many", session = "s"),
      thread("said", "/dev/many"), thread("elsewhere", "/Users/u/code"),
    )
    val inHome: (String) -> Boolean = { it.startsWith("/dev/") }
    val untouched: (String) -> Boolean = { it != "said" }
    assertEquals(listOf("stray"), strayDevThreads(threads, setOf("recorded"), inDevHome = true, inHome, untouched).map { it.id })
    // Outside the dev home nothing is ever taken for a stray.
    assertEquals(emptyList<String>(), strayDevThreads(threads, setOf("recorded"), inDevHome = false, inHome, untouched).map { it.id })
  }

  @Test
  fun `a thread is untouched only when its folder holds its record and nothing else, and a folder that cannot be listed is not`(@TempDir dir: Path) {
    val bare = Files.createDirectories(dir.resolve("bare"))
    Files.writeString(bare.resolve("thread.json"), "{}")
    assertEquals(true, onlyItsRecord(bare))
    val said = Files.createDirectories(dir.resolve("said"))
    Files.writeString(said.resolve("thread.json"), "{}")
    Files.writeString(said.resolve("transcript.jsonl"), "not json at all")
    assertEquals(false, onlyItsRecord(said))
    val drafted = Files.createDirectories(dir.resolve("drafted"))
    Files.writeString(drafted.resolve("thread.json"), "{}")
    Files.writeString(drafted.resolve("draft.json"), "{}")
    assertEquals(false, onlyItsRecord(drafted))
    // Not there, or a file where the folder should be: nothing is known, so it is not called untouched.
    assertEquals(false, onlyItsRecord(dir.resolve("gone")))
    assertEquals(false, onlyItsRecord(bare.resolve("thread.json")))
  }

  @Test
  fun `a stray goes as one step, its tab closed, the draft of the close written, then asked again and deleted together`() = kotlinx.coroutines.runBlocking {
    val steps = ArrayList<String>()
    val listed = thread("stray", "/dev/many")
    var now = listed
    val gone = removeStray(
      listed, closeTab = { steps += "close" }, draftWritten = { steps += "draft" },
      deleteIf = { onlyIf -> steps += "ask"; onlyIf(now).also { if (it) steps += "delete" } }, stray = { true },
    )
    assertEquals(true, gone)
    assertEquals(listOf("close", "draft", "ask", "delete"), steps)
    // Typed in or started while its tab closed: it stays.
    steps.clear()
    assertEquals(false, removeStray(listed, { steps += "close" }, { steps += "draft" }, { onlyIf -> steps += "ask"; onlyIf(now) }, stray = { false }))
    assertEquals(listOf("close", "draft", "ask"), steps)
    // Moved to another project meanwhile: it is not the thread that was listed.
    now = thread("stray", "/dev/other")
    assertEquals(false, removeStray(listed, {}, {}, { onlyIf -> onlyIf(now) }, stray = { true }))
  }

  @Test
  fun `in the dev home every thread that lies in it is the dev run's, also one that was started and that no dev command recorded`() {
    val inHome: (String) -> Boolean = { it.startsWith("/dev/") }
    // As two dev apps on one dev home leave it: a started `pwd` thread of the dev repository that no record names.
    val left = listOf(
      thread("pwd", "/dev/dev-repo", session = "replay-1"), thread("elsewhere", "/Users/u/code", session = "s"), thread("removed", "/dev/many"),
      thread("out-worktree", "/dev/dev-repo").copy(worktreePath = "/Users/u/wt"), thread("in-worktree", "/dev/dev-repo").copy(worktreePath = "/dev/worktrees/a"),
    )
    // A thread whose repository or worktree is outside the dev home stays: deleting it would remove its checkpoints there.
    assertEquals(listOf("pwd", "in-worktree"), leftoverDevThreads(left, removed = setOf("removed"), inDevHome = true, inHome).map { it.id })
    // Outside the dev home, nothing is left over: only what a dev command recorded is ever removed there.
    assertEquals(emptyList<String>(), leftoverDevThreads(left, removed = emptySet(), inDevHome = false, inHome).map { it.id })
  }

  @Test
  fun `the note of a dev worktree stays unless it was removed`() {
    assertEquals(false, noteMayGo { false })
    assertEquals(true, noteMayGo { true })
    val errors = ArrayList<String?>()
    assertEquals(false, noteMayGo({ errors += it.message }) { throw IllegalStateException("git refused") })
    assertEquals(listOf<String?>("git refused"), errors)
  }

  @Test
  fun `a dev folder stays while a thread that is left works in it, or a worktree of it was kept`() {
    val inside: (String, String) -> Boolean = { path, folder -> path == folder || path.startsWith("$folder/") }
    val left = listOf(thread("t", "/dev/dev-repo"))
    assertEquals(true, folderInUse("/dev/dev-repo", left, emptyList(), inside))
    assertEquals(true, folderInUse("/dev/dev-repo", emptyList(), listOf("/dev/dev-repo" to "/dev/worktrees/a"), inside))
    assertEquals(true, folderInUse("/dev/many", listOf(thread("w", "/dev/x").copy(worktreePath = "/dev/many/wt")), emptyList(), inside))
    assertEquals(false, folderInUse("/dev/dev-repo", listOf(thread("o", "/dev/many")), listOf("/dev/many" to "/dev/worktrees/b"), inside))
  }

  @Test
  fun `the threads a dev command recorded are removed in the dev home only`() {
    val threads = listOf(thread("recorded", "/dev/many"), thread("other", "/dev/many"))
    assertEquals(listOf("recorded"), recordedDevThreads(threads, setOf("recorded"), inDevHome = true).map { it.id })
    assertEquals(emptyList<String>(), recordedDevThreads(threads, setOf("recorded"), inDevHome = false).map { it.id })
  }

  @Test
  fun `the plain palette command runs in the dev home only, and its line holds counts and the ids of its own threads`() {
    val same: (String) -> String = { it }
    assertEquals("the j3 home is the user's .j3", devOnlyProblem("palette", "/Users/u/.j3", "/Users/u", same))
    assertNull(devOnlyProblem("palette", "/Users/u/.j3-dev", "/Users/u", same))
    val results = j3.palette.PaletteResults(
      threads = listOf(
        j3.palette.PaletteItem.ThreadItem("made-1", "A title of the user", "project words"),
        j3.palette.PaletteItem.ThreadItem("users-own", "Another title", "more words"),
        j3.palette.PaletteItem.MessageItem("made-2", "t1-a", "words of a message", "Its title", "detail words"),
      ),
      actions = listOf(j3.palette.PaletteItem.CommandItem("j3.Share", "Share the thing", "⌘S")),
    )
    val line = paletteDevLine("showing=true size=720x200", results, listOf("made-1", "made-2", "made-3"), results.threads[0])
    assertEquals("showing=true size=720x200 threads=2+1msg files=0 text=0 actions=1+0settings found=[made-1, made-2] selected=thread", line)
  }

  @Test
  fun `the output files of the dev command background go only from their own folder in the dev home, and only when the command made it`(@org.junit.jupiter.api.io.TempDir temp: Path) {
    val home = Files.createDirectories(temp.resolve("dev-home"))
    val folder = Files.createDirectories(home.resolve("run").resolve("background"))
    assertEquals(true, backgroundFixturesAreOurs(folder, home, marked = true))
    // No mark: the command did not make the folder in this home.
    assertEquals(false, backgroundFixturesAreOurs(folder, home, marked = false))
    // A folder that is not there is not ours to write or to remove... but one that is not made yet can be made.
    val fresh = Files.createDirectories(temp.resolve("fresh-home"))
    assertEquals(true, backgroundFixturesAreOurs(fresh.resolve("run").resolve("background"), fresh, marked = true))
    // `run` is a link to the folder of another home: what lies behind it is not of this home.
    val other = Files.createDirectories(temp.resolve("live-home").resolve("run").resolve("background"))
    val linked = Files.createDirectories(temp.resolve("linked-home"))
    Files.createSymbolicLink(linked.resolve("run"), other.parent)
    assertEquals(false, backgroundFixturesAreOurs(linked.resolve("run").resolve("background"), linked, marked = true))
    // The folder itself is a link.
    val direct = Files.createDirectories(temp.resolve("direct-home").resolve("run")).parent
    Files.createSymbolicLink(direct.resolve("run").resolve("background"), other)
    assertEquals(false, backgroundFixturesAreOurs(direct.resolve("run").resolve("background"), direct, marked = true))
    // Another folder of the home is not the folder of the command.
    assertEquals(false, backgroundFixturesAreOurs(home.resolve("run"), home, marked = true))
    assertEquals(false, backgroundFixturesAreOurs(home.resolve("threads"), home, marked = true))
  }
}
