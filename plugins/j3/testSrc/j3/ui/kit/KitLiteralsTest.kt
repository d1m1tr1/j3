package j3.ui.kit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.isDirectory
import kotlin.io.path.readText

/** The kinds of literal that spec section 6 counts, in the order of the columns of the allow-list. */
internal val LITERAL_KINDS = listOf("dp", "sp", "em", "color", "shape", "swing")

/**
 * Kotlin source with comments, string literals and string templates' text removed; line breaks kept. A removed
 * character becomes a space, so that two tokens never join. The code of a template (`${x}`, `$x`) stays.
 */
internal fun stripCommentsAndStrings(source: String): String = Stripper(source).run()

private class Stripper(private val s: String) {
  private val out = StringBuilder(s.length)
  private var i = 0

  fun run(): String {
    code(inTemplate = false)
    return out.toString()
  }

  private fun drop(count: Int) {
    repeat(count) {
      if (i < s.length) {
        out.append(if (s[i] == '\n') '\n' else ' ')
        i++
      }
    }
  }

  private fun at(text: String): Boolean = s.startsWith(text, i)

  /** Code until the end, or in a template until its closing brace (which is dropped). */
  private fun code(inTemplate: Boolean) {
    var depth = 0
    while (i < s.length) {
      when {
        at("//") -> while (i < s.length && s[i] != '\n') drop(1)
        at("/*") -> blockComment()
        at("\"\"\"") -> rawString()
        s[i] == '"' -> string()
        s[i] == '\'' -> charLiteral()
        s[i] == '`' -> quotedName()
        inTemplate && s[i] == '{' -> { depth++; out.append('{'); i++ }
        inTemplate && s[i] == '}' -> {
          if (depth == 0) { drop(1); return }
          depth--; out.append('}'); i++
        }
        else -> { out.append(s[i]); i++ }
      }
    }
  }

  private fun blockComment() {
    var depth = 0
    while (i < s.length) {
      when {
        at("/*") -> { depth++; drop(2) }
        at("*/") -> { depth--; drop(2); if (depth == 0) return }
        else -> drop(1)
      }
    }
  }

  private fun template(): Boolean {
    if (at("\${")) { drop(2); code(inTemplate = true); return true }
    if (s[i] == '$' && i + 1 < s.length && (s[i + 1].isLetter() || s[i + 1] == '_')) {
      drop(1)
      while (i < s.length && (s[i].isLetterOrDigit() || s[i] == '_')) { out.append(s[i]); i++ }
      return true
    }
    return false
  }

  private fun string() {
    drop(1)
    while (i < s.length) {
      when {
        s[i] == '\\' -> drop(2)
        s[i] == '"' -> { drop(1); return }
        s[i] == '$' && template() -> {}
        else -> drop(1)
      }
    }
  }

  private fun rawString() {
    drop(3)
    while (i < s.length) {
      when {
        at("\"\"\"") -> {
          // `""""` ends with its last three quotes: the first ones are text.
          while (at("\"\"\"\"")) drop(1)
          drop(3)
          return
        }
        s[i] == '$' && template() -> {}
        else -> drop(1)
      }
    }
  }

  private fun charLiteral() {
    drop(1)
    while (i < s.length) {
      when (s[i]) {
        '\\' -> drop(2)
        '\'' -> { drop(1); return }
        '\n' -> return
        else -> drop(1)
      }
    }
  }

  private fun quotedName() {
    drop(1)
    while (i < s.length && s[i] != '`' && s[i] != '\n') drop(1)
    if (i < s.length && s[i] == '`') drop(1)
  }
}

private const val NUMBER = """-?\d+(?:\.\d+)?f?"""

/** A number that is not part of a name or of another number before it. */
private const val FREE = """(?<![\w.])"""

/** An opening parenthesis, after spaces or line breaks (a stripped comment is spaces too). */
private const val OPEN = """\s*\(\s*"""

