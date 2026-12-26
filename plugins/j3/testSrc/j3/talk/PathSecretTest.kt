package j3.talk

import j3.artifacts.pathHasSecret
import j3.checkpoints.jdkFileSystem
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withHome
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

/** #128: a long file name of plain words is no secret, and a key or a token in a path still is one. */
class PathSecretTest {
  private val plain = listOf(
    "docs/superpowers/specs/2026-12-25-j3-every-agent-design.md",
    "docs/design/2026-12-25-pull-requests-many-repos/PullRequestsManyRepos.html",
    "docs/how_to_write_a_specification_for_a_feature.md",
    "docs/20261225-notes-about-the-long-meeting.md",
    "docs/shots/settings-agents-updates-dark-1440x900-2x.png",
    "src/ThreadArtifactsServiceConfigurableTest.html",
    "docs/README-FOR-PEOPLE-WHO-ARE-NEW-HERE.md",
    "docs/reviews/2026-12-12-t3-feature-comparison.md",
  )

  private val secret = listOf(
    "docs/ghp_secretpath0123456789abcdefgh.md",
    "docs/sk-proj-many-plain-words-after-the-start.md",
    "docs/xoxb-many-plain-words-after-the-start-of-it.md",
    "docs/5c0b78a3-9b8a-430e-91ea-cc8874a8491d.md",
    "docs/0123456789abcdef0123456789abcdef.md",
    "docs/abcdefghijklmnopqrstuvwxyzabcdefghij.md",
    "docs/Zm9vYmFyYmF6cXV4-Zm9vYmFy_YmF6cXV4Zm9v.md",
    "docs/qWeRtYuIoPaSdFgHjKlZxCvBnMqWeRtYuIoP.md",
    "docs/a1b2-c3d4-e5f6-a7b8-c9d0-e1f2-a3b4-c5d6.md",
    "docs/ab12-cd34-ef56-gh78-ij90-kl12-mn34-op56.md",
    "docs/bcdf-ghjk-lmnp-qrst-vwxz-bcdf-ghjk-lmnp.md",
    "docs/1234-5678-9012-3456-7890-1234-5678-9012.md",
    "docs/notes-for-the-team-0123456789abcdef0123456789abcdef.md",
  )

  @Test
  fun plainWordsAreNoSecretInAPath() {
    for (path in plain) {
      assertFalse(pathHasSecret(path) { it }, path)
      assertTrue(validCodePath(path), path)
    }
  }

  @Test
  fun aKeyOrATokenInAPathIsStillASecret() {
    for (path in secret) {
      assertTrue(pathHasSecret(path) { it }, path)
      assertFalse(validCodePath(path), path)
    }
  }

  @Test
  fun keysOfChanceAreSecrets() {
    val small = ('a'..'z').toList()
    val digits = ('0'..'9').toList()
    val random = kotlin.random.Random(128)
    fun key(of: List<Char>, length: Int) = (1..length).map { of.random(random) }.joinToString("")
    val kinds = listOf<() -> String>(
      { key(small + ('A'..'Z') + digits, 32) }, { key(small + ('A'..'Z') + digits + '-' + '_', 43) }, { key(digits + ('a'..'f'), 40) }, { key(small + digits, 32) },
      { (1..8).joinToString("-") { key(small + digits, 4) } }, { (1..5).joinToString("-") { key(('A'..'Z') + digits, 8) } },
    )
    // A key of chance can look like words: one in thousands does.
    for ((index, kind) in kinds.withIndex()) {
      val passed = (1..5_000).map { kind() }.filter { !pathHasSecret("docs/$it.md") { path -> path } }
      assertTrue(passed.size <= 5, "kind $index: ${passed.size} of 5000, such as ${passed.take(3)}")
    }
  }

  private fun reply(answer: JsonObject): Pair<Boolean, String> =
    answer.getValue("isError").jsonPrimitive.content.toBoolean() to answer.getValue("content").jsonArray.single().jsonObject.getValue("text").jsonPrimitive.content

  @OptIn(ExperimentalPathApi::class)
  @Test
  fun aFileOfPlainWordsIsShownWithItsNameAndOneWithATokenIsRefused() {
    val home = Files.createTempDirectory(Path.of("/tmp"), "j3ps")
    val repo = Files.createTempDirectory(Path.of("/tmp"), "j3pr")
    try {
      withHome(home.toString()) {
        val store = ThreadStore(jdkFileSystem().getPath(home.toString(), "threads"))
        val id = store.create(repo.toString(), "worker", null, "Show").id
        val thread = store.update(id) { it.copy(state = ThreadState.WORKING, turnStartedAt = 10L) }
        store.append(id, TranscriptItem.UserMessage("u1", "Show it"))
        fun show(path: String): Pair<Boolean, String> {
          val file = repo.resolve(path)
          Files.createDirectories(file.parent)
          Files.writeString(file, "x")
          return reply(showFileCall(store, thread, buildJsonObject { put("path", path) }, { it }, { true }, { true }))
        }
        for (path in plain) {
          val (failed, text) = show(path)
          assertFalse(failed, "$path: $text")
          assertEquals(path, Json.parseToJsonElement(text).jsonObject.getValue("path").jsonPrimitive.content)
          val notice = store.transcript(id).filterIsInstance<TranscriptItem.Notice>().last()
          assertEquals(path, notice.shownPath)
          assertTrue(path.substringAfterLast('/') in notice.text, notice.text)
        }
        for (path in secret) {
          val (failed, text) = show(path)
          assertTrue(failed, path)
          assertEquals("Take out what looks like a secret from the file path.", text)
        }
      }
    }
    finally {
      home.deleteRecursively()
      repo.deleteRecursively()
    }
  }
}
