package j3.threads

import j3.agents.PERMISSION_UNTITLED
import j3.agents.PermissionChoice
import j3.agents.ToolStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RequestWordsTest {
  private val choices = listOf(PermissionChoice("allow", "Allow", allows = true, once = true))
  private fun ask(title: String, kind: String? = "execute") = TranscriptItem.Permission("p", "t", title, choices, kind = kind)
  private fun tool(title: String, kind: String = "execute", output: String? = null, vararg paths: String) =
    TranscriptItem.ToolCall("t", title, kind, ToolStatus.PENDING, output = output, paths = paths.toList())

  @Test
  fun `a request that says what its tool call said has one text`() {
    assertEquals(RequestWords("pwd", null), requestWords(ask("pwd"), tool("pwd")))
    // Not a character is taken off either text before they are compared and shown: a space more is another text.
    assertEquals(RequestWords("  pwd\n", "pwd "), requestWords(ask("  pwd\n"), tool("pwd ")))
    assertEquals(RequestWords("\tpwd", null), requestWords(ask(PERMISSION_UNTITLED), tool("\tpwd")))
    assertFalse(requestWords(ask("pwd"), tool("pwd")).differs)
  }

  @Test
  fun `a request that says another thing than its tool call has both texts, the request's own as what is asked`() {
    val words = requestWords(ask("rm -rf build"), tool("pwd"))
    assertEquals(RequestWords("rm -rf build", "pwd"), words)
    assertTrue(words.differs)
    // One character more is another text.
    assertTrue(requestWords(ask("pwd;"), tool("pwd")).differs)
  }

  @Test
  fun `a request with no words of its own is about its tool call as announced`() {
    assertEquals(RequestWords("make test", null), requestWords(ask(PERMISSION_UNTITLED), tool("make test")))
    assertEquals(RequestWords("make test", null), requestWords(ask(" "), tool("make test")))
    // No tool call was announced: the request has only its own words.
    assertEquals(RequestWords("Run make deploy?", null), requestWords(ask("Run make deploy?"), null))
    assertEquals(RequestWords(PERMISSION_UNTITLED, null), requestWords(ask(PERMISSION_UNTITLED), null))
  }

  @Test
  fun `the revision of a request goes up when anything of it that is read changes, and stays when nothing does`() {
    val before = requestContent(ask("pwd"), tool("pwd"))
    assertEquals(3, revisionAfter(3, before, requestContent(ask("pwd"), tool("pwd"))))
    // The status and the output of a command are not what is answered.
    assertEquals(3, revisionAfter(3, before, requestContent(ask("pwd"), tool("pwd", output = "/w").copy(status = ToolStatus.RUNNING))))
    // The command was edited.
    assertEquals(4, revisionAfter(3, before, requestContent(ask("pwd"), tool("rm -rf build"))))
    // The request became a plan review, and the plan is read.
    assertEquals(4, revisionAfter(3, before, requestContent(ask("pwd", kind = "switch_mode"), tool("pwd", kind = "switch_mode"))))
    val plan = requestContent(ask("Ready?", kind = "switch_mode"), tool("Ready?", kind = "switch_mode", output = "1. One"))
    assertEquals(1, revisionAfter(0, plan, requestContent(ask("Ready?", kind = "switch_mode"), tool("Ready?", kind = "switch_mode", output = "1. Other"))))
    // A file the call now names, and a call that was announced only now.
    assertEquals(4, revisionAfter(3, before, requestContent(ask("pwd"), tool("pwd", "execute", null, "/etc/hosts"))))
    assertEquals(1, revisionAfter(0, requestContent(ask("pwd"), null), before))
    // Another set of choices.
    assertEquals(1, revisionAfter(0, before, requestContent(ask("pwd").copy(choices = emptyList()), tool("pwd"))))
  }
}