private val PATTERNS: Map<String, Regex> = mapOf(
  "dp" to Regex("""$FREE($NUMBER)\.dp\b"""),
  "sp" to Regex("""$FREE$NUMBER\.sp\b"""),
  "em" to Regex("""$FREE$NUMBER\.em\b"""),
  "color" to Regex(
    """java\.awt\.Color$OPEN|(?<!\w)JBColor$OPEN(?:0[xX]|Color$OPEN)|(?<!\w)Color$OPEN(?:0[xX]|-?\d)|(?<!\w)Shade${OPEN}0[xX]"""
  ),
  "shape" to Regex("""(?<![\w.])RoundedCornerShape$OPEN-?\d"""),
  "swing" to Regex(
    """JBUI\s*\.\s*scale$OPEN-?\d|JBUI\s*\.\s*Borders\s*\.\s*empty$OPEN-?\d|JBUI\s*\.\s*insets$OPEN-?\d|(?<![\w.])JBInsets$OPEN-?\d|deriveFont$OPEN-?\d"""
  ),
)

/** `Font(` as a constructor call, not `deriveFont(` or `JBFont(`. */
private val FONT_CALL = Regex("""(?<!\w)Font\s*\(""")

private val WHOLE_NUMBER = Regex("""\s*$NUMBER\s*""")

/**
 * The calls `Font(…, <number>)` in [code]: the last argument at the call's own depth is a number. Arguments may hold
 * calls of their own and run over several lines.
 */
private fun fontSizes(code: String): Int = FONT_CALL.findAll(code).count { match ->
  var depth = 0
  var lastComma = -1
  var index = match.range.last + 1
  var end = -1
  while (index < code.length && end < 0) {
    when (code[index]) {
      '(', '[', '{' -> depth++
      ')', ']', '}' -> if (depth == 0) end = index else depth--
      ',' -> if (depth == 0) lastComma = index
    }
    index++
  }
  end > 0 && lastComma > 0 && WHOLE_NUMBER.matches(code.substring(lastComma + 1, end))
}

/** The literals of spec section 6 in [code] (already stripped), by kind. A kind with none is left out. */
internal fun literalsIn(code: String): Map<String, Int> {
  val counts = LinkedHashMap<String, Int>()
  for ((kind, pattern) in PATTERNS) {
    var found = pattern.findAll(code).count { match ->
      // `0.dp` is no size: it is the absence of one. Only `dp` has this exception (spec section 6).
      val number = if (match.groups.size > 1) match.groups[1]?.value else null
      number == null || number.trimEnd('f').toDouble() != 0.0
    }
    if (kind == "swing") found += fontSizes(code)
    if (found > 0) counts[kind] = found
  }
  return counts
}

private const val HEADER = "# path\tdp\tsp\tem\tcolor\tshape\tswing (KitLiteralsTest: the counts only go down)"

/** `path<TAB>dp<TAB>sp<TAB>em<TAB>color<TAB>shape<TAB>swing`, one line per file with any literal, sorted by path. */
internal fun allowList(counts: Map<String, Map<String, Int>>): String =
  (listOf(HEADER) + counts.filterValues { kinds -> kinds.values.any { it > 0 } }.toSortedMap().map { (path, kinds) ->
    (listOf(path) + LITERAL_KINDS.map { (kinds[it] ?: 0).toString() }).joinToString("\t")
  }).joinToString("\n", postfix = "\n")

/** The allow-list file read back: path to counts by kind. */
internal fun parseAllowList(text: String): Map<String, Map<String, Int>> =
  text.lines().filter { it.isNotBlank() && !it.startsWith("#") }.associate { line ->
    val cells = line.split('\t')
    require(cells.size == LITERAL_KINDS.size + 1) { "a line of the allow-list has ${cells.size} cells: $line" }
    cells[0] to LITERAL_KINDS.withIndex().associate { (index, kind) -> kind to cells[index + 1].toInt() }.filterValues { it > 0 }
  }

