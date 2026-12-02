package j3.ui.right

import j3.sessions.OneOffAnswer
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files

class GenerateTest {
  private val change = ChangeRead.Read(ChangeText(" a.kt | 2 +-", "diff --git a/a.kt b/a.kt\n-x\n+y\n", listOf("new.txt"), listOf("fix: earlier")))

  @Test
  fun `the answer goes into a box that is as it was at the press, and is offered beside one the user typed in`() = runBlocking {
    var asked = ""
    val put = generateMessage({ change }, { asked = it; OneOffAnswer.Said("```\nfix: keep the name\n\nwhy\n```") }, "", { "" })
    assertEquals(GenerateOutcome.Put("fix: keep the name\n\nwhy"), put)
    assertTrue(asked.contains("[j3: the change]") && asked.contains("new.txt") && asked.contains("fix: earlier"), asked)
    assertEquals(GenerateOutcome.Offer("fix: a"), generateMessage({ change }, { OneOffAnswer.Said("fix: a") }, "", { "fix paste" }))
    // Text in the box at the press counts as typed.
    assertEquals(GenerateOutcome.Offer("fix: a"), generateMessage({ change }, { OneOffAnswer.Said("fix: a") }, "wip", { "wip" }))
  }

  @Test
  fun `a change that cannot be read, an agent that fails, and an answer of nothing are each one reason, and the agent is not asked without a change`() = runBlocking {
    var calls = 0
    assertEquals(GenerateOutcome.Failed("fatal: bad revision 'HEAD'"), generateMessage({ ChangeRead.Failed("fatal: bad revision 'HEAD'") }, { calls++; OneOffAnswer.Said("x") }, "", { "" }))
    assertEquals(0, calls)
    assertEquals(GenerateOutcome.Failed("the agent did not answer in 60 s"), generateMessage({ change }, { OneOffAnswer.Failed(j3.sessions.noAnswerIn(60_000)) }, "", { "" }))
    assertEquals(GenerateOutcome.Failed(j3.git.GENERATE_EMPTY), generateMessage({ change }, { OneOffAnswer.Said("\n\n\n") }, "", { "" }))
  }

  @Test
  fun `the line while it runs`() {
    assertEquals("Claude is describing 2 files · up to 60 s", generatingNote("Claude", 2))
    assertEquals("Codex is describing 1 file · up to 60 s", generatingNote("Codex", 1))
  }

  @Test
  fun `the change is read with git's reading commands, untracked files by name`() = j3.withTempHome { home ->
    val repo = home.resolve("repo")
    j3.worktrees.gitRepo(repo)
    Files.writeString(repo.resolve("README.md"), "changed\n")
    Files.writeString(repo.resolve("new.txt"), "new\n")
    val read = readChange(repo.toString(), j3.git.CommitSelection(listOf("README.md"), listOf("new.txt"), null))
    read as ChangeRead.Read
    assertTrue(read.text.stat.contains("README.md"), read.text.stat)
    assertTrue(read.text.diff.contains("+changed"), read.text.diff)
    assertEquals(listOf("new.txt"), read.text.untracked)
    assertEquals(1, read.text.subjects.size)
  }
}
