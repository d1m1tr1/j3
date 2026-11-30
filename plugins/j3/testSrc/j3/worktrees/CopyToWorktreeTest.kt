package j3.worktrees

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions

/** The files of a project that git ignores, copied into a new worktree. */
class CopyToWorktreeTest {
  @TempDir lateinit var temp: Path
  private val project: Path get() = Files.createDirectories(temp.resolve("code").resolve("my app"))
  private val worktree: Path get() = Files.createDirectories(temp.resolve("trees").resolve("ünï"))
  private fun write(path: Path, text: String): Path = Files.writeString(Files.createDirectories(path.parent).resolve(path.fileName), text)

  @Test
  fun `a path of the list is names from the top of the project, and nothing else`() {
    assertEquals(listOf(".claude", "settings.local.json"), copyNames(" .claude/settings.local.json "))
    assertEquals(listOf(".env.local"), copyNames(".env.local"))
    for (bad in listOf("", " ", "/etc/hosts", "~/.ssh/id", "../x", "a/../b", "a/./b", "a//b", "a/", "a\\b", "a\nb", "a\u0000b", ".git/config", ".GIT/hooks/x", ".")) {
      assertNull(copyNames(bad), bad)
    }
    // A name that only begins like the store of the repository is a file like any other.
    assertEquals(listOf(".gitignore.local"), copyNames(".gitignore.local"))
  }

