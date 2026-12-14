package j3.git

import j3.changes.GitignoreWrite
import j3.worktrees.git
import j3.worktrees.gitRepo
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** Issue #46: Add to .gitignore writes one escaped line for the row and says whether Git ignores it now. */
class IgnoreLineTest {
  private val env = mapOf("GIT_CONFIG_GLOBAL" to "/dev/null", "GIT_CONFIG_NOSYSTEM" to "1")

  @AfterEach
  fun noSeam() {
    afterIgnoreRead = null
  }

  private fun write(root: Path, path: String, text: String = "x\n") {
    val file = root.resolve(path)
    Files.createDirectories(file.parent)
    Files.writeString(file, text)
  }

  /** Whether git ignores [path] in [repo], by its exit. */
  private fun ignored(repo: Path, path: String): Boolean {
    val builder = ProcessBuilder("git", "check-ignore", "-q", "--no-index", "--", path).directory(repo.toFile())
    builder.environment().putAll(env)
    return builder.start().waitFor() == 0
  }

  @Test
  fun `the line names the row from the top, with git's pattern letters escaped`() {
    assertEquals("/a.md", ignoreLine("a.md", folder = false))
    assertEquals("/docs/", ignoreLine("docs", folder = true))
    assertEquals("/docs/plan.md", ignoreLine("docs/plan.md", folder = false))
    assertEquals("/#a", ignoreLine("#a", folder = false))
    assertEquals("/!a", ignoreLine("!a", folder = false))
    assertEquals("/a\\*b", ignoreLine("a*b", folder = false))
    assertEquals("/a\\?b", ignoreLine("a?b", folder = false))
    assertEquals("/a\\[b]", ignoreLine("a[b]", folder = false))
    assertEquals("/a\\\\b", ignoreLine("a\\b", folder = false))
    assertEquals("/a\\ ", ignoreLine("a ", folder = false))
    assertEquals("/a\\ \\ ", ignoreLine("a  ", folder = false))
    assertNull(ignoreLine("a\nb", folder = false))
    // Without the slash a leading # or ! would be read as a comment or a negation: they are escaped.
    assertEquals("\\#a", escapeIgnore("#a"))
    assertEquals("\\!a", escapeIgnore("!a"))
    assertEquals("a#!", escapeIgnore("a#!"))
  }

  @Test
  fun `each line ignores that name and no other`(@TempDir dir: Path) {
    val repo = gitRepo(dir.toRealPath().resolve("repo"))
    val names = listOf("#a", "!a", "a*b", "a?b", "a[b]", "a\\b", "a ", "a  ", "plan.md")
    val others = listOf("aXb", "a b", "ab", "a", "plan.mdx", "b", "\\#a")
    for (name in names) {
      Files.writeString(repo.resolve(".gitignore"), ignoreLine(name, folder = false) + "\n")
      assertEquals(true, ignored(repo, name), name)
      for (other in others + names - name) assertEquals(false, ignored(repo, other), "$name ignores $other")
    }
    // And with the escape of a leading # or ! and no slash.
    for (name in listOf("#a", "!a")) {
      Files.writeString(repo.resolve(".gitignore"), escapeIgnore(name) + "\n")
      assertEquals(true, ignored(repo, name), name)
    }
  }

  @Test
  fun `the line is written, and the Files line says whether Git ignores the row now`(@TempDir dir: Path) {
    val repo = gitRepo(dir.toRealPath().resolve("repo"))
    write(repo, "docs/plan.md")
    write(repo, "docs/plan.mdx")
    assertEquals("Added /docs/plan.md to .gitignore.", addToIgnore(repo.toString(), "docs/plan.md", folder = false, env))
    assertEquals(true, ignored(repo, "docs/plan.md"))
    assertEquals(false, ignored(repo, "docs/plan.mdx"))
    // A folder.
    write(repo, "build/out.log")
    assertEquals("Added /build/ to .gitignore.", addToIgnore(repo.toString(), "build", folder = true, env))
    assertEquals(true, ignored(repo, "build/out.log"))
    assertEquals(listOf("/docs/plan.md", "/build/"), Files.readAllLines(repo.resolve(".gitignore")))
  }

