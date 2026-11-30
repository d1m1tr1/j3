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

  // --- Task Y: no writing by a path, the open folder compared before a byte is written, what could not be cleaned up ---

  @Test
  fun `where a file cannot be made in a folder held open, nothing is written and the notice says so`(@TempDir tmp: Path) {
    val folder = Files.createDirectories(tmp.resolve("work"))
    // As a system gives it that cannot make a file in a folder it holds open.
    val plain = PlanSeams(open = { path ->
      val real = Files.newDirectoryStream(path)
      object : java.nio.file.DirectoryStream<Path> {
        override fun iterator(): MutableIterator<Path> = real.iterator()
        override fun close() = real.close()
      }
    })
    assertEquals(PlanSaved.NotSaved(PLAN_NOT_HERE), savePlan(folder, "2026-11-28-links.md", "# Links\n", plain))
    // Not a folder, not a file: there is no second way of writing.
    assertEquals(emptyList<Path>(), Files.list(folder).use { it.toList() })
    assertEquals("The plan could not be saved here.", planSavedNotice(PlanSaved.NotSaved(PLAN_NOT_HERE)))
  }

  @Test
  fun `a plans folder that was moved before the writing gets no file at all, not one that is taken away again`(@TempDir tmp: Path) {
    val folder = Files.createDirectories(tmp.resolve("work"))
    val deleted = ArrayList<String>()
    val saved = savePlan(folder, "2026-11-28-links.md", "# Links\n", PlanSeams(
      beforeWrite = { Files.move(folder.resolve("docs"), folder.resolve("docs-moved")) },
      delete = { open, file -> deleted += file.toString(); open.deleteFile(file) },
    ))
    assertEquals(PlanSaved.NotSaved(PLAN_LEAVES_FOLDER), saved)
    // Nothing was made, so nothing had to be taken away.
    assertEquals(emptyList<String>(), deleted)
    assertEquals(emptyList<Path>(), Files.list(folder.resolve("docs-moved/plans")).use { it.toList() })
  }

  @Test
  fun `a folder put in the place of the plans folder before the writing is not the one that is open, and nothing is written`(@TempDir tmp: Path) {
    val folder = Files.createDirectories(tmp.resolve("work"))
    val deleted = ArrayList<String>()
    val saved = savePlan(folder, "2026-11-28-links.md", "# Links\n", PlanSeams(
      beforeWrite = {
        Files.move(folder.resolve("docs/plans"), folder.resolve("plans-moved"))
        Files.createDirectories(folder.resolve("docs/plans"))
      },
      delete = { open, file -> deleted += file.toString(); open.deleteFile(file) },
    ))
    assertEquals(PlanSaved.NotSaved(PLAN_LEAVES_FOLDER), saved)
    assertEquals(emptyList<String>(), deleted)
    assertEquals(emptyList<Path>(), Files.list(folder.resolve("plans-moved")).use { it.toList() })
    assertEquals(emptyList<Path>(), Files.list(folder.resolve("docs/plans")).use { it.toList() })
  }

  @Test
  fun `a file that could not be taken away again is named in what is said`(@TempDir tmp: Path) {
    val folder = Files.createDirectories(tmp.resolve("work"))
    // Moved in the moment that is left open, after the comparison: the file is made where the folder went.
    val saved = savePlan(folder, "2026-11-28-links.md", "# Links\n", PlanSeams(
      afterCheck = { Files.move(folder.resolve("docs"), folder.resolve("docs-moved")) },
      delete = { _, _ -> throw java.io.IOException("refused") },
    ))
    assertEquals(PlanSaved.NotSaved("$PLAN_LEAVES_FOLDER, and the file 2026-11-28-links.md it made could not be taken away again"), saved)
    assertEquals("The plan was not saved: $PLAN_LEAVES_FOLDER, and the file 2026-11-28-links.md it made could not be taken away again.", planSavedNotice(saved))
    // Taken away as before when the disk lets it.
    val other = Files.createDirectories(tmp.resolve("other"))
    assertEquals(PlanSaved.NotSaved(PLAN_LEAVES_FOLDER), savePlan(other, "2026-11-28-links.md", "# Links\n", PlanSeams(afterCheck = { Files.move(other.resolve("docs"), other.resolve("docs-moved")) })))
    assertEquals(emptyList<Path>(), Files.list(other.resolve("docs-moved/plans")).use { it.toList() })
  }

  @Test
  fun `a plan that could not be written whole leaves no half file`(@TempDir tmp: Path) {
    val folder = Files.createDirectories(tmp.resolve("work"))
    val saved = savePlan(folder, "2026-11-28-links.md", "# Links\n", PlanSeams(write = { out, bytes -> out.write(bytes, 0, 3); out.flush(); throw java.io.IOException("disk full") }))
    assertEquals(PlanSaved.NotSaved(PLAN_NOT_WRITABLE), saved)
    assertEquals(emptyList<Path>(), Files.list(folder.resolve("docs/plans")).use { it.toList() })
    // And one that could not be taken away either is named.
    val kept = savePlan(folder, "2026-11-28-other.md", "# Links\n", PlanSeams(write = { _, _ -> throw java.io.IOException("disk full") }, delete = { _, _ -> throw java.io.IOException("refused") }))
    assertEquals(PlanSaved.NotSaved("$PLAN_NOT_WRITABLE, and the file 2026-11-28-other.md it made could not be taken away again"), kept)
  }

  @Test
  fun `a folder put in the place of the thread's folder after the look is not the folder that was looked at`(@TempDir tmp: Path) {
    val folder = Files.createDirectories(tmp.resolve("work"))
    val saved = savePlan(folder, "2026-11-28-links.md", "# Links\n", afterLook = {
      Files.move(folder, tmp.resolve("work-moved"))
      Files.createDirectories(folder)
    }, beforeWrite = null)
    assertEquals(PlanSaved.NotSaved(PLAN_LEAVES_FOLDER), saved)
    assertEquals(emptyList<Path>(), Files.list(folder).use { it.toList() })
    assertEquals(emptyList<Path>(), Files.list(tmp.resolve("work-moved")).use { it.toList() })
  }

  // --- Codex on Task Y ------------------------------------------------------------------------------------------

  @Test
  fun `a step moved out with a link put in its place while the names are looked at gets no file`(@TempDir tmp: Path) {
    val folder = Files.createDirectories(tmp.resolve("work"))
    val outside = Files.createDirectories(tmp.resolve("outside"))
    val deleted = ArrayList<String>()
    val saved = savePlan(folder, "2026-11-28-links.md", "# Links\n", PlanSeams(
      // `docs` was found to be the folder held open; now it goes outside, and a link to where it went stands in its place.
      duringCheck = { step ->
        if (step == "docs") {
          Files.move(folder.resolve("docs"), outside.resolve("docs"))
          Files.createSymbolicLink(folder.resolve("docs"), outside.resolve("docs"))
        }
      },
      delete = { open, file -> deleted += file.toString(); open.deleteFile(file) },
    ))
    assertEquals(PlanSaved.NotSaved(PLAN_LEAVES_FOLDER), saved)
    // Not made and taken away again: never made.
    assertEquals(emptyList<String>(), deleted)
    assertEquals(emptyList<Path>(), Files.list(outside.resolve("docs/plans")).use { it.toList() })
  }

  @Test
  fun `a system whose own calls for an open folder do not load says the plan could not be saved here`(@TempDir tmp: Path) {
    val folder = Files.createDirectories(tmp.resolve("work"))
    j3.checkpoints.NativeFolders.notLoaded = true
    try {
      assertEquals(PlanSaved.NotSaved(PLAN_NOT_HERE), savePlan(folder, "2026-11-28-links.md", "# Links\n"))
    }
    finally {
      j3.checkpoints.NativeFolders.notLoaded = false
    }
    assertEquals(emptyList<Path>(), Files.list(folder).use { it.toList() })
  }
}
