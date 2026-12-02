package j3.grammars

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jetbrains.plugins.textmate.bundles.TextMateFileNameMatcher
import org.jetbrains.plugins.textmate.bundles.TextMateNioResourceReader
import org.jetbrains.plugins.textmate.bundles.readVSCBundle
import org.jetbrains.plugins.textmate.plist.JsonOrXmlOrYamlPlistReader
import org.jetbrains.plugins.textmate.plist.Plist
import org.jetbrains.plugins.textmate.plist.PlistReaderCore
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest

class GrammarsTest {
  private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

  private fun resource(path: String): ByteArray? = javaClass.classLoader.getResourceAsStream(path)?.use { it.readAllBytes() }

  private val index: ByteArray by lazy { checkNotNull(resource(GRAMMARS_INDEX)) { "the index is among the resources" } }

  private val files: List<GrammarFile> by lazy { parseIndex(index.decodeToString()) }

  @Test
  fun `an index names a file by its hash and its path`() {
    val hash = "a".repeat(64)
    assertEquals(listOf(GrammarFile("scala/package.json", hash), GrammarFile("scala/syntaxes/a.json", hash)),
                 parseIndex("$hash scala/package.json\n\n$hash scala/syntaxes/a.json\n"))
  }

  @Test
  fun `a path that leaves the folder or names no bundle is refused`() {
    val hash = "b".repeat(64)
    for (path in listOf("../x/a", "/etc/a", "scala/../../a", "scala\\a", "scala//a", "a.json", "scala/./a", "", "C:/outside/a.json", "scala/C:a")) {
      assertThrows(IllegalArgumentException::class.java, { parseIndex("$hash $path") }, path)
    }
    assertThrows(IllegalArgumentException::class.java) { parseIndex("nothex scala/a") }
  }

  @Test
  fun `the bundles are the first folders`() {
    val hash = "c".repeat(64)
    assertEquals(listOf("erb", "scala"), bundleNames(parseIndex("$hash scala/a\n$hash erb/b\n$hash scala/c/d")))
  }

  @Test
  fun `grammars are unpacked once, whole`(@TempDir root: Path) {
    val content = mapOf("x/package.json" to "{}".toByteArray(), "x/syntaxes/g.json" to "{\"a\":1}".toByteArray())
    val list = content.map { (path, bytes) -> GrammarFile(path, sha(bytes)) }
    val text = list.joinToString("\n") { "${it.sha256} ${it.path}" }.toByteArray()
    var reads = 0
    val folder = unpackGrammars(root, text, list) { reads++; content[it] }
    assertNotNull(folder)
    assertEquals("{\"a\":1}", Files.readString(folder!!.resolve("x/syntaxes/g.json")))
    assertEquals(2, reads)
    assertEquals(folder, unpackGrammars(root, text, list) { reads++; content[it] })
    assertEquals(2, reads, "a folder that is there is used as it is")
    assertEquals(listOf(folder.fileName.toString()), Files.list(root).use { s -> s.map { it.fileName.toString() }.filter { it != UNPACK_LOCK }.toList() })
  }

  @Test
  fun `a folder left without its mark is replaced, and a whole one is kept`(@TempDir root: Path) {
    val bytes = "{}".toByteArray()
    val list = listOf(GrammarFile("x/package.json", sha(bytes)))
    val text = "index".toByteArray()
    val target = root.resolve(unpackedName(text))
    Files.createDirectories(target.resolve("x"))
    Files.write(target.resolve("x/package.json"), "broken".toByteArray())
    assertEquals(target, unpackGrammars(root, text, list) { bytes })
    assertEquals("{}", Files.readString(target.resolve("x/package.json")))
    assertTrue(Files.isRegularFile(target.resolve(UNPACKED_MARK)))
  }

  @Test
  fun `two starts that unpack at once both get the same whole folder`(@TempDir root: Path) {
    val bytes = ByteArray(200_000) { (it % 251).toByte() }
    val list = (1..20).map { GrammarFile("x/f$it.json", sha(bytes)) }
    val text = "index".toByteArray()
    val starts = 4
    // Each start reads its first file only when all have looked for a whole folder and found none.
    val together = java.util.concurrent.CyclicBarrier(starts)
    val pool = java.util.concurrent.Executors.newFixedThreadPool(starts)
    try {
      val results = (1..starts).map {
        pool.submit<Path?> {
          var first = true
          unpackGrammars(root, text, list) { _ ->
            if (first) { first = false; together.await(10, java.util.concurrent.TimeUnit.SECONDS) }
            bytes
          }
        }
      }.map { it.get(30, java.util.concurrent.TimeUnit.SECONDS) }
      val target = root.resolve(unpackedName(text))
      assertEquals(setOf(target), results.toSet())
      assertTrue(Files.isRegularFile(target.resolve(UNPACKED_MARK)))
      for (file in list) assertTrue(Files.readAllBytes(target.resolve(file.path)).contentEquals(bytes), file.path)
      assertEquals(listOf(target.fileName.toString()), Files.list(root).use { l -> l.map { it.fileName.toString() }.filter { it != UNPACK_LOCK }.toList() },
                   "no folder being unpacked is left")
    }
    finally {
      pool.shutdownNow()
    }
  }

