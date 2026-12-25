package j3.talk

import j3.pulls.PullFeedback
import j3.pulls.PullFeedbackComment
import j3.pulls.PullReview
import j3.threads.J3Thread
import j3.threads.TranscriptItem
import j3.worktrees.git
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** What an agent reads of the shared comments of a pull request: the name of a file is whole, and a key in one is not. */
class FeedbackPathTest {
  @TempDir lateinit var dir: Path

  @Test
  fun aLongFileNameOfPlainWordsReachesTheAgent() {
    git(dir, "init", "-q")
    Files.writeString(dir.resolve("a"), "a")
    git(dir, "add", "a")
    git(dir, "commit", "-qm", "a")
    git(dir, "remote", "add", "origin", "https://github.com/org/app.git")
    val plain = "docs/specs/2026-12-25-j3-every-agent-design.md"
    val key = "docs/0123456789abcdef0123456789abcdef.md"
    val thread = J3Thread("t", "Work", "$dir", "claude", null, sessionId = null, createdAt = 1, updatedAt = 1, reviewOfPull = PullReview(7, "org/app", "https://github.com/org/app/pull/7", "Work"))
    val feedback = PullFeedback("org/app", 7, "a".repeat(40), 5, listOf(PullFeedbackComment("Check", plain, 3), PullFeedbackComment("Check", key, 3)), emptyList(), branch = "work")
    val said = feedbackCall(thread, listOf(TranscriptItem.Notice("n1", "Shared", false, feedback = feedback)), TOOL_REVIEW_CONTEXT, JsonObject(emptyMap()), { it }) { thread }
    val text = said.getValue("content").jsonArray.single().jsonObject.getValue("text").jsonPrimitive.content
    assertEquals("false", said.getValue("isError").jsonPrimitive.content, text)
    val paths = Json.parseToJsonElement(text).jsonObject.getValue("comments").jsonArray.map { it.jsonObject.getValue("path").jsonPrimitive.contentOrNull }
    assertEquals(listOf(plain, "docs/….md"), paths)
  }
}
