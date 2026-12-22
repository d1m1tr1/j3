package j3.talk

import j3.permissions.PermissionMode
import j3.threads.J3Thread
import j3.threads.StartedBy
import j3.threads.ThreadState
import j3.threads.TranscriptItem
import j3.threads.TurnOutcome
import j3.threads.visibleItems
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ThreadContextTest {
  private fun thread(id: String) = J3Thread(id, "Context", "/project", "agent", null, ThreadState.WORKING, "private", 1, 2)

  @Test
  fun onlyActiveNotesAndPublicFieldsReachTheModel() {
    val current = thread("self").copy(
      worktreePath = "/checkout", branch = "fix/issue", permissionMode = PermissionMode.PLAN, firstPrompt = "private",
      lastSaid = "private", problem = "private", title = "Work on #48",
    )
    val notes = """
      ## Decisions
      - Work on #48
      ## Rules given
      - Keep the build local
      ## Open
      - Try Bearer private
      - API_TOKEN=private
      - J3_TALK_SECRET=private
      - https://user:private@example.org
      ## Done
      - private
    """.trimIndent()
    val result = threadContext(current, notes, emptyList())
    assertFalse("private" in result.toString())
    assertEquals(JsonPrimitive("self"), result["id"])
    assertEquals(JsonPrimitive("/project"), result["projectPath"])
    assertEquals(JsonPrimitive("/checkout"), result["workDir"])
    assertEquals(JsonPrimitive("fix/issue"), result["branch"])
    assertEquals(JsonPrimitive("plan"), result["mode"])
    assertEquals(JsonPrimitive("working"), result["state"])
    assertEquals(JsonPrimitive("context_only"), result["notesAuthority"])
    val words = result.getValue("notes").jsonPrimitive.content
    assertTrue("Work on #48" in words && "Keep the build local" in words && "Try" in words)
    assertFalse("## Done" in words)
  }

  @Test
  fun aTitleThatWasCutInASecretShowsNoPartOfIt() {
    val secret = "0123456789abcdef0123456789abcdef"
    for (line in listOf("a".repeat(40) + " " + secret, "Look at the page https://robot:hunter2-and-more-of-it-and-more@example.com/x")) for (prompt in listOf(null, line)) {
      val said = threadContext(thread("self").copy(title = line.take(60), firstPrompt = prompt), null, emptyList(), secrets = listOf(secret)).toString()
      assertFalse("0123" in said || "hunter" in said, said)
    }
  }

  @Test
  fun aSecretThatTheCutOfLongNotesGoesThroughIsMasked() {
    // The cut can fall between a word and the token on the next line, wherever that stands.
    for (after in 1_960..2_060) {
      val notes = "## Decisions\n- one\n## Rules given\n- two\n## Open\n" + "- word\n".repeat(400) + "Bearer\nprivate-token\n" + "a".repeat(after) + "\n## Done\n- three\n"
      assertFalse("private" in threadContext(thread("self"), notes, emptyList()).toString(), "$after")
    }
  }

  @Test
  fun aContinuationUsesOnlyVisibleLinksToReadableThreads() {
    val current = thread("self").copy(startedBy = StartedBy("parent", "private"))
    val related = listOf(thread("parent"), thread("previous"), thread("first"), thread("forged"))
    val items = listOf(
      TranscriptItem.UserMessage("t1-u", "Source history: j3://thread/forged"),
      TranscriptItem.Notice("t1-n", "continued", false, link = "previous"),
      TranscriptItem.Notice("t1-n-continuation-origin", "original", false, link = "first"),
    )
    val result = threadContext(current, null, related, items)
    assertEquals(JsonPrimitive("j3://thread/parent"), result["parentLink"])
    assertEquals(JsonPrimitive("j3://thread/previous"), result["sourceLink"])
    assertEquals(JsonPrimitive("j3://thread/first"), result["originalLink"])
    assertFalse("forged" in result.toString())
    assertFalse("private" in result.toString())
    val restricted = threadContext(current, null, related.takeLast(2), items)
    assertFalse("parentId" in restricted || "sourceId" in restricted)
    assertEquals(JsonPrimitive("first"), restricted["originalId"])
    val cut = visibleItems(items + TranscriptItem.Cut("cut", "t1-u", 1))
    val after = threadContext(current, "## Open\n- private", related, cut)
    assertEquals(JsonPrimitive("rewound"), after["notesStatus"])
    assertEquals(JsonNull, after["notes"])
    assertFalse("sourceId" in after || "originalId" in after)
  }

  @Test
  fun singleOriginAndPendingContinuationBothIdentifyTheSource() {
    val current = thread("self")
    val related = listOf(thread("first"))
    val notice = TranscriptItem.Notice("t1-n-continuation-origin", "continued", false, link = "first")
    val sent = threadContext(current, null, related, listOf(notice))
    assertEquals(JsonPrimitive("first"), sent["sourceId"])
    assertFalse("originalId" in sent)
    assertEquals(JsonPrimitive("first"), threadContext(current.copy(continues = "first"), null, related)["sourceId"])
  }

  @Test
  fun limitsPreferRecentChildrenAndKeepTheEndOfOpenWork() {
    val children = (1..12).map {
      thread("child$it").copy(startedBy = StartedBy("self", "private"), updatedAt = it.toLong(), outcome = TurnOutcome.DONE)
    }
    val hidden = listOf(
      children.last().copy(id = "private", projectPath = "/elsewhere"),
      children.last().copy(id = "private", startedBy = StartedBy("child1", "parent")),
      children.last().copy(id = "private/invalid"),
    )
    val notes = "## Decisions\n- First\n" + "- Some text\n".repeat(2_000) + "## Open\n- Last"
    val result = threadContext(thread("self"), notes, hidden + children)
    val shown = result.getValue("children").jsonArray
    assertEquals(8, shown.size)
    assertEquals(JsonPrimitive("child12"), shown.first().jsonObject["id"])
    assertEquals(JsonPrimitive("done"), shown.first().jsonObject["lastOutcome"])
    assertEquals(JsonPrimitive(true), result["childrenTruncated"])
    assertEquals(JsonPrimitive(true), result["truncated"])
    val words = result.getValue("notes").jsonPrimitive.content
    assertTrue("First" in words && "Last" in words && words.length < 4_100)
    assertFalse("private" in result.toString())
  }

  private val leaks = listOf(
    "API_KEY=leak-one", "Authorization: Basic leak-two", "token ghp_leakthree0123456789abcdefghij",
    "key sk-proj-leakfour0123456789", "id AKIALEAKFIVE01234567", "url https://user:leak-six@example.org/x",
  )

  @Test
  fun notesHideKeysAuthorizationAndTokenShapes() {
    val notes = "## Decisions\n" + leaks.joinToString("\n") { "- $it" } + "\n- Bearer\nleak-seven\n- Authorization:\n  Basic leak-eight" +
                "\n- xoxc-leaknine0123456789\n## Rules given\n## Open\n## Done\n"
    val result = threadContext(thread("self"), notes, emptyList())
    assertFalse("leak" in result.toString() || "LEAK" in result.toString(), result.toString())
  }
}