  @Test
  fun `a broken folder that cannot be removed is an IOException, which the provider catches`(@TempDir root: Path) {
    val bytes = "{}".toByteArray()
    val list = listOf(GrammarFile("x/package.json", sha(bytes)))
    val text = "index".toByteArray()
    val locked = root.resolve(unpackedName(text)).resolve("locked")
    Files.createDirectories(locked.resolve("inner"))
    val canChange = locked.toFile().setReadable(false, false) && locked.toFile().setExecutable(false, false)
    try {
      org.junit.jupiter.api.Assumptions.assumeTrue(canChange && !Files.isReadable(locked), "the folder cannot be locked here")
      assertThrows(java.io.IOException::class.java) { unpackGrammars(root, text, list) { bytes } }
    }
    finally {
      locked.toFile().setReadable(true, false)
      locked.toFile().setExecutable(true, false)
    }
  }

  @Test
  fun `a file that differs from its index, or is missing, unpacks nothing`(@TempDir root: Path) {
    val good = "{}".toByteArray()
    val list = listOf(GrammarFile("x/package.json", sha(good)), GrammarFile("x/b.json", sha(good)))
    val text = "index".toByteArray()
    assertNull(unpackGrammars(root, text, list) { if (it == "x/b.json") "{ }".toByteArray() else good })
    assertNull(unpackGrammars(root, text, list) { if (it == "x/b.json") null else good })
    assertEquals(emptyList<String>(), Files.list(root).use { l -> l.map { it.fileName.toString() }.filter { it != UNPACK_LOCK }.toList() }, "nothing is left behind")
  }

  @Test
  fun `the index of the shipped grammars is true`() {
    for (file in files) {
      val bytes = checkNotNull(resource("$GRAMMARS_RESOURCE/${file.path}")) { file.path }
      assertEquals(file.sha256, sha(bytes), "${file.path}: run the assembly again or fix the index")
      // Git keeps text with LF line ends: a file with CRLF would differ from its hash after a checkout.
      assertTrue(!bytes.decodeToString().contains("\r\n"), "${file.path} has CRLF line ends")
    }
  }

  private val json = Json { isLenient = true; allowComments = true; allowTrailingComma = true; ignoreUnknownKeys = true }

  /** Licences the user accepts for a grammar. */
  private val accepted = setOf("MIT", "BSD-2-Clause", "BSD-3-Clause", "ISC", "Apache-2.0")

  @Test
  fun `each bundle keeps its licence and names its source at a commit`() {
    for (name in bundleNames(files)) {
      val inBundle = files.filter { it.path.startsWith("$name/") }.map { it.path.substringAfter('/') }
      assertTrue(inBundle.any { it.substringBefore('.').equals("license", ignoreCase = true) }, "$name has its licence")
      val manifest = json.parseToJsonElement(resource("$GRAMMARS_RESOURCE/$name/package.json")!!.decodeToString()).jsonObject
      assertTrue(manifest["license"]!!.jsonPrimitive.content in accepted, "$name: ${manifest["license"]}")
      assertTrue(manifest["repository"]!!.jsonPrimitive.content.startsWith("https://github.com/"), name)
      assertTrue(Regex("[0-9a-f]{40}").matches(manifest["j3"]!!.jsonObject["commit"]!!.jsonPrimitive.content), name)
    }
  }

  /** The scopes of the grammars the TextMate plugin ships that j3's grammars take in. */
  private val platformScopes = setOf(
    "text.html.basic", "text.xml", "text.html.markdown", "text.pug", "text.tex.latex", "source.css", "source.css.less", "source.css.scss",
    "source.js", "source.js.jsx", "source.ts", "source.tsx", "source.json", "source.sql", "source.ruby", "source.coffee",
  )

