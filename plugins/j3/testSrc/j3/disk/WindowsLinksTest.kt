package j3.disk

import j3.actions.ProjectActions
import j3.agents.cleanUp
import j3.agents.removeOldAdapters
import j3.agents.replaceFolder
import j3.checkpoints.Checkpoints
import j3.git.AddEnd
import j3.git.addToGit
import j3.git.displayGit
import j3.grammars.GrammarFile
import j3.grammars.unpackGrammars
import j3.grammars.unpackedName
import j3.projects.CloneOutcome
import j3.projects.CloneTarget
import j3.projects.cloneProject
import j3.projects.countFiles
import j3.pulls.pullRepositories
import j3.repos.Entry
import j3.repos.Repo
import j3.repos.listFolder
import j3.repos.reachedWithoutLink
import j3.talk.TOOL_CLAIM
import j3.talk.askQuestionsCall
import j3.talk.runHead
import j3.talk.workRequest
import j3.threads.Scratch
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.threads.removeWhole
import j3.ui.chat.listFiles
import j3.withTempHome
import j3.worktrees.CleanupCause
import j3.worktrees.MadeWorktree
import j3.worktrees.WorktreeLook
import j3.worktrees.WorktreeManager
import j3.worktrees.git
import j3.worktrees.gitRepo
import j3.worktrees.lookAt
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.time.LocalDate

/** A junction is a way out of a folder that needs no right to make: nothing is deleted, read or written through one. */
@EnabledOnOs(OS.WINDOWS)
class WindowsLinksTest {
  /** A folder that no test may reach, with one file. */
  private fun outside(tmp: Path): Path {
    val folder = Files.createDirectories(tmp.toRealPath().resolve("outside"))
    Files.writeString(folder.resolve("kept.txt"), "kept")
    return folder
  }

  /** Fills [folder] with files, one of them read only, and two junctions to [outside]. */
  private fun fill(folder: Path, outside: Path): Path {
    val inner = Files.createDirectories(folder.resolve("inner/deep"))
    Files.writeString(folder.resolve("a.txt"), "a")
    Files.writeString(inner.resolve("b.txt"), "b").toFile().setReadOnly()
    junction(folder.resolve("lead"), outside)
    junction(inner.resolve("lead"), outside)
    return folder
  }

  private fun assertKept(outside: Path) = assertEquals("kept", runCatching { Files.readString(outside.resolve("kept.txt")) }.getOrDefault("gone"))
  private fun gone(path: Path) = assertFalse(Files.exists(path, LinkOption.NOFOLLOW_LINKS), "$path")

  @Test
  fun `a folder is deleted whole, and nothing behind a junction in it`(@TempDir tmp: Path) {
    val outside = outside(tmp)
    val folder = fill(tmp.resolve("folder"), outside)
    deleteWhole(folder)
    gone(folder)
    assertKept(outside)
    deleteWhole(folder)
    deleteWhole(junction(tmp.resolve("lead"), outside))
    gone(tmp.resolve("lead"))
    assertKept(outside)
  }

  @Test
  fun `a deleted thread leaves what a junction in its folder leads to`(@TempDir tmp: Path) {
    val outside = outside(tmp)
    removeWhole(fill(tmp.resolve("thread"), outside))
    gone(tmp.resolve("thread"))
    assertKept(outside)
  }

  @Test
  fun `a scratch folder is deleted without what a junction in it leads to`() = withTempHome { home ->
    val outside = outside(home)
    val folder = fill(Scratch.newFolder(LocalDate.of(2026, 11, 26), "abcdefgh"), outside)
    assertTrue(Scratch.delete(folder.toString()))
    gone(folder)
    assertKept(outside)
    assertFalse(Scratch.delete(junction(home.resolve("scratch/lead"), outside).toString()))
    assertKept(outside)
  }

  @Test
  fun `an install that is taken away leaves what a junction leads to`(@TempDir tmp: Path) {
    val outside = outside(tmp)
    cleanUp(fill(tmp.resolve("install"), outside))
    gone(tmp.resolve("install"))
    assertKept(outside)
    val made = Files.createDirectories(tmp.resolve("made"))
    replaceFolder(made, fill(tmp.resolve("target"), outside)) { from, to -> Files.move(from, to) }
    assertEquals(emptyList<Path>(), Files.list(tmp.resolve("target")).use { it.toList() })
    assertKept(outside)
  }

