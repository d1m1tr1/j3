package j3.dev

import j3.ui.chat.languageFor
import j3.ui.chat.languageLabel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HighlightSamplesTest {
  /** The languages, frameworks and files of the spec's part B, as it names them. */
  private val spec = listOf(
    "TypeScript", "TSX", "JavaScript", "JSX", "Python", "Go", "Rust", "Java", "Kotlin", "Swift", "Objective-C", "C", "C++", "C#",
    "PHP", "Ruby", "Dart", "Scala", "Elixir", "Haskell", "Zig", "Lua", "R", "Perl", "Shell", "PowerShell", "SQL", "HTML", "CSS",
    "SCSS", "Less", "JSON", "JSON5", "JSONC", "YAML", "TOML", "XML", "Markdown", "MDX", "Dockerfile", "Makefile", "CMake", "Bazel",
    "Gradle (Groovy)", "Gradle (Kotlin)", "Terraform", "HCL", "Nginx", "GraphQL", "Protocol Buffers", ".env", "INI", "Diff",
    "Vue", "Svelte", "Astro", "Angular template", "Razor", "Blade", "Twig", "ERB", "Jinja", "Handlebars", "Pug", "Jetpack Compose", "SwiftUI",
    "Dockerfile.dev", "Makefile (file)", "Gemfile", "Rakefile", "Podfile", "Jenkinsfile", "Vagrantfile", "Brewfile", ".gitignore",
    ".editorconfig", ".zshrc", ".bashrc", "Shebang bash", "Shebang python", "Shebang node",
  )

  @Test
  fun `every language, framework and file of the spec has a sample`() {
    val names = HIGHLIGHT_SAMPLES.map { it.name }
    assertEquals(emptyList<String>(), spec.filter { it !in names })
    assertEquals(names.size, names.toSet().size, "a name twice")
  }

  @Test
  fun `the fence word of a sample names the file of its language, and the head names the language`() {
    for (sample in HIGHLIGHT_SAMPLES.filter { it.fence.isNotEmpty() }) {
      assertEquals(sample.chat, languageFor(sample.fence), sample.name)
      val label = languageLabel(sample.fence)
      assertFalse(label == "Text" || label == sample.fence, "${sample.name}: head says '$label'")
    }
  }

  @Test
  fun `each language of the grammars j3 ships has a sample that asks for three colours`() {
    val shipped = listOf(
      "Scala", "Elixir", "HEEx", "Haskell", "Zig", "Svelte", "Astro", "GraphQL", "Protocol Buffers", "Jinja", "Nix", "Solidity", "OCaml",
      "OCaml interface", "CSV", "Blade", "ERB",
    )
    for (name in shipped) {
      val sample = HIGHLIGHT_SAMPLES.single { it.name == name }
      assertTrue(sample.grammar && sample.least >= 3, name)
    }
  }

  @Test
  fun `nginx is drawn by no grammar of j3's, and asks for one colour`() {
    val sample = HIGHLIGHT_SAMPLES.single { it.name == "Nginx" }
    assertTrue(sample.least == 1, "nginx.conf has comments only, from the .conf grammar")
  }

  @Test
  fun `each sample has code in it, and a file name with no folder, of its own`() {
    for (sample in HIGHLIGHT_SAMPLES) {
      assertTrue(sample.code.lines().size >= 2, sample.name)
      assertFalse(sample.file.contains('/') || sample.file.contains('\\') || sample.file.isEmpty(), sample.name)
    }
    assertEquals(HIGHLIGHT_SAMPLES.size, HIGHLIGHT_SAMPLES.map { it.file }.toSet().size)
  }

  private fun sample(fence: String, grammar: Boolean = true) = HighlightSample("Kotlin", "a.kt", fence, if (fence.isEmpty()) null else "a.kt", grammar, "val a = 1\nfun b() {}")

  @Test
  fun `a language with a grammar is in two colours at least in chat, in its tab and in a diff`() {
    assertEquals(emptyList<String>(), highlightProblems(sample("kotlin"), SampleColours(chat = 3, file = 4, diff = 4)))
    assertEquals(listOf("Kotlin: chat 1"), highlightProblems(sample("kotlin"), SampleColours(chat = 1, file = 4, diff = 4)))
    assertEquals(listOf("Kotlin: tab 0", "Kotlin: diff 1"), highlightProblems(sample("kotlin"), SampleColours(chat = 2, file = 0, diff = 1)))
    // A file that no fence names is not looked at in chat.
    assertEquals(emptyList<String>(), highlightProblems(sample(""), SampleColours(chat = 0, file = 2, diff = 2)))
  }

  @Test
  fun `a sample that is known to have fewer colours is held to its own least`() {
    val markdown = HighlightSample("Markdown", "a.md", "markdown", "a.md", true, "# A\n**b**", least = 1)
    assertEquals(emptyList<String>(), highlightProblems(markdown, SampleColours(chat = 1, file = 1, diff = 1)))
    assertEquals(listOf("Markdown: tab 0"), highlightProblems(markdown, SampleColours(chat = 1, file = 0, diff = 1)))
  }

  @Test
  fun `a language without a grammar is plain everywhere, and colours for it are said`() {
    assertEquals(emptyList<String>(), highlightProblems(sample("scala", grammar = false), SampleColours(chat = 0, file = 0, diff = 0)))
    assertEquals(listOf("Kotlin: coloured with no grammar, tab 3"), highlightProblems(sample("scala", grammar = false), SampleColours(chat = 0, file = 3, diff = 0)))
  }

  @Test
  fun `a colour under 4·5 to 1 on its ground is named with the samples it is in`() {
    val ground = 0x1E1F22
    val lines = lowContrast(mapOf(0x5F6368 to listOf("Kotlin", "Go"), 0xCF8E6D to listOf("Kotlin")), ground)
    assertEquals(1, lines.size)
    assertTrue(lines[0].startsWith("#5F6368 on #1E1F22 "), lines[0])
    assertTrue(lines[0].endsWith(" in Kotlin, Go"), lines[0])
  }
}

class DevWritesTest {
  @Test
  fun `a file of the dev check is written in its folder, and never through a link`() {
    val home = java.nio.file.Files.createTempDirectory("p16")
    try {
      val outside = java.nio.file.Files.writeString(home.resolve("outside.txt"), "kept")
      val folder = java.nio.file.Files.createDirectories(home.resolve("p16-highlight"))
      writeNoLink(folder, "sample.kt", "val a = 1".toByteArray())
      assertEquals("val a = 1", java.nio.file.Files.readString(folder.resolve("sample.kt")))
      java.nio.file.Files.createSymbolicLink(folder.resolve("deploy"), outside)
      org.junit.jupiter.api.assertThrows<java.io.IOException> { writeNoLink(folder, "deploy", "x".toByteArray()) }
      assertEquals("kept", java.nio.file.Files.readString(outside))
      // A folder that is a link is no folder of the dev home.
      val linked = java.nio.file.Files.createSymbolicLink(home.resolve("linked"), java.nio.file.Files.createDirectories(home.resolve("elsewhere")))
      org.junit.jupiter.api.assertThrows<java.io.IOException> { writeNoLink(linked, "a.kt", "x".toByteArray()) }
      assertFalse(java.nio.file.Files.exists(home.resolve("elsewhere/a.kt")))
      // A name with a folder in it is refused.
      org.junit.jupiter.api.assertThrows<java.io.IOException> { writeNoLink(folder, "../escape.kt", "x".toByteArray()) }
    }
    finally {
      home.toFile().deleteRecursively()
    }
  }
}
