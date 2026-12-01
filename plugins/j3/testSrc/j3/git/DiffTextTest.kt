package j3.git

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DiffTextTest {
  private fun file(name: String, chars: Int): String {
    val head = "diff --git a/$name b/$name\n--- a/$name\n+++ b/$name\n@@ -1 +1 @@\n"
    val line = "+" + "x".repeat(98) + "\n"
    return head + line.repeat((chars - head.length) / line.length)
  }

  @Test
  fun `the bytes of a binary patch are left out of a diff`() {
    val cut = diffWithin("diff --git a/p.png b/p.png\nGIT binary patch\nliteral 9\nzcmZ\n\ndiff --git a/a b/a\n+x\n", 10_000)
    assertEquals("diff --git a/p.png b/p.png\nGIT binary patch\n[binary: left out]\ndiff --git a/a b/a\n+x", cut.text)
    assertEquals(CutDiff("", 0, false), diffWithin("", 100))
    assertEquals(CutDiff("", 0, false), diffWithin("x", 10))
    assertEquals(CutDiff("intro\n[cut: 2 more files]", 2, false), diffWithin("intro\n" + file("a", 500) + file("b", 500), 300))
    assertEquals("> a\n> b\n> \n> c d", quoted("a\r\nb\n\rc\u0000d"))
  }

  @Test
  fun `Codex on db1f455 - a limit that is none gives nothing, and what is left out takes no room`() {
    for (max in listOf(Int.MIN_VALUE, Int.MIN_VALUE + 63, -1, 0, 64)) assertEquals(CutDiff("", 0, false), diffWithin("x", max), "$max")
    assertEquals(CutDiff("x", 0, false), diffWithin("x", Int.MAX_VALUE))
    assertEquals(
      CutDiff("diff --git a/a b/a\nGIT binary patch\n[binary: left out]\ndiff --git a/b b/b\n+b", 0, false),
      diffWithin("diff --git a/a b/a\nGIT binary patch\n" + "x".repeat(200) + "\ndiff --git a/b b/b\n+b\n", 200),
    )
    val began = System.nanoTime()
    val many = diffWithin(("diff --git a b\nGIT binary patch\n" + "z".repeat(60) + "\n").repeat(100_000), 1_000, "> ")
    assertTrue(many.text.length <= 1_000 && many.left > 99_000, "${many.text.length} ${many.left}")
    assertTrue((System.nanoTime() - began) / 1_000_000 < 3_000)
  }
}