  @Test
  fun `an old adapter behind a junction is neither listed nor deleted`(@TempDir tmp: Path) {
    val outside = outside(tmp)
    val root = Files.createDirectories(tmp.toRealPath().resolve("adapters"))
    val folder = Files.createDirectories(root.resolve("tool"))
    Files.createDirectories(folder.resolve("2.0.0"))
    fill(folder.resolve("1.0.0"), outside)
    junction(folder.resolve("0.9.0"), outside)
    assertEquals(listOf("1.0.0"), removeOldAdapters(root, "tool", "2.0.0") { emptyList() })
    assertKept(outside)
  }

  @Test
  fun `grammars without their mark are replaced without what a junction leads to`(@TempDir tmp: Path) {
    val outside = outside(tmp)
    val bytes = "{}".toByteArray()
    val sha = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes))
    val index = "index".toByteArray()
    val root = Files.createDirectories(tmp.resolve("grammars"))
    fill(root.resolve(unpackedName(index)), outside)
    assertNotNull(unpackGrammars(root, index, listOf(GrammarFile("x/package.json", sha))) { bytes })
    gone(root.resolve(unpackedName(index)).resolve("a.txt"))
    assertKept(outside)
  }

  @Test
  fun `a clone that fails takes its own folder away, and not one that took its place`(@TempDir tmp: Path) {
    val outside = outside(tmp)
    val root = Files.createDirectories(tmp.toRealPath().resolve("projects"))
    fun failing(name: String, git: String) = kotlinx.coroutines.runBlocking {
      cloneProject(CloneTarget.Ok("file:///unused", root.resolve(name)), command = listOf("cmd", "/c", "$git & exit 1"))
    }
    assertTrue(failing("half", "mklink /J half\\lead \"$outside\" & echo x> half\\x.pack & attrib +R half\\x.pack") is CloneOutcome.Failed)
    gone(root.resolve("half"))
    assertKept(outside)
    assertTrue(failing("swapped", "move swapped moved & mkdir swapped & echo theirs> swapped\\theirs.txt") is CloneOutcome.Failed)
    assertEquals("theirs", Files.readString(root.resolve("swapped/theirs.txt")).trim())
    assertTrue(Files.isDirectory(root.resolve("moved")))
  }

  @Test
  fun `leftovers of snapshots go without what a junction leads to`(@TempDir tmp: Path) {
    val outside = outside(tmp)
    val folder = fill(tmp.resolve("tmp/index-old"), outside)
    Checkpoints.sweepLeftovers(tmp.resolve("tmp"), System.currentTimeMillis() + 48 * 60 * 60 * 1000L)
    gone(folder)
    assertKept(outside)
  }

  @Test
  fun `git removes a worktree without what a junction in it leads to`() = withTempHome { home ->
    val outside = outside(home)
    val repo = gitRepo(home.toRealPath().resolve("repo"))
    val manager = WorktreeManager(home.resolve("worktrees"))
    val worktree = Path.of(manager.create(repo.toString(), "t").path)
    val inner = Files.createDirectories(worktree.resolve("inner"))
    junction(worktree.resolve("lead"), outside)
    junction(inner.resolve("lead"), outside)
    val removed = runCatching { manager.remove(repo.toString(), worktree.toString(), evenWithWork = true) }.fold({ "$it" }, { "${it.message}" })
    val left = if (Files.exists(worktree)) Files.walk(worktree, 2).use { all -> all.map { worktree.relativize(it).toString() }.toList() } else null
    assertEquals(Triple("true", true, null), Triple(removed, Files.exists(outside.resolve("kept.txt")), left))
  }

  @Test
  fun `the files of a folder are listed and counted without what a junction leads to`(@TempDir tmp: Path) {
    val outside = outside(tmp)
    val folder = Files.createDirectories(tmp.toRealPath().resolve("folder"))
    Files.writeString(folder.resolve("a.txt"), "a")
    junction(folder.resolve("lead"), outside)
    junction(folder.resolve("round"), folder)
    assertEquals(listOf("a.txt"), listFiles(folder))
    assertEquals(1, countFiles(folder).count)
    assertEquals(emptyList<Entry>(), listFolder(folder.toString()))
  }

  @Test
  fun `a submodule and a git folder are not reached through a junction`(@TempDir tmp: Path) {
    val outside = gitRepo(tmp.toRealPath().resolve("outside"))
    val folder = Files.createDirectories(tmp.toRealPath().resolve("folder/libs"))
    junction(folder.resolve("proto"), outside)
    assertFalse(reachedWithoutLink(folder.parent.toString(), "libs/proto"))
    assertTrue(reachedWithoutLink(folder.parent.toString(), "libs"))
    junction(folder.resolve(".git"), outside.resolve(".git"))
    assertEquals(listOf(Entry(".git", folder = false, link = true)), listFolder(folder.toString()))
    assertEquals(emptyList<Repo>(), pullRepositories(folder.toString(), null) { "a/b" })
    assertNull(runHead(folder.toString(), "cd proto && npm test"))
  }

  @Test
  fun `the scripts of a project are not written or removed through a junction`(@TempDir tmp: Path) {
    val real = Files.createDirectories(tmp.toRealPath().resolve("real"))
    val lead = junction(tmp.toRealPath().resolve("lead"), real)
    assertEquals("j3.json was not written: its folder is a link.", ProjectActions.add(lead.toString(), "a", "b", readText = null))
    gone(real.resolve("j3.json"))
    Files.writeString(real.resolve("j3.json"), "{}")
    assertEquals("j3.json was not removed: its folder is a link.", ProjectActions.remove(lead.toString(), "{}"))
    assertTrue(Files.exists(real.resolve("j3.json")))
  }

  @Test
  fun `a junction is not added to git`(@TempDir tmp: Path) {
    val repo = gitRepo(tmp.toRealPath().resolve("repo"))
    junction(repo.resolve("docs"), outside(tmp))
    assertEquals(AddEnd.Refused("docs is behind a link now, so j3 does not add it."), addToGit(repo.toString(), "docs", folder = true))
    assertEquals("", git(repo, "diff", "--cached", "--name-only"))
  }

  @Test
  fun `a git that a junction of the project leads to is passed over`(@TempDir tmp: Path) {
    val top = tmp.toRealPath()
    val work = Files.createDirectories(top.resolve("work"))
    val own = Files.writeString(Files.createDirectories(top.resolve("bin")).resolve("git.exe"), "")
    fun found(path: Path) = displayGit(work.toString(), path.toString()).let { it.path to it.refused }
    // The project can make its junction lead elsewhere at any time.
    assertEquals(null to true, found(junction(work.resolve("way"), own.parent)))
    assertEquals(own.toString() to false, found(junction(top.resolve("way"), own.parent)))
  }

  @Test
  fun `a worktree that is a junction is seen as a link`(@TempDir tmp: Path) {
    val repo = gitRepo(tmp.toRealPath().resolve("repo"))
    val lead = junction(tmp.toRealPath().resolve("lead"), repo)
    val made = MadeWorktree("t", "t", repo.toString(), lead.toString(), "main", CleanupCause.DELETED)
    assertEquals(WorktreeLook(true, true, false, null), lookAt(made, WorktreeManager(tmp.resolve("worktrees"))))
  }

  @Test
  fun `a thread whose folder is a junction is not deleted and not loaded`() = withTempHome { home ->
    val store = ThreadStore()
    val id = store.create("C:/repo", "replay", null, "First").id
    val folder = home.resolve("threads").resolve(id)
    val outside = home.resolve("outside")
    Files.move(folder, outside)
    junction(folder, outside)
    val failure = assertThrows(java.io.IOException::class.java) { store.delete(id) }
    assertTrue("is a link" in failure.message.orEmpty(), failure.message)
    assertEquals(listOf("thread.json"), Files.list(outside).use { all -> all.map { it.fileName.toString() }.toList() })
    assertNull(ThreadStore().get(id))
  }

  @Test
  fun `an agent claims no file and shows no picture behind a junction`() = withTempHome { home ->
    val repo = Files.createDirectories(home.toRealPath().resolve("repo"))
    Files.write(repo.resolve("layout.png"), byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10))
    val outside = outside(home)
    Files.copy(repo.resolve("layout.png"), outside.resolve("layout.png"))
    junction(repo.resolve("lead"), outside)
    fun claim(path: String) = workRequest(TOOL_CLAIM, Json.parseToJsonElement("""{"paths":["$path"]}""").jsonObject, repo) { it }
    assertNotNull(claim("layout.png"))
    assertNull(claim("lead/layout.png"))
    val store = ThreadStore()
    val id = store.create(repo.toString(), "worker", null, "Ask").id
    store.append(id, TranscriptItem.UserMessage("u1", "Pick layout"))
    store.update(id) { it.copy(state = ThreadState.WORKING, turnStartedAt = 10L) }
    fun ask(picture: String) = askQuestionsCall(store, id, Json.parseToJsonElement("""{"questions":[{"question":"Which?"}],"picture":"$picture"}""").jsonObject, { it }, 100L) { true }
    assertEquals(JsonPrimitive(true), ask("lead/layout.png")["isError"])
    assertFalse(ask("layout.png")["isError"] == JsonPrimitive(true))
  }
}
