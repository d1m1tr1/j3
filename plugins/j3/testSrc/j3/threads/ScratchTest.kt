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
  fun `a link under the scratch folder to somewhere else is not scratch`() = withTempHome { home ->
    val project = Files.createDirectories(home.resolve("elsewhere/project"))
    Files.createDirectories(home.resolve("scratch"))
    val link = Files.createSymbolicLink(home.resolve("scratch/looks-scratch"), project)
    assertFalse(Scratch.isScratch(link.toString()))
  }

  @Test
  fun `a scratch folder named through another spelling of the home is still scratch`() = withTempHome { home ->
    val folder = Scratch.newFolder(LocalDate.of(2026, 11, 26), "abcdefgh")
    val alias = Files.createSymbolicLink(home.resolveSibling(home.fileName.toString() + "-alias"), home)
    try {
      assertTrue(Scratch.isScratch(alias.resolve("scratch").resolve(folder.fileName).toString()))
    }
    finally {
      Files.delete(alias)
    }
  }

  @Test
  fun `deleting a scratch folder does not follow links out of it`() = withTempHome { home ->
    val outside = Files.createDirectories(home.resolve("elsewhere"))
    Files.writeString(outside.resolve("keep.txt"), "keep")
    val folder = Scratch.newFolder(LocalDate.of(2026, 11, 26), "abcdefgh")
    Files.writeString(folder.resolve("a.txt"), "x")
    Files.createDirectories(folder.resolve("sub"))
    Files.createSymbolicLink(folder.resolve("sub/link"), outside)
    assertTrue(Scratch.delete(folder.toString()))
    assertFalse(Files.exists(folder))
    assertEquals("keep", Files.readString(outside.resolve("keep.txt")))
  }

  @Test
  fun `only a scratch folder itself can be deleted this way`() = withTempHome { home ->
    val outside = Files.createDirectories(home.resolve("elsewhere"))
    Files.createDirectories(home.resolve("scratch"))
    val link = Files.createSymbolicLink(home.resolve("scratch/link"), outside)
    val nested = Files.createDirectories(Scratch.newFolder(LocalDate.of(2026, 11, 26), "abcdefgh").resolve("deep"))
    assertFalse(Scratch.delete(outside.toString()))
    assertFalse(Scratch.delete(link.toString()))
    assertFalse(Scratch.delete(home.resolve("scratch").toString()))
    assertFalse(Scratch.delete(nested.toString()))
    assertTrue(Files.isDirectory(outside) && Files.isDirectory(nested))
  }

  @Test
  fun `only folders under the scratch folder are scratch`() = withTempHome { home ->
    assertTrue(Scratch.isScratch(home.resolve("scratch/2026-11-26-abc").toString()))
    // Where ".." leads depends on links; such a spelling is not taken for a scratch folder.
    assertFalse(Scratch.isScratch(home.resolve("scratch/x/../2026-11-26-abc").toString()))
    assertFalse(Scratch.isScratch(home.resolve("scratch").toString()))
    assertFalse(Scratch.isScratch(home.resolve("scratch-other/x").toString()))
    assertFalse(Scratch.isScratch(home.resolve("worktrees/repo/x").toString()))
    assertFalse(Scratch.isScratch("/x/repo"))
    assertFalse(Scratch.isScratch("relative/scratch/x"))
  }

  @Test
  fun `j3's own workspace folder and what is in it are no project`() = withTempHome { home ->
    val workspace = Files.createDirectories(home.resolve("workspace"))
    assertTrue(Scratch.isScratch(workspace.toString()))
    assertTrue(Scratch.isScratch("$workspace/"))
    assertTrue(Scratch.isScratch(workspace.resolve("notes").toString()))
    assertFalse(Scratch.isScratch(home.resolve("workspace-of-mine").toString()))
    // Never deleted as a scratch folder is.
    assertFalse(Scratch.delete(workspace.toString()))
    assertTrue(Files.isDirectory(workspace))
  }
}
