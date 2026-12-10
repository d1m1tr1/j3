package j3.artifacts

import j3.artifacts.ArtifactLine.Fold
import j3.artifacts.ArtifactLine.Head
import j3.artifacts.ArtifactLine.Item
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ArtifactLinesTest {
  private fun doc(id: String, turn: Int, thread: String = "t", title: String = "Fix paste") =
    ArtifactRow(id, ArtifactKind.DOCUMENT, "Doc", id, "", "", thread, title, turn, null, false)

  private fun check(id: String, turn: Int, findings: Int? = 0, thread: String = "t", title: String = "Fix paste") =
    ArtifactRow(id, ArtifactKind.RESULT, "Check", "Codex check", "", "", thread, title, turn, null, false, findings = findings, check = true)

  private fun lines(shown: List<ArtifactRow>, pinned: Set<String> = emptySet(), named: Boolean = false, fold: Boolean = true, open: Set<String> = emptySet()) =
    artifactLines(shown, pinned, named, fold, open)

  @Test
  fun `P2 - rows stand under the head of their turn, the newest first`() {
    val a = doc("a", 36)
    val b = doc("b", 36)
    val c = doc("c", 33)
    assertEquals(listOf(Head("TURN 36"), Item(a, false), Item(b, false), Head("TURN 33"), Item(c, false)), lines(listOf(a, b, c)))
  }

  @Test
  fun `P2 - pinned rows come first under no head, and turn 0 has no head`() {
    val pinned = doc("p", 5)
    val a = doc("a", 5)
    val zero = doc("z", 0)
    assertEquals(listOf(Item(pinned, true), Head("TURN 5"), Item(a, false), Item(zero, false)), lines(listOf(pinned, a, zero), pinned = setOf("p")))
  }

  @Test
  fun `P2 - with threads named the head says the thread`() {
    val a = doc("a", 6)
    val b = doc("b", 2, thread = "u", title = "Other")
    assertEquals(listOf(Head("Fix paste · TURN 6"), Item(a, false), Head("Other · TURN 2"), Item(b, false)), lines(listOf(a, b), named = true))
  }

  @Test
  fun `P2 - turns that hold only clean checks are one line`() {
    val d28 = doc("d28", 28)
    val c27 = check("c27", 27)
    val c26 = check("c26", 26)
    val c25 = check("c25", 25)
    val d24 = doc("d24", 24)
    assertEquals(
      listOf(Head("TURN 28"), Item(d28, false), Fold("t:25-27", "Turns 25 to 27 · 3 checks, no findings", false), Head("TURN 24"), Item(d24, false)),
      lines(listOf(d28, c27, c26, c25, d24)),
    )
    val two = listOf(check("x", 27), check("y", 27))
    assertEquals(listOf(Fold("t:27-27", "Turn 27 · 2 checks, no findings", false)), lines(two))
  }

  @Test
  fun `P2 - a run of one check and a check with findings are not folded`() {
    val one = check("one", 9)
    assertEquals(listOf(Head("TURN 9"), Item(one, false)), lines(listOf(one)))
    val alone = check("alone", 9, findings = null)
    assertEquals(listOf(Head("TURN 9"), Item(alone, false)), lines(listOf(alone)))
    val found = check("found", 8, findings = 2)
    val clean = check("clean", 6)
    assertEquals(listOf(Head("TURN 8"), Item(found, false), Head("TURN 6"), Item(clean, false)), lines(listOf(found, clean)))
  }

  @Test
  fun `P2 - checks that were not counted fold too, and the line does not say no findings`() {
    val unknown = listOf(check("u27", 27, findings = null), check("u26", 26, findings = null), check("u25", 25, findings = null))
    assertEquals(listOf(Fold("t:25-27", "Turns 25 to 27 · 3 checks", false)), lines(unknown))
    val mixed = listOf(check("m27", 27), check("m26", 26, findings = null), check("m25", 25))
    assertEquals(listOf(Fold("t:25-27", "Turns 25 to 27 · 3 checks", false)), lines(mixed))
    val counted = listOf(check("c27", 27), check("c26", 26), check("c25", 25))
    assertEquals(listOf(Fold("t:25-27", "Turns 25 to 27 · 3 checks, no findings", false)), lines(counted))
    val one = listOf(check("x", 27, findings = null), check("y", 27))
    assertEquals(listOf(Fold("t:27-27", "Turn 27 · 2 checks", false)), lines(one))
  }

  @Test
  fun `P2 - a check with findings in the run's middle splits it`() {
    val c29 = check("c29", 29, findings = null)
    val c28 = check("c28", 28, findings = null)
    val found = check("found", 27, findings = 1)
    val c26 = check("c26", 26)
    val c25 = check("c25", 25, findings = null)
    assertEquals(
      listOf(Fold("t:28-29", "Turns 28 to 29 · 2 checks", false), Head("TURN 27"), Item(found, false), Fold("t:25-26", "Turns 25 to 26 · 2 checks", false)),
      lines(listOf(c29, c28, found, c26, c25)),
    )
  }

  @Test
  fun `P2 - an open run shows its heads and rows after its line`() {
    val c27 = check("c27", 27)
    val c26 = check("c26", 26)
    val c25 = check("c25", 25)
    assertEquals(
      listOf(Fold("t:25-27", "Turns 25 to 27 · 3 checks, no findings", true), Head("TURN 27"), Item(c27, false), Head("TURN 26"), Item(c26, false), Head("TURN 25"), Item(c25, false)),
      lines(listOf(c27, c26, c25), open = setOf("t:25-27")),
    )
  }

  @Test
  fun `P2 - with fold false nothing is folded`() {
    val c27 = check("c27", 27)
    val c26 = check("c26", 26)
    assertEquals(listOf(Head("TURN 27"), Item(c27, false), Head("TURN 26"), Item(c26, false)), lines(listOf(c27, c26), fold = false))
  }

  @Test
  fun `P2 - a run does not join turns of two threads, nor turns that have another turn between them`() {
    val a3 = check("a3", 3, thread = "a", title = "A")
    val a2 = check("a2", 2, thread = "a", title = "A")
    val b3 = check("b3", 3, thread = "b", title = "B")
    val b3b = check("b3b", 3, thread = "b", title = "B")
    assertEquals(
      listOf(Fold("a:2-3", "A · Turns 2 to 3 · 2 checks, no findings", false), Fold("b:3-3", "B · Turn 3 · 2 checks, no findings", false)),
      lines(listOf(a3, a2, b3, b3b), named = true),
    )
    val c27 = check("c27", 27)
    val d26 = doc("d26", 26)
    val c25 = check("c25", 25)
    assertEquals(
      listOf(Head("TURN 27"), Item(c27, false), Head("TURN 26"), Item(d26, false), Head("TURN 25"), Item(c25, false)),
      lines(listOf(c27, d26, c25)),
    )
  }

  @Test
  fun `P2 - with threads named a folded run says its thread`() {
    val shown = listOf(check("a1", 5, thread = "a", title = "Fix paste"), check("a2", 5, thread = "a", title = "Fix paste"), check("b1", 4, thread = "b", title = "Other"), check("b2", 3, thread = "b", title = "Other"))
    assertEquals(
      listOf(Fold("a:5-5", "Fix paste · Turn 5 · 2 checks, no findings", false), Fold("b:3-4", "Other · Turns 3 to 4 · 2 checks, no findings", false)),
      lines(shown, named = true),
    )
  }

  @Test
  fun `P2 - a pinned clean check is not counted in a run`() {
    val pinned = check("p", 27)
    val c26 = check("c26", 26)
    val c25 = check("c25", 25)
    assertEquals(
      listOf(Item(pinned, true), Fold("t:25-26", "Turns 25 to 26 · 2 checks, no findings", false)),
      lines(listOf(pinned, c26, c25), pinned = setOf("p")),
    )
    assertEquals(
      listOf(Item(pinned, true), Head("TURN 26"), Item(c26, false)),
      lines(listOf(pinned, c26), pinned = setOf("p")),
    )
  }

  @Test
  fun `final review 4 - a thread with no title is named as its tab names it, in a head and in a fold`() {
    val a = doc("a", 6, title = " ")
    assertEquals(listOf(Head("Thread · TURN 6"), Item(a, false)), lines(listOf(a), named = true))
    val c3 = check("c3", 3, findings = null, title = "")
    val c2 = check("c2", 2, findings = null, title = "")
    assertEquals(listOf(Fold("t:2-3", "Thread · Turns 2 to 3 · 2 checks", false)), lines(listOf(c3, c2), named = true))
  }
}
