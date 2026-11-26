package j3.worktrees

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SlugTest {
  @Test
  fun `words become lower case joined by dashes`() {
    assertEquals("add-expiring-draft-share-links", slug("Add expiring draft share links"))
  }

  @Test
  fun `punctuation and spacing collapse`() {
    assertEquals("fix-the-build", slug("  Fix: the `build`!! "))
  }

  @Test
  fun `characters outside a to z and digits are dropped`() {
    assertEquals("n-c-d-only", slug("Ünïcödé only ✓"))
  }

  @Test
  fun `a long sentence is cut between words`() {
    val result = slug("Please refactor the payment reconciliation service so that it retries failed webhooks")
    assertTrue(result.length <= 40, result)
    assertFalse(result.endsWith("-"), result)
    assertEquals("please-refactor-the-payment", result)
  }

  @Test
  fun `one very long word is cut hard`() {
    assertEquals("a".repeat(40), slug("a".repeat(70)))
  }

  @Test
  fun `only the first line counts`() {
    assertEquals("fix-login", slug("Fix login\nand here is a long explanation"))
  }

  @Test
  fun `nothing usable gives thread`() {
    assertEquals("thread", slug("!!!"))
    assertEquals("thread", slug(""))
  }
}