/** What the ratchet says of [found] against [allowed]: every problem, and the list as it may be written now. */
internal data class Ratchet(val problems: List<String>, val corrected: Map<String, Map<String, Int>>)

/**
 * The ratchet of spec section 6. A file not in [allowed] with a literal, a listed file with more of a kind than its
 * count, a listed file with fewer, and a listed file that is gone are each a problem. The corrected list only lowers:
 * a count that went up keeps the old count, and a new file is not added. Only an empty list ([allowed] has no file
 * at all) is seeded from [found].
 */
internal fun ratchet(allowed: Map<String, Map<String, Int>>, found: Map<String, Map<String, Int>>): Ratchet {
  if (allowed.isEmpty()) return Ratchet(listOf("the allow-list is empty: seed it from the list below"), found)
  val problems = ArrayList<String>()
  val corrected = LinkedHashMap<String, Map<String, Int>>()
  for (path in (allowed.keys + found.keys).sorted()) {
    val was = allowed[path]
    val now = found[path].orEmpty()
    if (was == null) {
      if (now.isNotEmpty()) problems.add("$path: new raw sizes or colours outside the kit: $now. Use the kit's names")
      continue
    }
    if (now.isEmpty()) {
      problems.add("$path: is in the allow-list but is gone or has no literal: remove its line")
      continue
    }
    val kept = LinkedHashMap<String, Int>()
    for (kind in LITERAL_KINDS) {
      val before = was[kind] ?: 0
      val after = now[kind] ?: 0
      when {
        after > before -> problems.add("$path: $kind went up from $before to $after. Use the kit's names")
        after < before -> problems.add("$path: $kind went down from $before to $after: lower its line in the same change")
      }
      val keep = minOf(before, after)
      if (keep > 0) kept[kind] = keep
    }
    if (kept.isNotEmpty()) corrected[path] = kept
  }
  return Ratchet(problems, corrected)
}

/**
 * The folder `plugins/j3` of the checkout the test runs in. Under Bazel the test runs in its runfiles, whose parent
 * folders lead to the execution root, which links to the source folders. Null when it is not found.
 */
internal fun j3PluginFolder(): Path? {
  val starts = listOfNotNull(System.getProperty("user.dir"), System.getenv("TEST_SRCDIR"), System.getenv("TEST_TMPDIR"), System.getProperty("java.io.tmpdir"))
  for (start in starts) {
    val paths = listOfNotNull(Path.of(start).toAbsolutePath(), runCatching { Path.of(start).toRealPath() }.getOrNull())
    for (path in paths) {
      var folder: Path? = path
      while (folder != null) {
        val plugin = folder.resolve("plugins/j3")
        if (plugin.resolve("src/j3/ui/kit").isDirectory() && plugin.resolve("testResources").isDirectory()) return plugin
        folder = folder.parent
      }
    }
  }
  return null
}

/** The literals of every `.kt` under [plugin]`/src/j3`, except the kit's own folder, by path from [plugin]. */
internal fun scanLiterals(plugin: Path): Map<String, Map<String, Int>> {
  val root = plugin.resolve("src/j3")
  val kit = root.resolve("ui/kit").toRealPath()
  val counts = sortedMapOf<String, Map<String, Int>>()
  Files.walk(root.toRealPath()).use { files ->
    for (file in files) {
      if (!file.toString().endsWith(".kt") || !Files.isRegularFile(file) || file.startsWith(kit)) continue
      val found = literalsIn(stripCommentsAndStrings(file.readText()))
      if (found.isNotEmpty()) counts[plugin.toRealPath().relativize(file).invariantSeparatorsPathString] = found
    }
  }
  return counts
}

