package j3.projects

import j3.repos.ScanResult
import j3.setup.SetupGroup
import j3.withTempHome
import j3.worktrees.gitRepo
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

class FirstLookTest {
  private fun git(dir: Path, vararg args: String): String {
    val command = listOf("git", "-c", "user.name=t", "-c", "user.email=t@example.invalid", "-c", "commit.gpgsign=false", "-c", "protocol.file.allow=always") + args
    val builder = ProcessBuilder(command).directory(dir.toFile()).redirectErrorStream(true)
    builder.environment()["GIT_CONFIG_GLOBAL"] = "/dev/null"
    builder.environment()["GIT_CONFIG_NOSYSTEM"] = "1"
    val process = builder.start()
    val output = process.inputStream.bufferedReader().readText().trimEnd()
    check(process.waitFor() == 0) { "git ${args.joinToString(" ")} failed: $output" }
    return output
  }

  private fun look(folder: Path, sources: FirstLookSources = FirstLookSources(), limit: Int = FIRST_LOOK_FILE_LIMIT) =
    runBlocking { firstLook(folder, "claude", sources, limit).last() }

  @Test
  fun `the first value is all looking`() = withTempHome { home ->
    val first = runBlocking { firstLook(home, "claude").first() }
    assertEquals(FirstLook(), first)
  }

  @Test
  fun `a git folder, its repository, the changed files, the commands of its Makefile, its setup by count, worktrees ready`() = withTempHome { home ->
    val repo = gitRepo(home.toRealPath().resolve("app"))
    Files.writeString(repo.resolve("Makefile"), "dev:\n\techo dev\ntest:\n\techo test\n")
    Files.writeString(repo.resolve("README.md"), "changed\n")
    Files.writeString(repo.resolve("CLAUDE.md"), "secret-looking text that is never shown\n")
    Files.createDirectories(repo.resolve(".claude/skills/review"))
    Files.writeString(repo.resolve(".claude/skills/review/SKILL.md"), "---\nname: review\ndescription: d\n---\n")
    Files.writeString(repo.resolve(".mcp.json"), """{"mcpServers":{"db":{"command":"x","env":{"TOKEN":"sk-ant-abcdefghijklmnopqrstuvwxyz0123456789"}}}}""")
    val look = look(repo)
    assertEquals(Found.Value(listOf("app")), look.repos)
    assertEquals(Found.Value(emptyList<String>()), look.notReady)
    // README.md changed; Makefile, CLAUDE.md, .claude/… and .mcp.json are new.
    assertEquals(Found.Value(Changed(5, listOf("app"))), look.changed)
    assertEquals(Found.Value(Commands(j3Json = false, found = listOf("make dev", "make test"), sources = listOf("Makefile"))), look.commands)
    assertEquals(Found.Value(true), look.worktrees)
    // Counts by kind, and nothing of the user's own setup: only what the folder has.
    assertEquals(Found.Value(mapOf(SetupGroup.INSTRUCTIONS to 1, SetupGroup.SKILLS to 1, SetupGroup.MCP to 1)), look.setup)
    assertFalse(look.toString().contains("sk-ant"))
  }

  @Test
  fun `a git command of the look runs nothing the repository names`() = withTempHome { home ->
    val repo = gitRepo(home.toRealPath().resolve("app"))
    val ran = home.resolve("ran")
    git(repo, "config", "core.fsmonitor", "touch $ran")
    Files.writeString(repo.resolve("README.md"), "changed\n")
    assertEquals(Found.Value(Changed(1, listOf("app"))), look(repo).changed)
    assertFalse(Files.exists(ran))
  }

  @Test
  fun `a plain folder, no repository, no changes to count, worktrees need git, files counted with their kind`() = withTempHome { home ->
    val notes = home.toRealPath().resolve("notes")
    Files.createDirectories(notes.resolve("sub"))
    for (name in listOf("a.md", "b.md", "sub/c.md")) Files.writeString(notes.resolve(name), "x")
    Files.writeString(notes.resolve("d.txt"), "x")
    // Hidden folders and node_modules are passed over.
    Files.createDirectories(notes.resolve(".cache"))
    Files.writeString(notes.resolve(".cache/e.md"), "x")
    val look = look(notes)
    assertEquals(Found.Value(emptyList<String>()), look.repos)
    assertEquals(Found.Value(Changed(0, emptyList())), look.changed)
    assertEquals(Found.Value(false), look.worktrees)
    assertEquals(Found.Value(FileCount(4, capped = false, mostly = "Markdown")), look.files)
    assertEquals(Found.Value(emptyMap<SetupGroup, Int>()), look.setup)
  }

  @Test
  fun `a submodule that is not initialised is not ready, and is no repository of the count`() = withTempHome { home ->
    val real = home.toRealPath()
    val proto = gitRepo(real.resolve("sources/proto"))
    val later = gitRepo(real.resolve("sources/later"))
    val app = gitRepo(real.resolve("app"))
    git(app, "submodule", "add", "-q", "--", proto.toString(), "libs/proto")
    git(app, "submodule", "add", "-q", "--", later.toString(), "libs/later")
    git(app, "commit", "-q", "-m", "two submodules")
    git(app, "submodule", "deinit", "-q", "-f", "--", "libs/later")
    val look = look(app)
    assertEquals(Found.Value(listOf("app", "libs/proto")), look.repos)
    assertEquals(Found.Value(listOf("libs/later")), look.notReady)
  }