  @Test
  fun `files are copied to the same places with their permissions, a missing one is skipped, and one the worktree has is never written over`() {
    write(project.resolve(".claude/settings.local.json"), "{\"a\":1}")
    val env = write(project.resolve(".env"), "KEY=value")
    Files.setPosixFilePermissions(env, PosixFilePermissions.fromString("rw-------"))
    write(project.resolve("CLAUDE.local.md"), "of the project")
    write(worktree.resolve("CLAUDE.local.md"), "of the worktree")
    val result = copyToWorktree(project, worktree, listOf(".claude/settings.local.json", ".env", "CLAUDE.local.md", "not-there.txt", ".env"))
    assertEquals(CopyResult(copied = listOf(".claude/settings.local.json", ".env"), had = listOf("CLAUDE.local.md"), missing = listOf("not-there.txt")), result)
    assertEquals("{\"a\":1}", Files.readString(worktree.resolve(".claude/settings.local.json")))
    assertEquals("KEY=value", Files.readString(worktree.resolve(".env")))
    assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(worktree.resolve(".env"))))
    assertEquals("of the worktree", Files.readString(worktree.resolve("CLAUDE.local.md")))
    assertEquals("Copied 2 files into the worktree", copiedNotice(result))
    assertNull(refusedNotice(result))
    // A second time nothing is copied: the worktree has them.
    assertEquals(CopyResult(had = listOf(".claude/settings.local.json", ".env", "CLAUDE.local.md"), missing = listOf("not-there.txt")),
                 copyToWorktree(project, worktree, listOf(".claude/settings.local.json", ".env", "CLAUDE.local.md", "not-there.txt")))
    assertEquals("Copied 1 file into the worktree", copiedNotice(CopyResult(copied = listOf("a"))))
    assertNull(copiedNotice(CopyResult()))
  }

  @Test
  fun `a link is never followed - not the file, not a folder on the way, not in the worktree - and nothing outside either folder is read or written`() {
    val outside = write(temp.resolve("outside").resolve("secret.txt"), "outside")
    Files.createSymbolicLink(project.resolve("link.txt"), outside)
    Files.createSymbolicLink(project.resolve("linked"), outside.parent)
    // A link to a file of the project itself is a link all the same.
    write(project.resolve("real.txt"), "real")
    Files.createSymbolicLink(project.resolve("inside-link.txt"), project.resolve("real.txt"))
    write(project.resolve("cfg/a.json"), "a")
    write(project.resolve("deep/b.json"), "b")
    write(project.resolve("c.json"), "c")
    // In the worktree: a folder that is a link out of it, and a file that is a link, whole and broken.
    val elsewhere = Files.createDirectories(temp.resolve("elsewhere"))
    Files.createSymbolicLink(worktree.resolve("cfg"), elsewhere)
    Files.createSymbolicLink(worktree.resolve("c.json"), elsewhere.resolve("not-there"))
    val result = copyToWorktree(project, worktree, listOf("link.txt", "linked/secret.txt", "inside-link.txt", "cfg/a.json", "deep/b.json", "c.json", "../outside/secret.txt", outside.toString(), "cfg"))
    assertEquals(listOf("deep/b.json"), result.copied)
    assertEquals(listOf("c.json"), result.had)
    assertEquals(
      listOf("link.txt" to THROUGH_A_LINK, "linked/secret.txt" to THROUGH_A_LINK, "inside-link.txt" to THROUGH_A_LINK, "cfg/a.json" to THROUGH_A_LINK,
             "../outside/secret.txt" to NOT_A_PATH, outside.toString() to NOT_A_PATH, "cfg" to NOT_A_FILE),
      result.refused,
    )
    assertTrue(Files.list(elsewhere).use { it.count() } == 0L, "nothing was written through the link")
    assertFalse(Files.exists(elsewhere.resolve("not-there")))
    assertTrue(Files.isSymbolicLink(worktree.resolve("c.json")))
    assertEquals("2 files were not copied into the worktree: a (${THROUGH_A_LINK}); b (${NOT_A_FILE})", refusedNotice(CopyResult(refused = listOf("a" to THROUGH_A_LINK, "b" to NOT_A_FILE))))
  }

  @Test
  fun `a file over the cap is not copied and leaves nothing behind, also one that grows after it was looked at`() {
    write(project.resolve("big.bin"), "x".repeat(2_000))
    write(project.resolve("at.bin"), "x".repeat(1_000))
    val grows = write(project.resolve("grows.bin"), "x".repeat(10))
    val result = copyToWorktree(project, worktree, listOf("big.bin", "at.bin", "grows.bin"), maxBytes = 1_000) { path ->
      if (path == "grows.bin") Files.writeString(grows, "y".repeat(5_000))
    }
    assertEquals(listOf("at.bin"), result.copied)
    assertEquals(listOf("big.bin" to TOO_LARGE_TO_COPY, "grows.bin" to TOO_LARGE_TO_COPY), result.refused)
    assertFalse(Files.exists(worktree.resolve("big.bin"), LinkOption.NOFOLLOW_LINKS) || Files.exists(worktree.resolve("grows.bin"), LinkOption.NOFOLLOW_LINKS))
  }

  @Test
  fun `a file that is another one by the time it is opened is not copied - a link put in its place is not followed`() {
    val outside = write(temp.resolve("outside").resolve("secret.txt"), "outside")
    val swapped = write(project.resolve("swapped.txt"), "mine")
    val replaced = write(project.resolve("replaced.txt"), "first")
    // Made before the first is taken away: the disk gives it a name of its own.
    val other = write(project.resolve("other.txt"), "second")
    val result = copyToWorktree(project, worktree, listOf("swapped.txt", "replaced.txt")) { path ->
      if (path == "swapped.txt") {
        Files.delete(swapped)
        Files.createSymbolicLink(swapped, outside)
      }
      else {
        Files.delete(replaced)
        // Another file under the same name: it is not the one that was looked at.
        Files.move(other, replaced)
      }
    }
    assertTrue(result.copied.isEmpty(), "$result")
    assertEquals(listOf("swapped.txt", "replaced.txt"), result.refused.map { it.first })
    assertFalse(Files.exists(worktree.resolve("swapped.txt"), LinkOption.NOFOLLOW_LINKS) || Files.exists(worktree.resolve("replaced.txt"), LinkOption.NOFOLLOW_LINKS))
  }

  @Test
  fun `a folder is not copied, the two folders must be two, and a list is looked at up to its limit`() {
    write(project.resolve("dir/a.txt"), "a")
    write(project.resolve("a.txt"), "a")
    assertEquals(listOf("dir" to NOT_A_FILE), copyToWorktree(project, worktree, listOf("dir")).refused)
    assertEquals(listOf("a.txt" to NOT_COPIED), copyToWorktree(project, project, listOf("a.txt")).refused)
    assertEquals(listOf("a.txt" to NOT_COPIED), copyToWorktree(project, temp.resolve("no-such-folder"), listOf("a.txt")).refused)
    val many = (1..COPY_MAX_PATHS + 2).map { "f$it.txt" }
    val result = copyToWorktree(project, worktree, many)
    assertEquals(COPY_MAX_PATHS to 2, result.missing.size to result.refused.count { it.second == TOO_MANY_PATHS })
  }
}
