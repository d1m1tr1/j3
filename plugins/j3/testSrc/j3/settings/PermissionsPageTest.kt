package j3.settings

import j3.permissions.rules.AllowRead
import j3.permissions.rules.J3_JSON_UNREADABLE
import j3.permissions.rules.ALLOW_IN_J3_JSON
import j3.permissions.rules.ProjectRules
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PermissionsPageTest {
  @Test
  fun `the project's rules with their counts, and j3's allow rules with theirs`() {
    val shown = permissionsShown(
      ProjectRules(listOf("git stash*"), listOf("git push*"), null), AllowRead(listOf("gradlew test*", "ls*"), null),
      mapOf("git stash*" to 3, "git push*" to 5, "gradlew test*" to 12, "ls*" to 1),
    )
    assertEquals(listOf(RuleRow("Never run", "git stash*", "refused 3 times"), RuleRow("Always asked", "git push*", "asked 5 times")), shown.projectRules)
    assertEquals(listOf(RuleRow(null, "gradlew test*", "used 12 times"), RuleRow(null, "ls*", "used once")), shown.allowed)
    assertEquals(listOf<String>(), shown.problems)
  }

  @Test
  fun `an allow rule for a program that runs another is shown with a note, the others without`() {
    val shown = permissionsShown(ProjectRules(emptyList(), emptyList(), null), AllowRead(listOf("docker exec*", "ls*", "uv run*"), null), emptyMap())
    assertEquals(listOf(NO_RULE_KEPT, null, NO_RULE_KEPT), shown.allowed.map { it.note })
    assertEquals("j3 no longer uses this rule: it lets too much go.", NO_RULE_KEPT)
  }

  @Test
  fun `a rule that has not spoken since j3 started, a project with none, and a file with a problem`() {
    val none = permissionsShown(ProjectRules(emptyList(), emptyList(), null), AllowRead(emptyList(), null), emptyMap())
    assertEquals(emptyList<RuleRow>(), none.projectRules)
    assertEquals(NO_PROJECT_RULES, none.projectEmpty)
    assertEquals(NO_ALLOW_RULES, none.allowEmpty)
    assertEquals("not yet refused since j3 started", permissionsShown(ProjectRules(listOf("x*"), emptyList(), null), AllowRead(emptyList(), null), emptyMap()).projectRules.single().count)
    val broken = permissionsShown(ProjectRules(emptyList(), listOf("*"), J3_JSON_UNREADABLE), AllowRead(emptyList(), j3.permissions.rules.ALLOW_FILE_BROKEN), emptyMap())
    assertEquals(listOf(J3_JSON_UNREADABLE, j3.permissions.rules.ALLOW_FILE_BROKEN), broken.problems)
    assertEquals(listOf(ALLOW_IN_J3_JSON), permissionsShown(ProjectRules(emptyList(), emptyList(), ALLOW_IN_J3_JSON), AllowRead(emptyList(), null), emptyMap()).problems)
  }

  @Test
  fun `the projects to pick from are named by their folder, the one in front first picked`() {
    assertEquals(listOf("/a/sintick-platform" to "sintick-platform", "/b/j3" to "j3"), projectChoices(listOf("/a/sintick-platform", "/b/j3")))
    assertEquals("/b/j3", pickedProject(listOf("/a/x", "/b/j3"), "/b/j3"))
    assertEquals("/a/x", pickedProject(listOf("/a/x", "/b/j3"), null))
    assertEquals(null, pickedProject(emptyList(), "/c"))
  }
}
