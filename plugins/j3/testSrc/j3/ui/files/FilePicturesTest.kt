package j3.ui.files

import j3.ui.J3Palette
import j3.ui.contrast
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Part 40, Task 8: a picture for each type of file. */
class FilePicturesTest {
  private fun ship(name: String) = FilePicture.Ship(name)

  @Test
  fun `the names of the board have the board's pictures`() {
    assertEquals(FilePicture.Letters("GO", J3Palette.goLetters), filePicture("book.go"))
    assertEquals(0x1E88A8 to 0x5FC3DE, J3Palette.goLetters.light to J3Palette.goLetters.dark)
    assertEquals(FilePicture.Letters("K", J3Palette.kotlinLetters), filePicture("Feed.kt"))
    assertEquals(FilePicture.Letters("K", J3Palette.kotlinLetters), filePicture("build.gradle.kts"))
    assertEquals(0x7B4FD6 to 0xB196F5, J3Palette.kotlinLetters.light to J3Palette.kotlinLetters.dark)
    assertEquals(ship("gradle"), filePicture("build.gradle"))
    assertEquals(ship("markdown"), filePicture("plan.md"))
    assertEquals(ship("image"), filePicture("screen.png"))
    assertEquals(ship("ignored"), filePicture(".gitignore"))
    assertEquals(ship("docker"), filePicture("Dockerfile"))
    assertEquals(ship("docker"), filePicture("Dockerfile.dev"))
    assertEquals(ship("json"), filePicture("config.json"))
    assertEquals(ship("yaml"), filePicture("deploy.yml"))
    assertEquals(ship("sql"), filePicture("schema.sql"))
    assertEquals(ship("shell"), filePicture("build.sh"))
    assertEquals(ship("text"), filePicture("LICENSE"))
  }

  @Test
  fun `a whole name has its picture first, then the longest ending`() {
    assertEquals(ship("shell"), filePicture("Makefile"))
    assertEquals(ship("jenkins"), filePicture("Jenkinsfile"))
    assertEquals(ship("editorConfig"), filePicture(".editorconfig"))
    assertEquals(ship("bazel"), filePicture("BUILD.bazel"))
    assertEquals(ship("ignored"), filePicture(".dockerignore"))
    assertEquals(ship("text"), filePicture("README"))
    val endings = mapOf(
      "ts" to "typeScript", "tsx" to "typeScript", "js" to "javaScript", "jsx" to "javaScript", "css" to "css", "scss" to "css", "html" to "html",
      "xml" to "xml", "toml" to "toml", "csv" to "csv", "java" to "java", "c" to "c", "h" to "h", "cpp" to "cpp", "cs" to "Csharp", "swift" to "swiftLang",
      "vue" to "vue", "tf" to "terraform", "ipynb" to "jupyter", "properties" to "properties", "zip" to "archive", "ttf" to "font", "patch" to "patch",
    )
    for ((ending, picture) in endings) assertEquals(ship(picture), filePicture("a.$ending"), ending)
    // The longest ending wins: a `.d.ts` is still TypeScript, a `.tar.gz` an archive.
    assertEquals(ship("archive"), filePicture("a.tar.gz"))
  }

  @Test
  fun `capitals do not count, and a name with no known type has the plain page`() {
    assertEquals(ship("markdown"), filePicture("README.MD"))
    assertEquals(ship("docker"), filePicture("dockerfile"))
    for (name in listOf("a.", ".env", "x.unknown", "")) assertEquals(ship("anyType"), filePicture(name), name)
  }

  @Test
  fun `Python, Rust, Ruby and PHP have coloured letters too`() {
    assertEquals(FilePicture.Letters("PY", J3Palette.pythonLetters), filePicture("main.py"))
    assertEquals(FilePicture.Letters("RS", J3Palette.rustLetters), filePicture("lib.rs"))
    assertEquals(FilePicture.Letters("RB", J3Palette.rubyLetters), filePicture("app.rb"))
    assertEquals(FilePicture.Letters("PHP", J3Palette.phpLetters), filePicture("index.php"))
  }

  @Test
  fun `each picture of the table is a file of the icon set that ships with the app`() {
    val loader = javaClass.classLoader
    for (name in SHIPPED_PICTURES) assertNotNull(loader.getResource("expui/fileTypes/$name.svg"), name)
  }

  @Test
  fun `letters read on the panel, on the picked ground and on a test row, in both themes`() {
    val grounds = mapOf("panel" to J3Palette.filesPanel, "picked" to J3Palette.filesPicked, "test" to J3Palette.filesTest)
    val letters = mapOf("GO" to J3Palette.goLetters, "K" to J3Palette.kotlinLetters, "PY" to J3Palette.pythonLetters, "RS" to J3Palette.rustLetters,
                        "RB" to J3Palette.rubyLetters, "PHP" to J3Palette.phpLetters)
    for ((text, shade) in letters) for ((name, ground) in grounds) {
      // The board's two at 3 to 1, as a picture; the four the board does not draw at 4.5 to 1, as text.
      val least = if (text == "GO" || text == "K") 3.0 else 4.5
      assertTrue(contrast(shade.light, ground.light) >= least, "$text on $name, light: ${contrast(shade.light, ground.light)}")
      assertTrue(contrast(shade.dark, ground.dark) >= least, "$text on $name, dark: ${contrast(shade.dark, ground.dark)}")
    }
  }

  @Test
  fun `letters stay inside their square of 16, also three of them`() {
    for (picture in listOf(FilePicture.Letters("PHP", J3Palette.phpLetters), FilePicture.Letters("GO", J3Palette.goLetters), FilePicture.Letters("K", J3Palette.kotlinLetters))) {
      val icon = LettersIcon(picture)
      // Painted 16 in from the left of a wider picture: no ink may fall outside the icon's own square.
      val image = java.awt.image.BufferedImage(icon.iconWidth + 32, icon.iconHeight, java.awt.image.BufferedImage.TYPE_INT_ARGB)
      val g = image.createGraphics()
      icon.paintIcon(null, g, 16, 0)
      g.dispose()
      val inked = (0 until image.width).filter { x -> (0 until image.height).any { y -> image.getRGB(x, y) ushr 24 != 0 } }
      assertTrue(inked.isNotEmpty(), picture.text)
      assertTrue(inked.first() >= 16 && inked.last() < 16 + icon.iconWidth, "${picture.text}: ink from ${inked.first()} to ${inked.last()}")
    }
  }
}