  @Test
  fun `a read that fails is not checked, never none`() = withTempHome { home ->
    val repo = gitRepo(home.toRealPath().resolve("app"))
    val scanFails = look(repo, FirstLookSources(scan = { throw java.io.IOException("no") }))
    assertEquals(Found.NotChecked, scanFails.repos)
    assertEquals(Found.NotChecked, scanFails.notReady)
    assertEquals(Found.NotChecked, scanFails.changed)
    assertEquals(Found.NotChecked, scanFails.worktrees)
    val gitFails = look(repo, FirstLookSources(changed = { _, _ -> null }))
    assertEquals(Found.NotChecked, gitFails.changed)
    val setupFails = look(repo, FirstLookSources(setup = { _, _ -> throw java.io.IOException("no") }))
    assertEquals(Found.NotChecked, setupFails.setup)
    val unreadable = look(repo, FirstLookSources(list = { throw java.nio.file.AccessDeniedException("x") }))
    assertEquals(FirstLook(Found.NotChecked, Found.NotChecked, Found.NotChecked, Found.NotChecked, Found.NotChecked, Found.NotChecked, Found.NotChecked), unreadable)
    // A scan that found nothing because it could read nothing is no "none" either: a folder that cannot be listed is not checked.
    assertTrue(look(home.resolve("missing")).repos == Found.NotChecked)
  }

  @Test
  fun `the file count stops at the limit`() = withTempHome { home ->
    val many = home.toRealPath().resolve("many")
    Files.createDirectories(many)
    repeat(8) { Files.writeString(many.resolve("f$it.kt"), "x") }
    assertEquals(Found.Value(FileCount(5, capped = true, mostly = "Kotlin")), look(many, limit = 5).files)
  }

  @Test
  fun `each part fills in after the one before, from all looking to all found`() = withTempHome { home ->
    val repo = gitRepo(home.toRealPath().resolve("app"))
    val all = runBlocking { firstLook(repo, "claude", FirstLookSources(scan = { ScanResult(emptyList(), 1, false) })).toList() }
    assertEquals(FirstLook(), all.first())
    assertTrue(all.last().let { it.repos is Found.Value && it.files is Found.Value && it.setup is Found.Value && it.commands is Found.Value })
  }

  @Test
  fun `git is asked for changes with the added folder as the one whose own git must not run`() = withTempHome { home ->
    val many = home.toRealPath().resolve("many")
    gitRepo(many.resolve("a"))
    gitRepo(many.resolve("b"))
    val asked = java.util.concurrent.CopyOnWriteArrayList<Pair<String, String>>()
    look(many, FirstLookSources(changed = { root, project -> asked += root to project; 0 }))
    assertEquals(listOf(many.resolve("a").toString(), many.resolve("b").toString()), asked.map { it.first }.sorted())
    assertTrue(asked.all { it.second == many.toString() }, asked.toString())
  }

  @Test
  fun `a folder inside that cannot be read makes the file count not checked`() = withTempHome { home ->
    val notes = home.toRealPath().resolve("notes")
    Files.createDirectories(notes.resolve("closed"))
    Files.writeString(notes.resolve("a.md"), "x")
    notes.resolve("closed").toFile().setReadable(false)
    try {
      assertEquals(Found.NotChecked, look(notes).files)
    }
    finally {
      notes.resolve("closed").toFile().setReadable(true)
    }
  }

  @Test
  fun `a setup file or a commands file that cannot be read is not checked, never none`() = withTempHome { home ->
    val repo = gitRepo(home.toRealPath().resolve("app"))
    Files.writeString(repo.resolve("CLAUDE.md"), "x")
    Files.writeString(repo.resolve("Makefile"), "dev:\n\techo\n")
    repo.resolve("CLAUDE.md").toFile().setReadable(false)
    repo.resolve("Makefile").toFile().setReadable(false)
    try {
      val look = look(repo)
      assertEquals(Found.NotChecked, look.setup)
      assertEquals(Found.NotChecked, look.commands)
    }
    finally {
      repo.resolve("CLAUDE.md").toFile().setReadable(true)
      repo.resolve("Makefile").toFile().setReadable(true)
    }
  }

  @Test
  fun `the file count stops after its limit of folders`() = withTempHome { home ->
    val deep = home.toRealPath().resolve("deep")
    repeat(5) { Files.createDirectories(deep.resolve("d$it")); Files.writeString(deep.resolve("d$it/f.kt"), "x") }
    val count = countFiles(deep, maxFolders = 3, home = home.resolve("other").toString())
    assertTrue(count.capped)
    assertTrue(count.count < 5, count.toString())
  }

  @Test
  fun `the file count passes over Library and the guarded folders of a home folder`() = withTempHome { j3Home ->
    // A temporary folder stands in for the home folder.
    val home = j3Home.toRealPath().resolve("me")
    for (folder in listOf("Library/Caches", "Documents", "Desktop", "Music", "work")) {
      Files.createDirectories(home.resolve(folder))
      Files.writeString(home.resolve(folder).resolve("f.md"), "x")
    }
    assertEquals(FileCount(1, capped = false, mostly = "Markdown"), countFiles(home, home = home.toString()))
  }

  @Test
  fun `a home folder gets no file count, and is not walked`() = withTempHome { j3Home ->
    val home = j3Home.toRealPath().resolve("me")
    Files.createDirectories(home)
    Files.writeString(home.resolve("notes.md"), "x")
    val sources = FirstLookSources(files = { _, _ -> throw AssertionError("walked") }, scan = { ScanResult(emptyList(), 1, false) })
    val look = runBlocking { firstLook(home, "claude", sources, home = home.toString()).last() }
    assertEquals(Found.Value(FileCount(0, capped = false, mostly = null, broad = true)), look.files)
  }
}
