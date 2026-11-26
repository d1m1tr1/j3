package j3.threads

import j3.withTempHome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.time.LocalDate

class ScratchTest {
  @Test
  fun `a scratch folder is made under the j3 home with the date and a short id`() = withTempHome { home ->
    val folder = Scratch.newFolder(LocalDate.of(2026, 11, 26), "0a1b2c3d-ffff-eeee")
    assertEquals(home.resolve("scratch/2026-11-26-0a1b2c3d"), folder)
    assertTrue(Files.isDirectory(folder))
  }

  @Test
  fun `a folder that already exists gets a number`() = withTempHome { home ->
    Scratch.newFolder(LocalDate.of(2026, 11, 26), "0a1b2c3d")
    assertEquals(home.resolve("scratch/2026-11-26-0a1b2c3d-2"), Scratch.newFolder(LocalDate.of(2026, 11, 26), "0a1b2c3d"))
  }

  @Test
  fun `only folders under the scratch folder are scratch`() = withTempHome { home ->
    assertTrue(Scratch.isScratch(home.resolve("scratch/2026-11-26-abc").toString()))
    assertTrue(Scratch.isScratch(home.resolve("scratch/x/../2026-11-26-abc").toString()))
    assertFalse(Scratch.isScratch(home.resolve("scratch").toString()))
    assertFalse(Scratch.isScratch(home.resolve("scratch-other/x").toString()))
    assertFalse(Scratch.isScratch(home.resolve("worktrees/repo/x").toString()))
    assertFalse(Scratch.isScratch("/x/repo"))
    assertFalse(Scratch.isScratch("relative/scratch/x"))
  }
}
