package j3.permissions

import j3.agents.PermissionChoice
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PermissionPolicyTest {
  private val allow = PermissionChoice("allow", "Allow", allows = true, once = true)
  private val always = PermissionChoice("always", "Always allow", allows = true, once = false)
  private val reject = PermissionChoice("reject", "Reject", allows = false, once = true)
  private fun edit(vararg paths: String) = PermissionRequest("edit", paths.toList(), listOf(always, allow, reject))
  private val command = PermissionRequest("execute", emptyList(), listOf(always, allow, reject))
  private val ask = PermissionDecision.Ask
  private val approve = PermissionDecision.Answer("allow")

  @Test
  fun `supervised asks for everything`() {
    assertEquals(ask, decide(PermissionMode.SUPERVISED, edit("/repo/a.txt"), "/repo"))
    assertEquals(ask, decide(PermissionMode.SUPERVISED, command, "/repo"))
  }

  @Test
  fun `auto accept edits approves an edit inside the folder with the one-time choice`() {
    assertEquals(approve, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit("/repo/a.txt"), "/repo"))
    assertEquals(approve, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit("/repo/sub/deep/a.txt"), "/repo/"))
  }

  @Test
  fun `deleting and moving files count as edits`() {
    assertEquals(approve, decide(PermissionMode.AUTO_ACCEPT_EDITS, PermissionRequest("delete", listOf("/repo/a.txt"), listOf(allow, reject)), "/repo"))
    assertEquals(approve, decide(PermissionMode.AUTO_ACCEPT_EDITS, PermissionRequest("move", listOf("/repo/a.txt", "/repo/b.txt"), listOf(allow, reject)), "/repo"))
  }

  @Test
  fun `auto accept edits asks for commands and other kinds`() {
    assertEquals(ask, decide(PermissionMode.AUTO_ACCEPT_EDITS, command, "/repo"))
    assertEquals(ask, decide(PermissionMode.AUTO_ACCEPT_EDITS, PermissionRequest("fetch", emptyList(), listOf(allow, reject)), "/repo"))
    assertEquals(ask, decide(PermissionMode.AUTO_ACCEPT_EDITS, PermissionRequest("other", listOf("/repo/a.txt"), listOf(allow, reject)), "/repo"))
  }

  @Test
  fun `auto accept edits asks for an edit outside the folder`() {
    assertEquals(ask, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit("/elsewhere/a.txt"), "/repo"))
  }

  @Test
  fun `auto accept edits asks when one of several paths is outside`() {
    assertEquals(ask, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit("/repo/a.txt", "/tmp/b.txt"), "/repo"))
  }

  @Test
  fun `an edit that names no file is treated as outside`() {
    assertEquals(ask, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit(), "/repo"))
  }

  @Test
  fun `a sibling folder with the same prefix is outside`() {
    assertEquals(ask, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit("/repo-other/x"), "/repo"))
  }

  @Test
  fun `the folder itself is not a file inside it`() {
    assertEquals(ask, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit("/repo"), "/repo"))
  }

  @Test
  fun `a path with dot dot segments is never approved by itself`() {
    assertEquals(ask, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit("/repo/sub/../../etc/x"), "/repo"))
    // Even one that seems to stay inside: where ".." leads depends on links only the file system knows about.
    assertEquals(ask, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit("/repo/sub/../a.txt"), "/repo"))
  }

  @Test
  fun `dot dot after a link out of the folder does not pass as inside`(@org.junit.jupiter.api.io.TempDir dir: java.nio.file.Path) {
    val repo = java.nio.file.Files.createDirectories(dir.resolve("repo"))
    val outside = java.nio.file.Files.createDirectories(dir.resolve("outside/deep"))
    java.nio.file.Files.createSymbolicLink(repo.resolve("link"), outside)
    // Written out it looks like repo/payload; on disk it is outside/payload.
    assertEquals(ask, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit("$repo/link/../payload"), repo.toString()))
  }

  @Test
  fun `a link inside the folder that points at a file not yet there is not inside`(@org.junit.jupiter.api.io.TempDir dir: java.nio.file.Path) {
    val repo = java.nio.file.Files.createDirectories(dir.resolve("repo"))
    java.nio.file.Files.createDirectories(dir.resolve("outside"))
    // Writing "through" this link creates outside/new-file.
    java.nio.file.Files.createSymbolicLink(repo.resolve("link"), dir.resolve("outside/new-file"))
    assertEquals(ask, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit("$repo/link"), repo.toString()))
    java.nio.file.Files.createSymbolicLink(repo.resolve("dirlink"), dir.resolve("outside/new-dir"))
    assertEquals(ask, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit("$repo/dirlink/a.txt"), repo.toString()))
  }

  @Test
  fun `a path that is not absolute is not trusted`() {
    assertEquals(ask, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit("src/a.txt"), "/repo"))
    assertEquals(ask, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit("~/.ssh/authorized_keys"), "/repo"))
    assertEquals(ask, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit("file:///etc/passwd"), "/repo"))
    assertEquals(ask, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit("C:\\Windows\\x"), "/repo"))
    assertEquals(ask, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit(""), "/repo"))
  }

  @Test
  fun `a path that cannot be parsed asks instead of failing`() {
    assertEquals(ask, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit("/repo/a\u0000b"), "/repo"))
  }

  @Test
  fun `a project folder that is the whole disk or unknown covers nothing`() {
    assertEquals(ask, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit("/etc/hosts"), "/"))
    assertEquals(ask, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit("/etc/hosts"), ""))
    assertEquals(ask, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit("/etc/hosts"), "relative/folder"))
  }

  @Test
  fun `a link inside the folder that points outside is outside`() {
    val base = java.nio.file.Files.createTempDirectory("j3-policy").toRealPath()
    try {
      val repo = java.nio.file.Files.createDirectories(base.resolve("repo"))
      val elsewhere = java.nio.file.Files.createDirectories(base.resolve("elsewhere"))
      java.nio.file.Files.createSymbolicLink(repo.resolve("link"), elsewhere)
      java.nio.file.Files.createDirectories(repo.resolve("src"))
      assertEquals(ask, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit("$repo/link/secrets.txt"), repo.toString()))
      assertEquals(ask, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit("$repo/link/new/deeper.txt"), repo.toString()))
      assertEquals(approve, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit("$repo/src/new-file.txt"), repo.toString()))
      assertEquals(approve, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit("$repo/not/yet/there.txt"), repo.toString()))
    }
    finally {
      base.toFile().deleteRecursively()
    }
  }

  @Test
  fun `a folder reached through a link still counts as itself`() {
    val base = java.nio.file.Files.createTempDirectory("j3-policy").toRealPath()
    try {
      val repo = java.nio.file.Files.createDirectories(base.resolve("repo"))
      val alias = java.nio.file.Files.createSymbolicLink(base.resolve("alias"), repo)
      assertEquals(approve, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit("$repo/a.txt"), alias.toString()))
      assertEquals(approve, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit("$alias/a.txt"), repo.toString()))
    }
    finally {
      base.toFile().deleteRecursively()
    }
  }

  @Test
  fun `full access approves edits anywhere and commands`() {
    assertEquals(approve, decide(PermissionMode.FULL_ACCESS, edit("/elsewhere/a.txt"), "/repo"))
    assertEquals(approve, decide(PermissionMode.FULL_ACCESS, command, "/repo"))
    assertEquals(approve, decide(PermissionMode.FULL_ACCESS, edit(), "/repo"))
  }

  @Test
  fun `full access asks when there is no allowing choice`() {
    assertEquals(ask, decide(PermissionMode.FULL_ACCESS, PermissionRequest("execute", emptyList(), listOf(reject)), "/repo"))
  }

  @Test
  fun `only an always-allow choice is not used to approve`() {
    assertEquals(ask, decide(PermissionMode.FULL_ACCESS, PermissionRequest("execute", emptyList(), listOf(always, reject)), "/repo"))
    assertEquals(ask, decide(PermissionMode.AUTO_ACCEPT_EDITS, PermissionRequest("edit", listOf("/repo/a.txt"), listOf(always, reject)), "/repo"))
  }

  @Test
  fun `auto leaves the decision to the user when the agent asks anyway`() {
    assertEquals(ask, decide(PermissionMode.AUTO, edit("/repo/a.txt"), "/repo"))
    assertEquals(ask, decide(PermissionMode.AUTO, command, "/repo"))
  }

  @Test
  fun `modes have the labels the user sees`() {
    assertEquals(listOf("Plan", "Supervised", "Auto-accept edits", "Auto", "Full access"), PermissionMode.entries.map { it.label })
  }

  @Test
  fun `a plan review asks in every mode, full access and auto included`() {
    val review = PermissionRequest("switch_mode", emptyList(), listOf(always, allow, reject))
    assertEquals(5, PermissionMode.entries.size)
    for (mode in PermissionMode.entries) assertEquals(ask, decide(mode, review, "/repo"), "$mode")
    // Also when it names a file inside the folder, as an edit would.
    for (mode in PermissionMode.entries) assertEquals(ask, decide(mode, PermissionRequest("switch_mode", listOf("/repo/plan.md"), listOf(allow, reject)), "/repo"), "$mode")
  }

  @Test
  fun `plan asks for everything`() {
    assertEquals(ask, decide(PermissionMode.PLAN, edit("/repo/a.txt"), "/repo"))
    assertEquals(ask, decide(PermissionMode.PLAN, command, "/repo"))
  }

  @Test
  fun `a plan review is one however its kind is spelled`() {
    for (kind in listOf("SWITCH_MODE", "Switch_Mode")) {
      for (mode in PermissionMode.entries) assertEquals(ask, decide(mode, PermissionRequest(kind, emptyList(), listOf(allow, reject)), "/repo"), "$kind in $mode")
    }
  }

  @Test
  fun `the notes of the thread are written as its folder is, and nothing beside them`(@org.junit.jupiter.api.io.TempDir tmp: java.nio.file.Path) {
    val home = java.nio.file.Files.createDirectories(tmp.toRealPath().resolve("home/threads/t"))
    val notes = home.resolve("notes.md").toString()
    java.nio.file.Files.writeString(home.resolve("notes.md"), "## Decisions\n")
    val repo = java.nio.file.Files.createDirectories(tmp.toRealPath().resolve("repo")).toString()
    assertEquals(approve, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit(notes), repo, listOf(notes)))
    assertEquals(approve, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit("$repo/a.txt", notes), repo, listOf(notes)))
    // Not without being named, not the file beside it, not its folder, not by a way up, and not in a mode that asks.
    assertEquals(ask, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit(notes), repo))
    assertEquals(ask, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit("$home/thread.json"), repo, listOf(notes)))
    assertEquals(ask, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit(home.toString()), repo, listOf(notes)))
    assertEquals(ask, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit("$home/x/../notes.md"), repo, listOf(notes)))
    assertEquals(ask, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit("notes.md"), repo, listOf(notes)))
    assertEquals(ask, decide(PermissionMode.SUPERVISED, edit(notes), repo, listOf(notes)))
    assertEquals(ask, decide(PermissionMode.PLAN, edit(notes), repo, listOf(notes)))
    // A link that leads to the notes is the notes; a link at the notes' name that leads elsewhere is not followed out.
    java.nio.file.Files.createSymbolicLink(tmp.toRealPath().resolve("repo/n.md"), home.resolve("notes.md"))
    assertEquals(approve, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit("$repo/n.md"), repo, listOf(notes)))
  }

  // --- Codex on the notes ----------------------------------------------------------------------------------------

  @Test
  fun `notes that are a link, or lie in a folder that is one, are nobody's to write without the user`(@org.junit.jupiter.api.io.TempDir tmp: java.nio.file.Path) {
    val root = tmp.toRealPath()
    val home = java.nio.file.Files.createDirectories(root.resolve("home/threads/a"))
    val other = java.nio.file.Files.createDirectories(root.resolve("home/threads/b"))
    val settings = java.nio.file.Files.writeString(root.resolve("home/settings.json"), "{}")
    java.nio.file.Files.writeString(other.resolve("notes.md"), "theirs")
    val repo = java.nio.file.Files.createDirectories(root.resolve("repo")).toString()
    val notes = home.resolve("notes.md").toString()
    // The notes were replaced by a link to another file of j3's home: neither name of that file is approved.
    java.nio.file.Files.createSymbolicLink(home.resolve("notes.md"), settings)
    assertEquals(ask, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit(notes), repo, listOf(notes)))
    assertEquals(ask, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit(settings.toString()), repo, listOf(notes)))
    // The folder of the thread was replaced by a link to another thread's: its notes are not this thread's.
    java.nio.file.Files.delete(home.resolve("notes.md"))
    java.nio.file.Files.delete(home)
    java.nio.file.Files.createSymbolicLink(home, other)
    assertEquals(ask, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit(notes), repo, listOf(notes)))
    assertEquals(ask, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit(other.resolve("notes.md").toString()), repo, listOf(notes)))
  }

  // --- Task Z.3 ----------------------------------------------------------------------------------------------------

  @Test
  fun `notes that have a second name, or are no plain file, are not written without the user`(@org.junit.jupiter.api.io.TempDir tmp: java.nio.file.Path) {
    val root = tmp.toRealPath()
    val home = java.nio.file.Files.createDirectories(root.resolve("home/threads/a"))
    val other = java.nio.file.Files.createDirectories(root.resolve("home/threads/b"))
    val repo = java.nio.file.Files.createDirectories(root.resolve("repo")).toString()
    val notes = home.resolve("notes.md").toString()
    // The notes of this thread are a second name of another thread's notes: one file, two names.
    java.nio.file.Files.writeString(other.resolve("notes.md"), "theirs")
    java.nio.file.Files.createLink(home.resolve("notes.md"), other.resolve("notes.md"))
    assertEquals(ask, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit(notes), repo, listOf(notes)))
    assertEquals(ask, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit(other.resolve("notes.md").toString()), repo, listOf(notes)))
    // The second name is gone: the file has one name, and is the thread's own again.
    java.nio.file.Files.delete(other.resolve("notes.md"))
    assertEquals(approve, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit(notes), repo, listOf(notes)))
    // A folder at the name of the notes is no notes.
    java.nio.file.Files.delete(home.resolve("notes.md"))
    java.nio.file.Files.createDirectory(home.resolve("notes.md"))
    assertEquals(ask, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit(notes), repo, listOf(notes)))
    // Notes that are not there yet are the thread's to make.
    java.nio.file.Files.delete(home.resolve("notes.md"))
    assertEquals(approve, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit(notes), repo, listOf(notes)))
  }

  @Test
  fun `an edit inside the git folder is asked in auto accept edits`() {
    for (path in listOf("/repo/.git/hooks/pre-commit", "/repo/.git/config", "/repo/sub/.git/config", "/repo/.GIT/config", "/repo/.Git", "/repo/.git")) {
      assertEquals(ask, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit(path), "/repo"), path)
    }
    assertEquals(ask, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit("/repo/a.kt", "/repo/.git/config"), "/repo"))
    assertEquals(approve, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit("/repo/.gitignore"), "/repo"))
    assertEquals(approve, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit("/repo/src/a.kt"), "/repo"))
  }

  @Test
  fun `a link that leads into the git folder is asked, and so is a note file inside it`(@org.junit.jupiter.api.io.TempDir tmp: java.nio.file.Path) {
    val repo = tmp.toRealPath().resolve("repo")
    java.nio.file.Files.createDirectories(repo.resolve(".git/hooks"))
    java.nio.file.Files.createSymbolicLink(repo.resolve("hooks"), repo.resolve(".git/hooks"))
    assertEquals(ask, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit("$repo/hooks/pre-commit"), repo.toString()))
    val notes = "$repo/.git/notes.md"
    assertEquals(ask, decide(PermissionMode.AUTO_ACCEPT_EDITS, edit(notes), repo.toString(), listOf(notes)))
  }
}
