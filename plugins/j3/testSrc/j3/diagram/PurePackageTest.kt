package j3.diagram

import j3.ui.kit.j3PluginFolder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import kotlin.io.path.name
import kotlin.io.path.readLines

/** `j3.diagram` is pure Kotlin: it draws nothing itself, and its readers use no regular expression. */
class PurePackageTest {
  private val forbidden = listOf("import androidx.compose", "import javax.swing", "import java.awt", "import com.intellij", "import org.jetbrains.jewel")

  @Test
  fun `no source of the package imports a UI or the platform, and none makes a regular expression`() {
    val plugin = j3PluginFolder()
    assertNotNull(plugin, "the folder plugins/j3 is not found from the test's folder")
    val folder = plugin!!.resolve("src/j3/diagram").toRealPath()
    val files = Files.walk(folder).use { all -> all.filter { it.name.endsWith(".kt") && Files.isRegularFile(it) }.toList() }
    assertTrue(files.isNotEmpty(), "no source in $folder")
    val problems = ArrayList<String>()
    for (file in files) {
      for ((index, line) in file.readLines().withIndex()) {
        val trimmed = line.trimStart()
        if (forbidden.any { trimmed.startsWith(it) }) problems.add("${folder.relativize(file)}:${index + 1}: $trimmed")
        if ("Regex(" in line || ".toRegex(" in line) problems.add("${folder.relativize(file)}:${index + 1}: $trimmed")
      }
    }
    assertEquals(emptyList<String>(), problems)
  }
}