class KitLiteralsTest {
  @Test
  fun `comments, strings and the text of templates go, line breaks and the code of templates stay`() {
    assertEquals(emptyMap<String, Int>(), literalsIn(stripCommentsAndStrings("val a = 1 // 12.dp")))
    assertEquals(emptyMap<String, Int>(), literalsIn(stripCommentsAndStrings("val a = /* 3.sp /* nested 4.sp */ 5.sp */ 1")))
    assertEquals(emptyMap<String, Int>(), literalsIn(stripCommentsAndStrings("val a = \"4.dp\"")))
    assertEquals(emptyMap<String, Int>(), literalsIn(stripCommentsAndStrings("val a = \"\"\"\nline 8.dp\n\"\"\"")))
    val template = stripCommentsAndStrings("val a = \"\${x}5.dp\"")
    assertEquals(emptyMap<String, Int>(), literalsIn(template))
    assertTrue(template.contains("x"), template)
    assertFalse(template.contains("5"), template)
    // A template's own code counts.
    assertEquals(mapOf("dp" to 1), literalsIn(stripCommentsAndStrings("val a = \"\${f(2.dp)}\"")))
    // A quote in a char literal does not open a string.
    assertEquals(mapOf("dp" to 1), literalsIn(stripCommentsAndStrings("val q = '\"'; val a = 6.dp")))
    assertEquals(mapOf("dp" to 1), literalsIn(stripCommentsAndStrings("val q = '\\''; val a = 6.dp")))
    // A name in backticks is not code.
    assertEquals(emptyMap<String, Int>(), literalsIn(stripCommentsAndStrings("fun `a row of 24.dp`() {}")))
    assertEquals("a\n\nb", stripCommentsAndStrings("a\n/*\n*/b").replace(" ", ""))
  }

  @Test
  fun `the literals of spec section 6 are found by kind`() {
    assertEquals(emptyMap<String, Int>(), literalsIn("Modifier.padding(0.dp)"))
    assertEquals(mapOf("dp" to 1), literalsIn("Modifier.padding(1.5.dp)"))
    assertEquals(mapOf("dp" to 1), literalsIn("Modifier.offset(x = -2.dp)"))
    assertEquals(emptyMap<String, Int>(), literalsIn("Modifier.height((12).dp)"))
    assertEquals(emptyMap<String, Int>(), literalsIn("Modifier.height(QuietRowLook.HEIGHT.dp)"))
    assertEquals(emptyMap<String, Int>(), literalsIn("val x12 = 1; x12.dp"))
    assertEquals(mapOf("sp" to 1, "em" to 1), literalsIn("TextStyle(fontSize = 13.sp, letterSpacing = 0.1.em)"))
    assertEquals(mapOf("color" to 1), literalsIn("Color(0xFF112233)"))
    assertEquals(mapOf("color" to 1), literalsIn("Color(12, 34, 56)"))
    assertEquals(emptyMap<String, Int>(), literalsIn("Color(red, green, blue)"))
    assertEquals(mapOf("color" to 1), literalsIn("Shade(0x1, 0x2)"))
    assertEquals(mapOf("color" to 1), literalsIn("JBColor(0x112233, 0x445566)"))
    assertEquals(mapOf("color" to 1), literalsIn("JBColor(Color(0x112233), other)"))
    assertEquals(mapOf("color" to 1), literalsIn("java.awt.Color(0x112233)"))
    assertEquals(mapOf("dp" to 1, "shape" to 1), literalsIn("RoundedCornerShape(6.dp)"))
    assertEquals(mapOf("swing" to 1), literalsIn("label.font = label.font.deriveFont(13f)"))
    assertEquals(mapOf("swing" to 1), literalsIn("Font(\"Inter\", Font.PLAIN, 13)"))
    assertEquals(mapOf("swing" to 4), literalsIn("JBUI.scale(8); JBUI.Borders.empty(4, 8); JBUI.insets(2); JBInsets(1, 2, 3, 4)"))
    // Only `0.dp` is let through: a text size of 0 is still a literal.
    assertEquals(mapOf("sp" to 1, "em" to 1), literalsIn("TextStyle(fontSize = 0.sp, letterSpacing = 0.em)"))
    // Spaces, line breaks and a comment between a name and its parenthesis hide nothing.
    assertEquals(mapOf("color" to 1, "swing" to 1), literalsIn(stripCommentsAndStrings("Color (0xFF112233); JBUI.scale/* size */(8)")))
    assertEquals(mapOf("color" to 1), literalsIn("Shade(\n  0x1, 0x2)"))
    // A font with a call in its arguments, and one over several lines.
    assertEquals(mapOf("swing" to 1), literalsIn("Font(getFamily(), Font.PLAIN, 13)"))
    assertEquals(mapOf("swing" to 1), literalsIn("Font(\n  name,\n  Font.PLAIN,\n  13f,\n)".replace(",\n)", "\n)")))
    assertEquals(emptyMap<String, Int>(), literalsIn("Font(name, Font.PLAIN, size); JBFont.create(font, 13); deriveFont(Font.BOLD)"))
  }

