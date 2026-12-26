package j3

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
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

  /**
   * Every file j3 is made of, as it is packed: its classes and its resources. Found from one class and one resource
   * of j3. Each with its place from the top of what is packed, written with `/`: `j3/BrandingKt.class`.
   */
  private fun <T> j3Files(use: (List<Pair<String, Path>>) -> T): T {
    val marks = listOf("/j3/J3Paths.class", "/themes/j3Dark.theme.json").map { J3Paths::class.java.getResource(it)!!.toString() to it }
    val opened = ArrayList<java.nio.file.FileSystem>()
    try {
      val roots = marks.map { (address, mark) ->
        if (address.startsWith("jar:")) FileSystems.newFileSystem(Path.of(java.net.URI(address.removePrefix("jar:").substringBefore("!/")))).also { opened += it }.getPath("/")
        else Path.of(java.net.URI(address.removeSuffix(mark)))
      }
      return use(roots.distinctBy { it.toUri() }.flatMap { root ->
        Files.walk(root).use { paths -> paths.filter { it.isRegularFile() }.toList() }.map { root.relativize(it).joinToString("/") to it }
      })
    }
    finally {
      opened.forEach { it.close() }
    }
  }

  /** The texts the code of a class file writes in quotes. The names of classes, members and types are other entries, and are not read. */
  private fun literals(classFile: ByteArray): List<String> {
    val input = DataInputStream(classFile.inputStream())
    input.skipBytes(8)
    val count = input.readUnsignedShort()
    val texts = HashMap<Int, String>()
    val quoted = ArrayList<Int>()
    var index = 1
    while (index < count) {
      when (val tag = input.readUnsignedByte()) {
        1 -> texts[index] = input.readUTF()
        8 -> quoted += input.readUnsignedShort()
        3, 4, 9, 10, 11, 12, 17, 18 -> input.skipBytes(4)
        5, 6 -> { input.skipBytes(8); index++ }
        7, 16, 19, 20 -> input.skipBytes(2)
        15 -> input.skipBytes(3)
        else -> error("unknown entry $tag in a class file")
      }
      index++
    }
    return quoted.mapNotNull { texts[it] }
  }

  /** The class that looks for the four names, and so writes them; and the class that writes the line of the About page. */
  private val namesClass = "j3/BrandingKt.class"
  private val aboutClass = "j3/settings/SettingsPagesKt.class"

  /** The class that greets an adapter with a key of the adapter's own, which has one of the names (#30). */
  private val greetingClass = "j3/agents/acp/SessionReaderKt.class"

  // Kotlin includes the module name in a reference to an internal function.
  private val internalReference = Regex("""\w+\x24intellij_j3\((?:\[*(?:[BCDFIJSZ]|L[\w$/]+;))*\)(?:V|\[*(?:[BCDFIJSZ]|L[\w$/]+;))""")

  /**
   * A text of the code that is a name of the platform's, not something said to a person: the name of a class, a
   * package, a module or a setting, written without a space, or one of the two ids listed here. The four names
   * themselves are let through in [namesClass] only ([classFile] is the place of the class from the top of what is packed).
   */
  private fun isPlatformName(text: String, classFile: String): Boolean =
    // The four names as the search for them writes them.
    (text in setOf("IntelliJ", "JetBrains", "IDEA", "Rebased", "intellij", "jetbrains", "\\bIDEA\\b", "\\bRebased\\b|detachhead") && classFile == namesClass) ||
    // The key alone, as it goes to the adapter.
    (text == "jetbrains" && classFile == greetingClass) ||
    // The ids the platform gave to a theme and to an action.
    text in setOf("JetBrainsHighContrastTheme", "Help.JetBrainsTV") ||
    // What the compiler writes for a piece of code handed on: its name and the kinds of what it takes.
    (text.none { it.isWhitespace() } && "Lcom/intellij/" in text) ||
    internalReference.matches(text) ||
    // The platform's packages, each written whole with its dots: the Python and JSON plugins are in `com.jetbrains`, Markdown and others in `org.intellij`.
    Regex("(com\\.intellij|org\\.jetbrains|com\\.jetbrains|org\\.intellij)[.\\w$-]*|intellij\\.[.\\w$-]+").matches(text) ||
    text.startsWith("null cannot be cast to non-null type ")

  /** The texts among [texts] of the class at [classFile] that name another product to a person. */
  private fun namedByClass(classFile: String, texts: List<String>): List<String> =
    texts.filter { !isPlatformName(it, classFile) && !(it == attribution && classFile == aboutClass) }.filter { foreignNames(it).isNotEmpty() }

  @Test
  fun onlyACompleteInternalFunctionReferenceIsMetadata() {
    val signature = "answerDecision\$intellij_j3(Lj3/threads/ThreadDecision;Ljava/lang/String;Lkotlin/coroutines/Continuation;)Ljava/lang/Object;"
    val shown = listOf("Open $signature", "answerDecision\$intellij_j3", "answerDecision\$intellij_j3(IDEA)V")
    assertEquals(shown, namedByClass("j3/ui/chat/ChatViewKt.class", shown + signature))
  }

  @Test
  fun `the four names are let through in the class that looks for them, and reported in any other class`() {
    val names = listOf("IntelliJ", "JetBrains", "IDEA", "Rebased", "intellij", "jetbrains")
    assertEquals(emptyList<String>(), namedByClass("j3/BrandingKt.class", names))
    assertEquals(names, namedByClass("j3/ui/TitleBarKt.class", names))
    assertEquals(names, namedByClass("j3/BrandingKt2.class", names))
    // A class of the same name in another package is another class.
    assertEquals(names, namedByClass("other/j3/BrandingKt.class", names))
    assertEquals(names, namedByClass("j3/ui/j3/BrandingKt.class", names))
    assertEquals(listOf("JetBrains"), namedByClass("j3/ui/chat/ComposerKt.class", listOf("JetBrains", "com.intellij.openapi.Project", "JetBrainsHighContrastTheme")))
    // The key of an adapter is let through where it is sent, alone, and nowhere else.
    assertEquals(names - "jetbrains", namedByClass("j3/agents/acp/SessionReaderKt.class", names))
    assertEquals(listOf("jetbrains"), namedByClass("j3/agents/acp/SessionReader.class", listOf("jetbrains")))
    // A class of a bundled plugin, by its whole name, is a name of the platform's; the same words in a sentence are not.
    assertEquals(emptyList<String>(), namedByClass("j3/ui/QuietPlatformKt.class", listOf("com.jetbrains.python.packaging.management.PythonPackagesUpdater", "com.jetbrains.", "org.intellij.")))
    assertEquals(listOf("see com.jetbrains.python for more"), namedByClass("j3/ui/QuietPlatformKt.class", listOf("see com.jetbrains.python for more")))
    // The family of a font is a product's name like any other, in every class: no class asks the machine for one by that name.
    assertEquals(listOf("JetBrains Mono"), namedByClass("j3/code/ui/NavLookKt.class", listOf("JetBrains Mono")))
    assertEquals(listOf("JetBrains Mono"), namedByClass("j3/ui/chat/ComposerKt.class", listOf("JetBrains Mono")))
    // The line of the About page is let through where it is written, and nowhere else.
    assertEquals(emptyList<String>(), namedByClass("j3/settings/SettingsPagesKt.class", listOf(attribution)))
    assertEquals(listOf(attribution), namedByClass("j3/BrandingKt.class", listOf(attribution)))
    assertEquals(listOf(attribution), namedByClass("j3/settings/OtherSettingsPagesKt.class", listOf(attribution)))
    assertEquals(listOf(attribution), namedByClass("j3/SettingsPagesKt.class", listOf(attribution)))
  }

  @Test
  fun `nothing j3 says to its user names IntelliJ, IDEA, JetBrains or Rebased, but the line that says what j3 is built on`() {
    val found = j3Files { files ->
      assertTrue(files.any { (place, file) -> place == "META-INF/plugin.xml" && "<id>j3</id>" in file.readText() }) { "j3's plugin.xml was not found" }
      assertTrue(files.count { it.second.extension == "class" } > 100) { "j3's classes were not found" }
      assertTrue(files.any { it.first == namesClass } && files.any { it.first == aboutClass }) { "the two classes that may name the platform were not found" }
      files.flatMap { (place, file) ->
        val said: List<String> = when {
          file.extension == "class" -> namedByClass(place, literals(file.readBytes()))
          // Of the plugin's declaration, what the app shows: names, descriptions, the texts of actions and the names of tool windows.
          place == "META-INF/plugin.xml" -> shownByPluginXml(file.readText())
          // A grammar's rules are patterns that match code, never said to a person: of its body only its name is read.
          isGrammarBody(place) -> grammarName(file.readText())
          file.extension == "properties" -> java.util.Properties().apply { load(file.readText().reader()) }.values.map { it.toString() }
          file.extension in setOf("json", "svg", "txt", "html", "md", "xml") -> listOf(file.readText())
          else -> emptyList()
        }
        said.filter { foreignNames(it).isNotEmpty() }.map { "${file.fileName}: ${it.take(160)}" }
      }.distinct()
    }
    assertEquals(emptyList<String>(), found)
  }

  /** A grammar j3 ships, other than its bundle's package.json and its licence: `j3/grammars/scala/syntaxes/Scala.tmLanguage.json`. */
  private fun isGrammarBody(place: String): Boolean =
    place.startsWith("j3/grammars/") && place.endsWith(".json") && !place.endsWith("/package.json") && place.count { it == '/' } >= 3

  /** JSON as the TextMate plugin reads a grammar and a language configuration: with comments and trailing commas. */
  @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
  private val grammarJson = kotlinx.serialization.json.Json { isLenient = true; allowComments = true; allowTrailingComma = true }

  /** The name a grammar gives itself: the `name` of its top object; none when it gives none. */
  private fun grammarName(text: String): List<String> =
    listOfNotNull((grammarJson.parseToJsonElement(text) as? kotlinx.serialization.json.JsonObject)?.get("name")
                    ?.let { it as? kotlinx.serialization.json.JsonPrimitive }?.takeIf { it.isString }?.content)

  @Test
  fun `of a grammar only its name is read, and its bundle's package json and licence are read whole`() {
    assertTrue(isGrammarBody("j3/grammars/solidity/syntaxes/solidity.json"))
    assertTrue(isGrammarBody("j3/grammars/haskell/haskell-configuration.json"))
    assertFalse(isGrammarBody("j3/grammars/solidity/package.json"))
    assertFalse(isGrammarBody("j3/grammars/index.txt"))
    assertFalse(isGrammarBody("j3/grammars/csv/LICENSE"))
    assertFalse(isGrammarBody("themes/j3Dark.theme.json"))
    assertEquals(listOf("Scala"), grammarName("{ \"patterns\": [{\"name\": \"meta.bracket.scala\"}], \"name\": \"Scala\" }"))
    assertEquals(emptyList<String>(), grammarName("{ // brackets\n \"brackets\": [[\"{\", \"}\"],], }"))
    assertEquals(listOf("Solidity"), grammarName("{ \"fileTypes\": [\"sol\"], \"name\": \"Solidity\", \"patterns\": [{\"match\": \"IDEA\", \"name\": \"x\"}] }"))
  }

  /** What a plugin.xml shows to a person: the texts of its elements for names, and the attributes that are shown. */
  private fun shownByPluginXml(xml: String): List<String> {
    val document = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml.byteInputStream())
    val shown = ArrayList<String>()
    fun read(node: org.w3c.dom.Node) {
      if (node is org.w3c.dom.Element) {
        if (node.tagName in setOf("name", "vendor", "description")) shown += node.textContent
        for (attribute in listOf("text", "description", "displayName")) node.getAttribute(attribute).takeIf { it.isNotEmpty() }?.let { shown += it }
        if (node.tagName == "toolWindow") shown += node.getAttribute("id")
      }
      val children = node.childNodes
      for (n in 0 until children.length) read(children.item(n))
    }
    read(document.documentElement)
    return shown
  }

  @Test
  fun `what a plugin declaration shows is read whatever its quotes, and the name of a tool window with it`() {
    val shown = shownByPluginXml("<idea-plugin><name>a</name><actions><action id='x' text = 'IntelliJ &amp; co'/></actions><extensions><toolWindow id=\"Threads\"/></extensions></idea-plugin>")
    assertEquals(listOf("a", "IntelliJ & co", "Threads"), shown)
  }

  @Test
  fun `the names j3 gives to actions of the platform carry no name of another product`() {
    val names = j3.ui.J3_ACTION_NAMES.values + j3.ui.J3_ACTION_DESCRIPTIONS.values
    assertEquals(emptyList<String>(), names.filter { foreignNames(it).isNotEmpty() })
  }
}
