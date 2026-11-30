package j3.sessions

import j3.agents.PlanEntry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.time.LocalDate

class PlanFileTest {
  private val day = LocalDate.of(2026, 11, 28)

  @Test
  fun `the file of a plan is named by its day and its title, and a name that is taken gets a number`() {
    assertEquals("2026-11-28-drop-files-onto-the-composer.md", planFileName(day, "Drop files onto the composer", emptySet()))
    assertEquals("2026-11-28-drop-files-onto-the-composer-2.md", planFileName(day, "Drop files onto the composer", setOf("2026-11-28-drop-files-onto-the-composer.md")))
    assertEquals("2026-11-28-drop-files-onto-the-composer-3.md",
                 planFileName(day, "Drop files onto the composer", setOf("2026-11-28-drop-files-onto-the-composer.md", "2026-11-28-drop-files-onto-the-composer-2.md")))
    // A name is taken whatever the case of its letters: one disk in two tells them apart, the other does not.
    assertEquals("2026-11-28-links-2.md", planFileName(day, "Links", setOf("2026-11-28-LINKS.md")))
    // A title that names nothing a file can be called by: the plan is called a plan.
    assertEquals("2026-11-28-plan.md", planFileName(day, "?!… — ***", emptySet()))
    assertEquals("2026-11-28-plan.md", planFileName(day, "", emptySet()))
    assertEquals("2026-11-28-plan-2.md", planFileName(day, "   ", setOf("2026-11-28-plan.md")))
    // Only what a folder and a branch may be called by, and never a way out of the folder.
    assertEquals("2026-11-28-etc-passwd.md", planFileName(day, "../../etc/passwd", emptySet()))
    assertEquals("2026-01-05-links-that-expire.md", planFileName(LocalDate.of(2026, 1, 5), "Links that expire\nand a second line", emptySet()))
  }

  @Test
  fun `the file holds the agent's plan as it wrote it, and a plan of steps only is a numbered list under the thread's title`() {
    val text = "## Plan: links that expire\n\n1. One\n2. Two\n\nTouches 2 files."
    assertEquals(text, planFileText(text, listOf(PlanEntry("ignored", false)), "A thread"))
    assertEquals("# A thread\n\n1. Add the column\n2. Check the expiry\n", planFileText("", listOf(PlanEntry("Add the column", true), PlanEntry("Check the expiry\nin two lines", false)), "A thread"))
    assertEquals("# A thread\n\n1. One\n", planFileText("  \n", listOf(PlanEntry("One", false)), "A thread\nwith more"))
    assertEquals("", planFileText("", emptyList(), "A thread"))
  }

  @Test
  fun `a plan is saved into docs-plans of a fresh folder, which is made`(@TempDir tmp: Path) {
    val folder = Files.createDirectories(tmp.resolve("work"))
    assertEquals(PlanSaved.Saved("docs/plans/2026-11-28-links.md"), savePlan(folder, "2026-11-28-links.md", "# Links\n"))
    assertEquals("# Links\n", Files.readString(folder.resolve("docs/plans/2026-11-28-links.md")))
  }

  @Test
  fun `a file that is there is never written over, and the next free name is taken`(@TempDir tmp: Path) {
    val folder = Files.createDirectories(tmp.resolve("work"))
    val plans = Files.createDirectories(folder.resolve("docs/plans"))
    Files.writeString(plans.resolve("2026-11-28-links.md"), "the user's own\n")
    val refused = savePlan(folder, "2026-11-28-links.md", "# Links\n")
    assertEquals(PlanSaved.NotSaved(PLAN_NAME_TAKEN), refused)
    assertEquals("the user's own\n", Files.readString(plans.resolve("2026-11-28-links.md")))
    // A name that is a link to nowhere is taken too: nothing is written through it.
    Files.createSymbolicLink(plans.resolve("2026-11-28-dangling.md"), tmp.resolve("outside.md"))
    assertEquals(PlanSaved.NotSaved(PLAN_NAME_TAKEN), savePlan(folder, "2026-11-28-dangling.md", "# Links\n"))
    assertFalse(Files.exists(tmp.resolve("outside.md")))
    // The whole step, as the session takes it: the name by the day and the title, past what is there.
    assertEquals(PlanSaved.Saved("docs/plans/2026-11-28-links-2.md"), savePlanNamed(folder, day, "Links", "# Links\n"))
    assertEquals(PlanSaved.Saved("docs/plans/2026-11-28-links-3.md"), savePlanNamed(folder, day, "Links", "# Links again\n"))
    assertEquals("the user's own\n", Files.readString(plans.resolve("2026-11-28-links.md")))
    assertEquals("# Links again\n", Files.readString(plans.resolve("2026-11-28-links-3.md")))
  }