  @Test
  fun `a later line that lets the row in is said`(@TempDir dir: Path) {
    val repo = gitRepo(dir.toRealPath().resolve("repo"))
    write(repo, "docs/plan.md")
    write(repo, ".gitignore", "!/docs/plan.md\n")
    // The new line goes at the end: then it wins. A line above it that lets it in is no later line.
    assertEquals("Added /docs/plan.md to .gitignore.", addToIgnore(repo.toString(), "docs/plan.md", folder = false, env))
    // A .gitignore further down is read after the top one: its `!` lets the row in again.
    write(repo, "docs/b.md")
    write(repo, "docs/.gitignore", "!b.md\n")
    assertEquals("Added /docs/b.md to .gitignore, but a later line lets it in.", addToIgnore(repo.toString(), "docs/b.md", folder = false, env))
    assertEquals("Added /docs/plan.md to .gitignore, but a later line lets it in.", ignoredLine("/docs/plan.md", GitignoreWrite.Added(1), 1))
    assertEquals("Added /docs/plan.md to .gitignore. j3 could not check that Git ignores it now.", ignoredLine("/docs/plan.md", GitignoreWrite.Added(1), null))
    assertEquals("Added /docs/plan.md to .gitignore. j3 could not check that Git ignores it now.", ignoredLine("/docs/plan.md", GitignoreWrite.Added(1), 128))
    assertEquals(j3.changes.gitignoreNote(GitignoreWrite.Link), ignoredLine("/docs/plan.md", GitignoreWrite.Link, null))
  }

  @Test
  fun `a gitignore that is a link is not written, and a tracked file is not hidden by a line`(@TempDir dir: Path) {
    val repo = gitRepo(dir.toRealPath().resolve("repo"))
    write(repo, "docs/plan.md")
    val elsewhere = dir.toRealPath().resolve("elsewhere")
    Files.writeString(elsewhere, "")
    Files.createSymbolicLink(repo.resolve(".gitignore"), elsewhere)
    assertEquals(".gitignore is a link, so j3 did not write it.", addToIgnore(repo.toString(), "docs/plan.md", folder = false, env))
    assertEquals("", Files.readString(elsewhere))
    Files.delete(repo.resolve(".gitignore"))
    git(repo, "add", "docs/plan.md")
    assertEquals("plan.md is in Git now, so it was not added to .gitignore.", addToIgnore(repo.toString(), "docs/plan.md", folder = false, env))
    assertEquals(false, Files.exists(repo.resolve(".gitignore")))
    // A folder with a tracked file in it: the same.
    assertEquals("docs is in Git now, so it was not added to .gitignore.", addToIgnore(repo.toString(), "docs", folder = true, env))
    assertEquals("A name with a line break cannot go into .gitignore.", addToIgnore(repo.toString(), "a\nb", folder = false, env))
  }

  @Test
  fun `Codex on issue 46 - a row that Git tracks by the time the line is written is said to be in Git`(@TempDir dir: Path) {
    val repo = gitRepo(dir.toRealPath().resolve("repo"))
    write(repo, "docs/plan.md")
    afterIgnoreRead = { git(repo, "add", "docs/plan.md") }
    assertEquals("Added /docs/plan.md to .gitignore, but plan.md is in Git now: the line does not hide it.", addToIgnore(repo.toString(), "docs/plan.md", folder = false, env))
  }

  @Test
  fun `Codex on issue 46 - check-ignore turns the literal setting off, also one that j3 inherited`() {
    assertEquals("0", checkIgnoreEnvironment(mapOf("GIT_LITERAL_PATHSPECS" to "1", "A" to "b"))["GIT_LITERAL_PATHSPECS"])
    assertEquals("b", checkIgnoreEnvironment(mapOf("A" to "b"))["A"])
  }
}