  /**
   * The scopes j3 has no grammar for: only what is written in their language is plain, the rest of the file is coloured.
   * Svelte and Astro take them in for `<style lang="postcss|sass|stylus">`.
   */
  private val missingScopes = setOf("source.css.postcss", "source.sass", "source.stylus")

  private fun includes(element: JsonElement, out: MutableSet<String>) {
    when (element) {
      is JsonObject -> for ((key, value) in element) {
        if (key == "include" && value is JsonPrimitive) {
          val scope = value.content.substringBefore('#')
          if (scope.isNotEmpty() && !scope.startsWith("$")) out += scope
        }
        includes(value, out)
      }
      is JsonArray -> element.forEach { includes(it, out) }
      else -> {}
    }
  }

  @Test
  fun `the platform's reader reads every bundle, and every scope a grammar takes in is there`(@TempDir root: Path) {
    val folder = unpackGrammars(root, index, files) { resource("$GRAMMARS_RESOURCE/$it") }!!
    val noXml = object : PlistReaderCore {
      override fun read(bytes: ByteArray): Plist = error("j3's grammars are JSON")
    }
    val ours = HashSet<String>()
    val taken = HashMap<String, MutableSet<String>>()
    for (name in bundleNames(files)) {
      val reader = checkNotNull(readVSCBundle(JsonOrXmlOrYamlPlistReader(xmlReader = noXml), TextMateNioResourceReader(folder.resolve(name)))) { name }
      val grammars = reader.readGrammars().toList()
      assertTrue(grammars.isNotEmpty(), name)
      for (grammar in grammars) {
        assertTrue(grammar.plist.value.entries().isNotEmpty(), "$name: a grammar is empty")
      }
      // Every language configuration is read: one that cannot be fails the whole bundle in the app.
      reader.readPreferences().toList()
      val manifest = json.parseToJsonElement(Files.readString(folder.resolve("$name/package.json"))).jsonObject
      for (grammar in manifest["contributes"]!!.jsonObject["grammars"]!!.jsonArray) {
        val path = grammar.jsonObject["path"]!!.jsonPrimitive.content
        val body = json.parseToJsonElement(Files.readString(folder.resolve(name).resolve(path))).jsonObject
        ours += grammar.jsonObject["scopeName"]!!.jsonPrimitive.content
        includes(body, taken.getOrPut("$name/$path") { HashSet() })
      }
    }
    for ((grammar, scopes) in taken) {
      val unknown = scopes - ours - platformScopes - missingScopes
      assertTrue(unknown.isEmpty(), "$grammar takes in $unknown")
    }
  }

  @Test
  fun `each language of the decision is claimed by its file names`(@TempDir root: Path) {
    val folder = unpackGrammars(root, index, files) { resource("$GRAMMARS_RESOURCE/$it") }!!
    val noXml = object : PlistReaderCore {
      override fun read(bytes: ByteArray): Plist = error("j3's grammars are JSON")
    }
    val claimed = HashMap<String, String>()
    val named = HashMap<String, String>()
    for (name in bundleNames(files)) {
      val reader = readVSCBundle(JsonOrXmlOrYamlPlistReader(xmlReader = noXml), TextMateNioResourceReader(folder.resolve(name)))!!
      for (grammar in reader.readGrammars()) {
        for (matcher in grammar.fileNameMatchers) {
          if (matcher is TextMateFileNameMatcher.Extension) claimed[matcher.extension.lowercase()] = name
          if (matcher is TextMateFileNameMatcher.Name) named[matcher.fileName] = name
        }
      }
    }
    val expected = mapOf(
      "scala" to "scala", "sc" to "scala", "sbt" to "scala", "ex" to "elixir", "exs" to "elixir", "eex" to "elixir", "heex" to "elixir",
      "hs" to "haskell", "zig" to "zig", "svelte" to "svelte", "astro" to "astro", "graphql" to "graphql", "gql" to "graphql",
      "proto" to "proto", "jinja" to "jinja", "j2" to "jinja", "jinja2" to "jinja", "nix" to "nix", "sol" to "solidity",
      "ml" to "ocaml", "mli" to "ocaml", "csv" to "csv", "blade.php" to "blade", "erb" to "erb", "html.erb" to "erb",
    )
    for ((extension, bundle) in expected) assertEquals(bundle, claimed[extension], extension)
    assertEquals("nginx", named["nginx.conf"], "nginx.conf")
    // Not every `.conf` is nginx's: the grammar's own list is not taken.
    assertNull(claimed["conf"], ".conf")
  }
}
