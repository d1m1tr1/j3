package j3.threads

import j3.withTempHome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ThreadRenameTest {
  @Test
  fun `cleanTitle strips control chars, collapses whitespace, caps at 120 without splitting surrogate, and returns null on blank`() {
    assertNull(cleanTitle("   \n\t\r  "))
    assertEquals("Fix paste bug", cleanTitle("  Fix\n  paste\u0007\tbug  "))
    val long = "a".repeat(150)
    assertEquals(120, cleanTitle(long)!!.length)
    val emojiBoundary = "a".repeat(119) + "😀" + "b"
    val cut = cleanTitle(emojiBoundary)!!
    assertEquals(119, cut.length)
    assertTrue(!cut.last().isHighSurrogate())
  }

  @Test
  fun `setTitle preserves updatedAt, readAt, state, and continueAt, and ignores duplicate name`() = withTempHome {
    val store = ThreadStore()
    val created = store.create("/repo", "claude", null, "Old title")
    store.update(created.id) { it.copy(continueAt = 9_999L, continueAskedAt = it.updatedAt, readAt = 123L, firstPrompt = "Old title") }
    val before = store.get(created.id)!!

    val renamed = store.setTitle(created.id, "  New\nName  ")
    assertNotNull(renamed)
    assertEquals("New Name", renamed!!.title)
    assertEquals(before.updatedAt, renamed.updatedAt)
    assertEquals(before.readAt, renamed.readAt)
    assertEquals(before.state, renamed.state)
    assertEquals(before.continueAt, renamed.continueAt)
    assertEquals(before.continueAskedAt, renamed.continueAskedAt)
    assertEquals(OwnName("New Name", "Old title"), renamed.ownName)
    assertEquals("New Name", renamed.nameToSend?.text)

    // Same name again is a no-op (no write, no sequence bump).
    assertNull(store.setTitle(created.id, "New Name"))
    assertEquals(renamed.nameToSend?.number, store.get(created.id)!!.nameToSend?.number)

    // Clearing restores automatic name.
    val restored = store.setTitle(created.id, "   ")!!
    assertEquals("Old title", restored.title)
    assertNull(restored.ownName)
    assertEquals("Old title", restored.nameToSend?.text)
  }

  @Test
  fun `old j3 title overwrite invalidates ownName and nameToSend, and nameFor skips reviews and secret-only titles`() {
    val base = J3Thread("t1", "Renamed", "/repo", "claude", null, sessionId = "s1", createdAt = 1, updatedAt = 2, firstPrompt = "hello")
    val drifted = base.copy(ownName = OwnName("Old", "Auto"), nameToSend = NameToSend("Old", 1, "Old"))
    assertNull(effectiveOwnName(drifted))
    assertNull(effectiveNameToSend(drifted))

    val review = base.copy(title = "Review: foo", reviewOf = j3.review.ReviewOf("x", "foo", "Uncommitted · 1 file"))
    assertNull(nameFor(review))

    val withSecret = base.copy(title = "sk-1234567890abcdefghijklmnop", firstPrompt = "sk-1234567890abcdefghijklmnop")
    val masked = nameFor(withSecret, listOf("sk-1234567890abcdefghijklmnop"))
    assertTrue(masked == null || !masked.contains("sk-1234567890"))
  }

  @Test
  fun `clearNameToSendIfMatch clears only when number, sessionId and agentId all match`() = withTempHome {
    val store = ThreadStore()
    val t = store.create("/repo", "claude", null, "First")
    store.update(t.id) { it.copy(sessionId = "s1") }
    val queued = store.setNameToSend(t.id, "First")!!
    assertTrue(!store.clearNameToSendIfMatch(t.id, queued.number + 1, "s1", "claude"))
    assertTrue(!store.clearNameToSendIfMatch(t.id, queued.number, "s2", "claude"))
    assertTrue(!store.clearNameToSendIfMatch(t.id, queued.number, "s1", "codex"))
    assertTrue(store.clearNameToSendIfMatch(t.id, queued.number, "s1", "claude"))
    assertNull(store.get(t.id)!!.nameToSend)
  }
}
