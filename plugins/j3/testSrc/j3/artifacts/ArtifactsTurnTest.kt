package j3.artifacts

import j3.agents.ToolStatus
import j3.checkpoints.jdkFileSystem
import j3.talk.TOOL_LIST_ARTIFACTS
import j3.talk.artifactCall
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.threads.TurnArtifactFile
import j3.threads.TurnArtifactRecord
import j3.withHome
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

class ArtifactsTurnTest {
  @Test
  fun capturesShellCommittedAndFiltersOtherThreadAndIgnoredFiles() {
    val root = "/repo"
    val record = captureTurnArtifacts(
      turn = 2,
      changedPaths = listOf(
        "docs/report.md",
        "site/preview.html",
        "shots/home.png",
        "src/Main.kt",
        "build/gen.md",
        "node_modules/pkg/README.md",
        "other/owned.md",
        "../outside.md",
      ),
      otherThreadsEditedPaths = setOf("other/owned.md"),
      concurrentChange = false,
      workDir = root,
    )!!
    assertEquals(2, record.turn)
    assertNull(record.overflowCount)
    assertEquals(
      listOf(
        TurnArtifactFile("docs/report.md", "document", changedDuringTurn = false),
        TurnArtifactFile("site/preview.html", "document", changedDuringTurn = false),
        TurnArtifactFile("shots/home.png", "picture", changedDuringTurn = false),
      ),
      record.files,
    )
  }

  @Test
  fun concurrentChangesAreLabeledChangedDuringThisTurn() {
    val record = captureTurnArtifacts(
      turn = 1,
      changedPaths = listOf("docs/notes.md", "shots/ui.png"),
      otherThreadsEditedPaths = emptySet(),
      concurrentChange = true,
      workDir = "/repo",
    )!!
    val facts = artifactFacts("t1", "Work", listOf(TranscriptItem.UserMessage("u1", "go")), emptyList(), null, null, { false }, 0L, "/repo", listOf(record))
    val rows = artifactsOf(listOf(facts))
    val doc = rows.single { it.path == "docs/notes.md" }
    val pic = rows.single { it.path == "shots/ui.png" }
    assertTrue("changed during this turn" in doc.tail, doc.tail)
    assertTrue("changed during this turn" in pic.tail, pic.tail)
  }

  @Test
  fun moreThan200ChangedFilesStoresOverflowCountAndListsNone() {
    val paths = (1..205).map { "docs/f$it.md" }
    val record = captureTurnArtifacts(turn = 3, changedPaths = paths, otherThreadsEditedPaths = emptySet(), concurrentChange = false, workDir = "/repo")!!
    assertTrue(record.files.isEmpty())
    assertEquals(205, record.overflowCount)
    val facts = artifactFacts(
      "t1", "Work",
      listOf(TranscriptItem.UserMessage("u1", "1"), TranscriptItem.UserMessage("u2", "2"), TranscriptItem.UserMessage("u3", "3")),
      emptyList(), null, null, { false }, 0L, "/repo", listOf(record),
    )
    val rows = artifactsOf(listOf(facts))
    assertEquals(1, rows.size)
    assertTrue("More than 200" in rows.single().title && "205" in rows.single().title, rows.single().title)
  }

  @Test
  fun agentMessagesAndSubagentAnswersAddExistingDocumentsAndPictures() {
    val items = listOf(
      TranscriptItem.UserMessage("u1", "Review docs"),
      TranscriptItem.AgentMessage("a1", "See docs/guide.md and docs/missing.md for details."),
      TranscriptItem.ToolCall(
        key = "sub1", title = "Explore", kind = "other", status = ToolStatus.DONE,
        toolName = "Task", subject = "check", answered = true,
        output = "Generated docs/sub.html and shots/sub.png (missing: shots/gone.png).",
      ),
    )
    val existing = setOf("docs/guide.md", "docs/sub.html", "shots/sub.png")
    val facts = artifactFacts("t1", "Work", items, emptyList(), null, null, { it !in existing }, 0L, "/repo")
    val rows = artifactsOf(listOf(facts))
    val byPath = rows.associateBy { it.path }
    assertTrue("docs/guide.md" in byPath)
    assertFalse("docs/missing.md" in byPath)
    assertTrue("docs/sub.html" in byPath)
    assertTrue("subagent" in byPath.getValue("docs/sub.html").tail, byPath.getValue("docs/sub.html").tail)
    assertTrue("shots/sub.png" in byPath)
    assertTrue("subagent" in byPath.getValue("shots/sub.png").tail, byPath.getValue("shots/sub.png").tail)
    assertFalse("shots/gone.png" in byPath)
  }

  @OptIn(ExperimentalPathApi::class)
  @Test
  fun turnArtifactsPersistAcrossRestartAndListArtifactsReportsOmittedRows() {
    val home = Files.createTempDirectory(Path.of("/tmp"), "j3art")
    val repo = Files.createTempDirectory(Path.of("/tmp"), "j3artrepo")
    try {
      withHome(home.toString()) {
        val threadsDir = jdkFileSystem().getPath(home.toString(), "threads")
        val store = ThreadStore(threadsDir)
        val id = store.create(repo.toString(), "worker", null, "Persist").id
        Files.createDirectories(repo.resolve("docs"))
        Files.writeString(repo.resolve("docs/present.md"), "# Here")
        store.append(id, TranscriptItem.UserMessage("u1", "Build docs"))
        store.update(id) {
          it.copy(
            state = ThreadState.WORKING, turnStartedAt = 10L,
            turnArtifacts = listOf(
              TurnArtifactRecord(
                turn = 1,
                files = listOf(
                  TurnArtifactFile("docs/present.md", "document"),
                  TurnArtifactFile("docs/missing.md", "document"),
                ),
              ),
            ),
          )
        }
        // Reload store to prove persistence across restart
        val restarted = ThreadStore(threadsDir)
        val reloaded = restarted.get(id)!!
        assertEquals(1, reloaded.turnArtifacts.size)
        val reply = artifactCall(restarted, reloaded, TOOL_LIST_ARTIFACTS, JsonObject(emptyMap()), emptyList(), { it }, { true })
        assertEquals(JsonPrimitive(false), reply["isError"], reply.toString())
        val payload = Json.parseToJsonElement(reply.getValue("content").jsonArray.single().jsonObject.getValue("text").jsonPrimitive.content).jsonObject
        val listed = payload.getValue("artifacts").jsonArray
        assertEquals(1, listed.size)
        assertEquals("present.md", listed.single().jsonObject.getValue("file").jsonPrimitive.content)
        assertEquals(JsonPrimitive(1), payload["omitted"])
      }
    }
    finally {
      home.deleteRecursively()
      repo.deleteRecursively()
    }
  }
}
