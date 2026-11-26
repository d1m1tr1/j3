package j3.actions

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files

class ProjectActionsTest {
  private fun load(json: String?): ProjectActions {
    val dir = Files.createTempDirectory("j3-actions")
    if (json != null) Files.writeString(dir.resolve("j3.json"), json)
    return ProjectActions.load(dir.toString())
  }

  @Test
  fun `no file means no scripts and no problem`() {
    val actions = load(null)
    assertTrue(actions.scripts.isEmpty())
    assertNull(actions.problem)
    assertTrue(actions.setupCommands.isEmpty())
  }

  @Test
  fun `scripts load in file order with their flags`() {
    val actions = load("""{"scripts":[{"name":"Setup","command":"npm install","runOnWorktreeCreate":true},{"name":"Test","command":"npm test"}]}""")
    assertEquals(listOf(ProjectScript("Setup", "npm install", true), ProjectScript("Test", "npm test", false)), actions.scripts)
    assertNull(actions.problem)
  }

  @Test
  fun `setup commands are the ones marked to run on worktree creation`() {
    val actions = load("""{"scripts":[{"name":"A","command":"a","runOnWorktreeCreate":true},{"name":"B","command":"b"},{"name":"C","command":"c","runOnWorktreeCreate":true}]}""")
    assertEquals(listOf("a", "c"), actions.setupCommands)
  }

  @Test
  fun `a file that is not json reports a problem and offers no scripts`() {
    val actions = load("{ this is not json")
    assertEquals("j3.json could not be read: it is not valid JSON.", actions.problem)
    assertTrue(actions.scripts.isEmpty())
    assertTrue(actions.setupCommands.isEmpty())
  }

  @Test
  fun `json of the wrong shape reports a problem`() {
    assertEquals("j3.json could not be read: \"scripts\" must be a list of scripts.", load("""{"scripts":"npm test"}""").problem)
    assertEquals("j3.json could not be read: it must be an object with a \"scripts\" list.", load("""[1,2]""").problem)
  }

  @Test
  fun `a script without a name or command is a problem and nothing runs`() {
    val actions = load("""{"scripts":[{"name":"Ok","command":"x","runOnWorktreeCreate":true},{"name":"","command":"y","runOnWorktreeCreate":true}]}""")
    assertEquals("j3.json: script 2 needs a name and a command.", actions.problem)
    assertTrue(actions.setupCommands.isEmpty())
    assertTrue(actions.scripts.isEmpty())
    assertEquals("j3.json: script 1 needs a name and a command.", load("""{"scripts":[{"name":"NoCommand"}]}""").problem)
  }

  @Test
  fun `two scripts with the same name are a problem`() {
    assertEquals("j3.json: two scripts are called \"Test\".", load("""{"scripts":[{"name":"Test","command":"a"},{"name":"Test","command":"b"}]}""").problem)
  }

  @Test
  fun `unknown keys are ignored and an empty file has no scripts`() {
    val actions = load("""{"${'$'}schema":"x","scripts":[{"name":"Test","command":"t","icon":"play"}],"other":1}""")
    assertEquals(listOf(ProjectScript("Test", "t", false)), actions.scripts)
    assertNull(actions.problem)
    assertTrue(load("{}").scripts.isEmpty())
    assertNull(load("{}").problem)
  }
}
