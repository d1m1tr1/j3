package j3

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.DataInputStream
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.isRegularFile
import kotlin.io.path.readBytes
import kotlin.io.path.readText

class BrandingTest {
  @Test
  fun `the names of other products are found in any case, IDEA and Rebased only as those words`() {
    assertEquals(listOf("IntelliJ", "IDEA"), foreignNames("Welcome to IntelliJ IDEA"))
    assertEquals(listOf("IntelliJ"), foreignNames("the intellij platform"))
    assertEquals(listOf("JetBrains"), foreignNames("supported in other JetBrains IDEs"))
    assertEquals(listOf("JetBrains"), foreignNames("https://www.jetbrains.com/help"))
    assertEquals(listOf("Rebased"), foreignNames("Rebased 2026.1"))
    assertEquals(listOf("Rebased"), foreignNames("https://github.com/detachhead/rebased"))
    assertEquals(emptyList<String>(), foreignNames("The branch was rebased onto main. A good idea, an IDE, ideas."))
    assertEquals(emptyList<String>(), foreignNames("j3: a desk for coding agents"))
  }

  /** The one place where j3 names the platform: the line of the About page that says what j3 is built on. */
  private val attribution = "IntelliJ Platform, Compose Multiplatform and Jewel (Apache License 2.0), Agent Client Protocol Kotlin SDK (Apache License 2.0)."

  /** Every file j3 is made of, as it is packed: its classes and its resources. Found from one class and one resource of j3. */
  private fun <T> j3Files(use: (List<Path>) -> T): T {
    val marks = listOf("/j3/J3Paths.class", "/themes/j3Dark.theme.json").map { J3Paths::class.java.getResource(it)!!.toString() to it }
    val opened = ArrayList<java.nio.file.FileSystem>()
    try {
      val roots = marks.map { (address, mark) ->
        if (address.startsWith("jar:")) FileSystems.newFileSystem(Path.of(java.net.URI(address.removePrefix("jar:").substringBefore("!/")))).also { opened += it }.getPath("/")
        else Path.of(java.net.URI(address.removeSuffix(mark)))
      }
      return use(roots.distinctBy { it.toUri() }.flatMap { root -> Files.walk(root).use { paths -> paths.filter { it.isRegularFile() }.toList() } })
    }
    finally {
      opened.forEach { it.close() }
    }
  }

  /** The texts a class file holds: what the code writes in quotes, and the names it uses. */
  private fun texts(classFile: ByteArray): List<String> {
    val input = DataInputStream(classFile.inputStream())
    input.skipBytes(8)
    val count = input.readUnsignedShort()
    val texts = ArrayList<String>()
    var index = 1
    while (index < count) {
      when (val tag = input.readUnsignedByte()) {
        1 -> texts += input.readUTF()
        3, 4, 9, 10, 11, 12, 17, 18 -> input.skipBytes(4)
        5, 6 -> { input.skipBytes(8); index++ }
        7, 8, 16, 19, 20 -> input.skipBytes(2)
        15 -> input.skipBytes(3)
        else -> error("unknown entry $tag in a class file")
      }
      index++
    }
    return texts
  }

  @Test
  fun `nothing j3 says to its user names IntelliJ, IDEA, JetBrains or Rebased, but the line that says what j3 is built on`() {
    val found = j3Files { files ->
      assertTrue(files.any { it.toString().endsWith("META-INF/plugin.xml") && "<id>j3</id>" in it.readText() }) { "j3's plugin.xml was not found" }
      assertTrue(files.count { it.extension == "class" } > 100) { "j3's classes were not found" }
      files.flatMap { file ->
        val said: List<String> = when {
          // What is said to a person has words with spaces between them. The names of classes and packages have none.
          // The compiler's own texts are not said to anyone: its map of the lines of a file, and its message for a failed cast, which names a class.
          file.extension == "class" -> texts(file.readBytes()).filter { ' ' in it.trim() && !it.startsWith("SMAP\n") && !it.startsWith("null cannot be cast to non-null type ") }
          // Of the plugin's declaration, what the app shows: names, descriptions and the texts of actions.
          file.toString().endsWith("META-INF/plugin.xml") ->
            Regex("(?:\\b(?:text|description|displayName)=\"([^\"]*)\")|<(?:name|vendor|description)>(.*?)</", RegexOption.DOT_MATCHES_ALL)
              .findAll(file.readText()).map { it.groupValues[1] + it.groupValues[2] }.toList()
          file.extension in setOf("json", "svg", "properties", "txt", "html", "md") -> listOf(file.readText())
          else -> emptyList()
        }
        said.filter { it != attribution && foreignNames(it).isNotEmpty() }.map { "${file.fileName}: ${it.take(160)}" }
      }.distinct()
    }
    assertEquals(emptyList<String>(), found)
  }

  @Test
  fun `the names j3 gives to actions of the platform carry no name of another product`() {
    val names = j3.ui.J3_ACTION_NAMES.values + j3.ui.J3_ACTION_DESCRIPTIONS.values
    assertEquals(emptyList<String>(), names.filter { foreignNames(it).isNotEmpty() })
  }
}