  @Test
  fun `nothing is written through a link that leaves the folder`(@TempDir tmp: Path) {
    val outside = Files.createDirectories(tmp.resolve("outside"))
    // `docs` itself leads out.
    val one = Files.createDirectories(tmp.resolve("one"))
    Files.createSymbolicLink(one.resolve("docs"), outside)
    assertEquals(PlanSaved.NotSaved(PLAN_LEAVES_FOLDER), savePlan(one, "2026-11-28-links.md", "# Links\n"))
    // `docs/plans` leads out.
    val two = Files.createDirectories(tmp.resolve("two"))
    Files.createDirectories(two.resolve("docs"))
    Files.createSymbolicLink(two.resolve("docs/plans"), outside)
    assertEquals(PlanSaved.NotSaved(PLAN_LEAVES_FOLDER), savePlanNamed(two, day, "Links", "# Links\n"))
    assertEquals(emptyList<Path>(), Files.list(outside).use { it.toList() })
    assertFalse(Files.exists(outside.resolve("plans")))
    // A link that stays inside the folder is a folder of the user's like any other.
    val three = Files.createDirectories(tmp.resolve("three"))
    Files.createDirectories(three.resolve("documents/plans"))
    Files.createSymbolicLink(three.resolve("docs"), three.resolve("documents"))
    assertEquals(PlanSaved.Saved("docs/plans/2026-11-28-links.md"), savePlan(three, "2026-11-28-links.md", "# Links\n"))
    assertEquals("# Links\n", Files.readString(three.resolve("documents/plans/2026-11-28-links.md")))
  }

  @Test
  fun `a name that is more than a name is refused`(@TempDir tmp: Path) {
    val folder = Files.createDirectories(tmp.resolve("work"))
    for (name in listOf("../up.md", "a/b.md", "", ".", "..", "plan.txt", "/abs.md", "a\\b.md", ".md")) {
      assertEquals(PlanSaved.NotSaved(PLAN_BAD_NAME), savePlan(folder, name, "x"), name)
    }
    assertFalse(Files.exists(tmp.resolve("up.md")))
    assertFalse(Files.exists(folder.resolve("docs")))
  }

  @Test
  fun `a folder that cannot be written, or is not there, says so and nothing is made elsewhere`(@TempDir tmp: Path) {
    assertEquals(PlanSaved.NotSaved(PLAN_NO_FOLDER), savePlan(tmp.resolve("gone"), "2026-11-28-links.md", "x"))
    assertFalse(Files.exists(tmp.resolve("gone")))
    val folder = Files.createDirectories(tmp.resolve("locked"))
    Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("r-xr-xr-x"))
    try {
      // Whoever may write everywhere is not held by this.
      assumeTrue(!Files.isWritable(folder))
      assertEquals(PlanSaved.NotSaved(PLAN_NOT_WRITABLE), savePlan(folder, "2026-11-28-links.md", "x"))
      assertEquals(PlanSaved.NotSaved(PLAN_NOT_WRITABLE), savePlanNamed(folder, day, "Links", "x"))
    }
    finally {
      Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwxr-xr-x"))
    }
    assertTrue(Files.list(folder).use { it.toList() }.isEmpty())
  }

  @Test
  fun `what the conversation says of a saved plan, and of one that was not`() {
    assertEquals("The plan is saved as docs/plans/2026-11-28-links.md.", planSavedNotice(PlanSaved.Saved("docs/plans/2026-11-28-links.md")))
    assertEquals("The plan was not saved: $PLAN_LEAVES_FOLDER.", planSavedNotice(PlanSaved.NotSaved(PLAN_LEAVES_FOLDER)))
  }

  // --- Codex: a link put on the way between the look and the writing ------------------------------------------------

  @Test
  fun `a link put in the place of docs after the look and before the folders are made leads nothing outside`(@TempDir tmp: Path) {
    val folder = Files.createDirectories(tmp.resolve("work"))
    val outside = Files.createDirectories(tmp.resolve("outside"))
    val saved = savePlan(folder, "2026-11-28-links.md", "# Links\n", afterLook = { Files.createSymbolicLink(folder.resolve("docs"), outside) }, beforeWrite = null)
    assertTrue(saved is PlanSaved.NotSaved, "$saved")
    // Not even an empty folder is made there.
    assertEquals(emptyList<Path>(), Files.list(outside).use { it.toList() })
  }

  @Test
  fun `a link put in the place of docs when the folders are made and the file is not leads nothing outside, and says nothing is saved`(@TempDir tmp: Path) {
    val folder = Files.createDirectories(tmp.resolve("work"))
    val outside = Files.createDirectories(tmp.resolve("outside"))
    Files.createDirectories(outside.resolve("plans"))
    val saved = savePlan(folder, "2026-11-28-links.md", "# Links\n", afterLook = null, beforeWrite = {
      Files.move(folder.resolve("docs"), folder.resolve("docs-moved"))
      Files.createSymbolicLink(folder.resolve("docs"), outside)
    })
    assertEquals(PlanSaved.NotSaved(PLAN_LEAVES_FOLDER), saved)
    assertEquals(emptyList<Path>(), Files.list(outside.resolve("plans")).use { it.toList() })
    // And no file is left where the folder went: nothing says a plan is saved that is not at its place.
    assertEquals(emptyList<Path>(), Files.list(folder.resolve("docs-moved/plans")).use { it.toList() })
  }

  @Test
  fun `a link put at the name of the plans folder itself is not written through either`(@TempDir tmp: Path) {
    val folder = Files.createDirectories(tmp.resolve("work"))
    val outside = Files.createDirectories(tmp.resolve("outside"))
    Files.createDirectories(folder.resolve("docs"))
    val saved = savePlan(folder, "2026-11-28-links.md", "# Links\n", afterLook = { Files.createSymbolicLink(folder.resolve("docs/plans"), outside) }, beforeWrite = null)
    assertTrue(saved is PlanSaved.NotSaved, "$saved")
    assertEquals(emptyList<Path>(), Files.list(outside).use { it.toList() })
  }
}
