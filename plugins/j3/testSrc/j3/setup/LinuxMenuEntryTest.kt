package j3.setup

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class LinuxMenuEntryTest {
  @TempDir lateinit var root: Path

  private val data get() = root.resolve("share")
  private val note get() = root.resolve("home/menu-entry.txt")
  private val file get() = data.resolve("applications/j3.desktop")

  private fun app(name: String): Path {
    val bin = Files.createDirectories(root.resolve(name).resolve("bin"))
    Files.writeString(bin.resolve("j3"), "")
    Files.writeString(bin.resolve("j3.svg"), "<svg/>")
    return bin.parent
  }

  private fun write(app: Path) = LinuxMenuEntry(app, data, note).write()

  @Test
  fun `the first start writes the entry`() {
    val app = app("j3")
    assertTrue(write(app))
    val lines = Files.readAllLines(file)
    assertEquals("[Desktop Entry]", lines.first())
    assertTrue("Name=j3" in lines)
    assertTrue("Exec=\"$app/bin/j3\"" in lines, lines.toString())
    assertTrue("Icon=$app/bin/j3.svg" in lines)
    assertTrue("StartupWMClass=j3" in lines)
  }

  @Test
  fun `the next start leaves it, also when the user changed or deleted it`() {
    val app = app("j3")
    write(app)
    Files.writeString(file, Files.readString(file) + "Hidden=true\n")
    assertFalse(write(app))
    assertTrue(Files.readString(file).endsWith("Hidden=true\n"))
    Files.delete(file)
    assertFalse(write(app))
    assertFalse(Files.exists(file))
  }

  @Test
  fun `a j3 in another folder renews its own entry`() {
    write(app("old"))
    val new = app("new")
    assertTrue(write(new))
    assertTrue("$new/bin/j3" in Files.readString(file))
  }

  @Test
  fun `an entry that j3 did not write stays`() {
    Files.createDirectories(file.parent)
    Files.writeString(file, "[Desktop Entry]\nName=mine\n")
    assertFalse(write(app("j3")))
    assertEquals("[Desktop Entry]\nName=mine\n", Files.readString(file))
  }

  @Test
  fun `a link in the place of the entry is not followed`() {
    Files.createDirectories(file.parent)
    val other = Files.writeString(root.resolve("other"), "$MENU_ENTRY_MARK\n")
    Files.createSymbolicLink(file, other)
    assertFalse(write(app("j3")))
    assertEquals("$MENU_ENTRY_MARK\n", Files.readString(other))
  }

  @Test
  fun `no entry without the program or its icon`() {
    assertFalse(write(Files.createDirectories(root.resolve("sources"))))
    assertFalse(Files.exists(file))
  }

  @Test
  fun `a path is written so that the desktop reads it back`() {
    assertEquals("\"/a b/50%%/j3\"", execValue("/a b/50%/j3"))
    // Once for the quotes of a command, once for the value itself.
    assertEquals("\"/a\\\\\$b/\\\\`c/\\\\\"d/\\\\\\\\e\"", execValue("/a\$b/`c/\"d/\\e"))
  }

  @Test
  fun `a path with a line break gets no entry`() {
    assertFalse(write(app("a\nb")))
  }

  @Test
  fun `the data folder is the one that the system names`() {
    assertEquals(Path.of("/x/data"), dataFolder("/x/data", "/home/u"))
    assertEquals(Path.of("/home/u/.local/share"), dataFolder(null, "/home/u"))
    assertEquals(Path.of("/home/u/.local/share"), dataFolder("", "/home/u"))
    assertEquals(Path.of("/home/u/.local/share"), dataFolder("relative", "/home/u"))
  }
}