  @Test
  fun `the ratchet refuses a new file and a higher count, asks to lower a lower one, and notices a file that is gone`() {
    val allowed = mapOf("src/j3/A.kt" to mapOf("dp" to 3, "sp" to 1), "src/j3/Gone.kt" to mapOf("dp" to 1))
    val found = mapOf("src/j3/A.kt" to mapOf("dp" to 4), "src/j3/New.kt" to mapOf("color" to 1))
    val result = ratchet(allowed, found)
    assertEquals(4, result.problems.size, result.problems.joinToString("\n"))
    assertTrue(result.problems.any { it.startsWith("src/j3/New.kt") && "new" in it })
    assertTrue(result.problems.any { it.startsWith("src/j3/A.kt: dp went up from 3 to 4") })
    assertTrue(result.problems.any { it.startsWith("src/j3/A.kt: sp went down from 1 to 0") })
    assertTrue(result.problems.any { it.startsWith("src/j3/Gone.kt") })
    // The list as it may be written only lowers: no raise, no new file, the gone one out.
    assertEquals(mapOf("src/j3/A.kt" to mapOf("dp" to 3)), result.corrected)
    assertEquals(emptyList<String>(), ratchet(allowed.minus("src/j3/Gone.kt"), allowed.minus("src/j3/Gone.kt")).problems)
  }

  @Test
  fun `the allow-list is written and read back the same`() {
    val counts = mapOf("src/j3/b/B.kt" to mapOf("color" to 2), "src/j3/A.kt" to mapOf("dp" to 3, "swing" to 1))
    val text = allowList(counts)
    assertEquals("src/j3/A.kt\t3\t0\t0\t0\t0\t1", text.lines()[1])
    assertEquals(counts, parseAllowList(text))
  }

  @Test
  fun `no file outside the kit has a raw size or colour that the allow-list does not hold`() {
    val plugin = j3PluginFolder()
    assertNotNull(plugin, "the source folder plugins/j3 is not found from the test's folders")
    val found = scanLiterals(plugin!!)
    assertTrue(found.keys.none { it.startsWith("src/j3/ui/kit/") }, "the kit's own files are not counted")
    val listed = javaClass.getResource("/j3/ui/kit/literals-allowed.txt")
    assertNotNull(listed, "literals-allowed.txt is not on the test classpath")
    val result = ratchet(parseAllowList(listed!!.readText()), found)
    if (result.problems.isNotEmpty()) {
      println("--- literals-allowed.txt ---\n" + allowList(result.corrected) + "--- literals-allowed.txt ---")
      val totals = LITERAL_KINDS.associateWith { kind -> found.values.sumOf { it[kind] ?: 0 } }
      println("literals found outside the kit: $totals in ${found.size} files")
    }
    assertEquals(emptyList<String>(), result.problems, result.problems.joinToString("\n"))
  }
}
