package j3.talk

import j3.agents.ToolStatus
import j3.threads.TranscriptItem
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HistorySearchTest {
  private fun JsonObject.field(name: String) = getValue(name).jsonPrimitive.content
  private fun JsonObject.matches() = getValue("matches").jsonArray.map { it.jsonObject }

  @Test
  fun visibleTurnsKeepTheirAuthorsAndIgnorePrivateEvents() {
    val items = listOf(
      TranscriptItem.UserMessage("a", "Plan #48"),
      TranscriptItem.UserMessage("b", "PLAN #48 now", steer = true),
      TranscriptItem.Thought("thought", "plan #48"),
      TranscriptItem.ToolCall("call", "plan #48", "execute", ToolStatus.DONE, output = "plan #48"),
      TranscriptItem.Notice("notice", "plan #48", false),
      TranscriptItem.AgentMessage("c", "The plan #48"),
      TranscriptItem.FromThread("d", "other", "Other", "Codex", "Plan #48"),
      TranscriptItem.FromThread("e", "other", "Other", "Codex", "Plan #48", note = true),
    )
    val page = searchHistory("id", items, "plan #48", 20, null)!!
    assertEquals("j3://thread/id", page.field("link"))
    val matches = page.matches()
    assertEquals(listOf("e", "d", "c", "b", "a"), matches.map { it.field("key") })
    assertEquals(listOf("note", "thread", "agent", "user", "user"), matches.map { it.field("role") })
    assertEquals(listOf("3", "2", "1", "1", "1"), matches.map { it.field("turn") })
    assertEquals("other", matches.first().field("fromThread"))
    assertEquals("false", page.field("truncated"))
    assertNull(searchHistory("id", items, "plan", 20, "thought"))
    val shared = searchHistory("id", items, "plan", 20, null, includeReceived = false)!!
    assertEquals(listOf("c", "b", "a"), shared.matches().map { it.field("key") })
    assertNull(searchHistory("id", items, "plan", 20, "d", includeReceived = false))
  }

  @Test
  fun anAppendDoesNotShiftTheCursorAndARewindInvalidatesIt() {
    val items = (1..4).map { TranscriptItem.UserMessage("m$it", "next") }
    val first = searchHistory("id", items, "next", 2, null)!!
    assertEquals(listOf("m4", "m3"), first.matches().map { it.field("key") })
    val before = first.field("nextBefore")
    val later = items + TranscriptItem.UserMessage("m5", "next")
    val rest = searchHistory("id", later, "next", 2, before)!!
    assertEquals(listOf("m2", "m1"), rest.matches().map { it.field("key") })
    assertFalse("nextBefore" in rest)
    val rewound = later + TranscriptItem.Cut("cut", "m2", 100) + TranscriptItem.UserMessage("m6", "next")
    assertNull(searchHistory("id", rewound, "next", 2, before))
    val visible = searchHistory("id", rewound, "next", 2, null)!!.matches()
    assertEquals(listOf("m6", "m1"), visible.map { it.field("key") })
    assertEquals("2", visible.first().field("turn"))
  }

  @Test
  fun aPrivateKeyIsNoTextOfAnExcerpt() {
    val key = "-----BEGIN PRIVATE KEY-----\nMIIEowIBAAKCAQEA7bq2Yk1f0Zt9c4WmXv8d3LpQ\n-----END PRIVATE KEY-----"
    val found = searchHistory("id", listOf(TranscriptItem.UserMessage("m1", "my key is\n$key\nthanks")), "key is", 5, null)!!.matches().single()
    assertEquals("my key is\n…\nthanks", found.field("excerpt"))
    assertTrue(searchHistory("id", listOf(TranscriptItem.UserMessage("m1", key)), "MIIE", 5, null)!!.matches().isEmpty())
  }

  @Test
  fun maskBeforeMatchingOrTakingAnExcerpt() {
    val text = "plan J3_TALK_SECRET=hiddenOne\nAuthorization: Bearer hiddenTwo\npassword=hiddenThree\nhiddenFour\nBearer hiddenFive"
    val items = listOf(TranscriptItem.AgentMessage("m1", text))
    fun search(term: String) = searchHistory("id", items, term, 1, null, { withoutSecrets(it.replace("hiddenFour", "…"), emptyList()) })!!
    assertTrue(search("hidden").matches().isEmpty())
    val excerpt = search("plan").matches().single().field("excerpt")
    assertTrue("plan" in excerpt)
    assertFalse("hidden" in excerpt)
  }

  @Test
  fun excerptsKeepUnicodeAndTheMatch() {
    val text = "🐾 ".repeat(180) + "needle" + " 🐾".repeat(180)
    val page = searchHistory("id", listOf(TranscriptItem.UserMessage("u", text)), "needle", 1, null)!!
    val excerpt = page.matches().single().field("excerpt")
    assertTrue(excerpt.length <= 362)
    assertTrue("needle" in excerpt)
    assertEquals(excerpt, excerpt.toByteArray().decodeToString(throwOnInvalidSequence = true))
  }

  @Test
  fun aPageWithoutHitsCanStillContinue() {
    val items = listOf(TranscriptItem.UserMessage("first", "needle")) +
                (1..2_005).map { TranscriptItem.AgentMessage("m$it", "miss") } +
                TranscriptItem.AgentMessage("huge", "needle".repeat(10_000))
    val first = searchHistory("id", items, "needle", 5, null)!!
    assertEquals("true", first.field("partial"))
    assertEquals("true", first.field("truncated"))
    assertTrue(first.matches().isEmpty())
    val next = searchHistory("id", items, "needle", 5, first.field("nextBefore"))!!
    assertEquals("first", next.matches().single().field("key"))
    assertEquals("false", next.field("truncated"))
  }

  private val leaks = listOf(
    "API_KEY=leak-one", "Authorization: Basic leak-two", "token ghp_leakthree0123456789abcdefghij",
    "key sk-proj-leakfour0123456789", "id AKIALEAKFIVE01234567", "url https://user:leak-six@example.org/x",
  )

  @Test
  fun keysAuthorizationAndTokenShapesAreMasked() {
    val items = leaks.mapIndexed { index, line -> TranscriptItem.UserMessage("k$index", "find $line") }
    val page = searchHistory("id", items, "find", 20, null)!!
    assertEquals(leaks.size, page.matches().size)
    assertFalse("leak" in page.toString() || "LEAK" in page.toString(), page.toString())
  }
}
