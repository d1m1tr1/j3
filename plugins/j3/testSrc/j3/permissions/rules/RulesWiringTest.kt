package j3.permissions.rules

import j3.withTempHome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files

class RulesWiringTest {
  @Test
  fun `the project's own j3_json is read, none gives no rules, a link, a folder, a big file and no UTF-8 ask everything`() = withTempHome { home ->
    val project = Files.createDirectories(home.resolve("p"))
    assertEquals(ProjectRules(emptyList(), emptyList(), null), readProjectRules(project.toString()))
    Files.writeString(project.resolve("j3.json"), """{"never": ["git stash*"], "ask": ["git push*"]}""")
    assertEquals(ProjectRules(listOf("git stash*"), listOf("git push*"), null), readProjectRules(project.toString()))
    val everything = ProjectRules(emptyList(), listOf("*"), J3_JSON_UNREADABLE)
    Files.delete(project.resolve("j3.json"))
    Files.createSymbolicLink(project.resolve("j3.json"), Files.writeString(home.resolve("other.json"), "{}"))
    assertEquals(everything, readProjectRules(project.toString()))
    Files.delete(project.resolve("j3.json"))
    Files.createDirectories(project.resolve("j3.json"))
    assertEquals(everything, readProjectRules(project.toString()))
    Files.delete(project.resolve("j3.json"))
    Files.writeString(project.resolve("j3.json"), "{\"x\": \"" + "a".repeat(1_000_001) + "\"}")
    assertEquals(everything, readProjectRules(project.toString()))
    Files.write(project.resolve("j3.json"), byteArrayOf('{'.code.toByte(), 0xC3.toByte(), '}'.code.toByte()))
    assertEquals(everything, readProjectRules(project.toString()))
  }

  @Test
  fun `the mode judges the thread's folder, and j3_json of the project or of the worktree is always asked`() = withTempHome { home ->
    val project = Files.createDirectories(home.toRealPath().resolve("p"))
    val worktree = Files.createDirectories(home.toRealPath().resolve("w"))
    val allow = j3.agents.PermissionChoice("allow", "Allow", allows = true, once = true)
    fun edit(path: String) = j3.permissions.PermissionRequest("edit", listOf(path), listOf(allow))
    val mode = j3.permissions.PermissionMode.AUTO_ACCEPT_EDITS
    assertEquals(RuleDecision.Answer("allow"), decideWithRules(mode, edit(worktree.resolve("a.kt").toString()), project.toString(), workDir = worktree.toString()))
    assertEquals(RuleDecision.Ask, decideWithRules(mode, edit(project.resolve("a.kt").toString()), project.toString(), workDir = worktree.toString()))
    assertEquals(RuleDecision.Ask, decideWithRules(mode, edit(worktree.resolve("j3.json").toString()), project.toString(), workDir = worktree.toString()))
    // The thread's own notes, outside its folder, as the mode has them.
    val notes = Files.writeString(home.toRealPath().resolve("notes.md"), "")
    assertEquals(RuleDecision.Answer("allow"), decideWithRules(mode, edit(notes.toString()), project.toString(), alsoFiles = listOf(notes.toString()), workDir = worktree.toString()))
  }

  @Test
  fun `ordinals`() {
    assertEquals(listOf("1st", "2nd", "3rd", "4th", "11th", "12th", "13th", "21st", "22nd", "111th"), listOf(1, 2, 3, 4, 11, 12, 13, 21, 22, 111).map { ordinal(it) })
  }

  @Test
  fun `the work-log note of a rule`() {
    assertEquals("refused by a rule", ruleNote(RuleMark(RuleKind.NEVER, "git stash*", 1)))
    assertEquals("refused by a rule · 3rd time in this thread", ruleNote(RuleMark(RuleKind.NEVER, "git stash*", 3)))
    assertEquals("allowed by your rule gradlew test*", ruleNote(RuleMark(RuleKind.ALLOW, "gradlew test*")))
    assertEquals(null, ruleNote(RuleMark(RuleKind.ASK, "git push*")))
  }

  @Test
  fun `the card's line for a rule that asks`() {
    assertEquals("Asked because of this project's rule `git push*` (j3.json), whatever the mode.", askedByRule(RuleMark(RuleKind.ASK, "git push*")))
    assertEquals("Asked whatever the mode: the command names j3.json, or j3 cannot follow it against this project's rules (j3.json).", askedByRule(RuleMark(RuleKind.ASK, "")))
    assertEquals(null, askedByRule(RuleMark(RuleKind.ALLOW, "ls*")))
  }

  @Test
  fun `the line under the message the rules went with`() {
    assertEquals("This project's rules were sent with it · 1 never, 1 always asked", rulesSentLine(SentRules(listOf("a*"), listOf("b*"))))
    assertEquals("This project's rules were sent with it · 2 never", rulesSentLine(SentRules(listOf("a*", "c*"), emptyList())))
  }

  @Test
  fun `the button that keeps a rule`() {
    assertEquals("Always for gradlew test" to "Approve, and stop asking for gradlew test in this project", alwaysButton(AlwaysRule("gradlew test*", "gradlew test")))
  }

  @Test
  fun `the command of a request`() {
    assertEquals("ls", requestCommand("ls", null))
    assertEquals("ls", requestCommand(null, "ls"))
    assertEquals("ls", requestCommand("ls", "ls"))
    assertEquals("", requestCommand("ls", "rm -rf x"))
    assertEquals(null, requestCommand(null, null))
  }

  @Test
  fun `a pattern of the shell that can match j3 json names the rules file`() {
    for (command in listOf("rm j3.j*", "rm j3.*", "mv j?.json /tmp/x", ": > j3.jso[n]", "rm *.json", "rm j3*", "rm config/j3.*", "rm src/*.json", "rm ./*", "rm /abs/x/*", "rm ../p/*", "rm ~/p/*", "rm \$PWD/*", "rm *")) assertTrue(namesRulesFile(command), command)
    for (command in listOf("rm j4.*", "ls src/*.kt", "cat notes.json", "echo [j3x", "rm build/*", "rm ./build/*", "rm */*")) assertFalse(namesRulesFile(command), command)
  }
}
