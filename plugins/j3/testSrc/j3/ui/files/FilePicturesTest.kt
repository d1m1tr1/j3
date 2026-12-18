package j3.ui.files

import j3.ui.contrast
import j3.ui.kit.KitColor
import j3.ui.right.FilesGround
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Part 40, Task 8: a picture for each type of file. */
class FilePicturesTest {
  private fun ship(name: String) = FilePicture.Ship(name)

  @Test
  fun `the names of the board have the board's pictures`() {
    assertEquals(FilePicture.Letters("GO"), filePicture("book.go"))
    assertEquals(KitColor.AccentText, LettersIcon.INK)
    assertEquals(FilePicture.Letters("K"), filePicture("Feed.kt"))
    assertEquals(FilePicture.Letters("K"), filePicture("build.gradle.kts"))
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
    assertEquals(FilePicture.Letters("PY"), filePicture("main.py"))
    assertEquals(FilePicture.Letters("RS"), filePicture("lib.rs"))
    assertEquals(FilePicture.Letters("RB"), filePicture("app.rb"))
    assertEquals(FilePicture.Letters("PHP"), filePicture("index.php"))
  }

  @Test
  fun `each picture of the table is a file of the icon set that ships with the app`() {
    val loader = javaClass.classLoader
    for (name in SHIPPED_PICTURES) assertNotNull(loader.getResource("expui/fileTypes/$name.svg"), name)
  }

  @Test
  fun `file type icons have graphical contrast on every tree ground in both themes`() {
    for (ground in FilesGround.entries) for (dark in listOf(false, true)) {
      val ratio = contrast(LettersIcon.INK.of(dark), ground.token.of(dark))
      assertTrue(ratio >= 3.0, "$ground, dark=$dark: $ratio")
    }
  }

  @Test
  fun `letters stay inside their square of 16, also three of them`() {
    for (picture in listOf(FilePicture.Letters("PHP"), FilePicture.Letters("GO"), FilePicture.Letters("K"))) {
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
