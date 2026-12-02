package j3.ui.chat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CodeHighlightTest {
  @Test
  fun `every word of the spec names its file`() {
    val expected = mapOf(
      "ts" to "a.ts", "tsx" to "a.tsx", "js" to "a.js", "jsx" to "a.jsx", "py" to "a.py", "python" to "a.py",
      "sh" to "a.sh", "bash" to "a.sh", "zsh" to "a.sh", "shell" to "a.sh", "yml" to "a.yml", "kt" to "a.kt", "kotlin" to "a.kt",
      "rs" to "a.rs", "go" to "a.go", "c++" to "a.cpp", "cpp" to "a.cpp", "c#" to "a.cs", "cs" to "a.cs", "csharp" to "a.cs",
      "objc" to "a.m", "dockerfile" to "Dockerfile", "make" to "Makefile", "diff" to "a.diff", "patch" to "a.diff",
    )
    for ((word, file) in expected) assertEquals(file, languageFor(word), word)
  }

  @Test
  fun `the usual long names are known too`() {
    val expected = mapOf(
      "typescript" to "a.ts", "javascript" to "a.js", "yaml" to "a.yml", "rust" to "a.rs", "golang" to "a.go", "ruby" to "a.rb",
      "markdown" to "a.md", "makefile" to "Makefile", "docker" to "Dockerfile", "objective-c" to "a.m", "powershell" to "a.ps1",
      "terraform" to "a.tf", "perl" to "a.pl",
    )
    for ((word, file) in expected) assertEquals(file, languageFor(word), word)
  }

  @Test
  fun `the other names of templates, configs and schemas are known`() {
    val expected = mapOf(
      "starlark" to "a.bzl", "dotenv" to ".env", "env" to ".env", "razor" to "a.cshtml", "blade" to "a.blade.php", "j2" to "a.jinja",
      "jinja2" to "a.jinja", "django" to "a.jinja", "gql" to "a.graphql", "protobuf" to "a.proto", "pwsh" to "a.ps1", "ps1" to "a.ps1",
      "jade" to "a.pug", "hbs" to "a.hbs",
    )
    for ((word, file) in expected) assertEquals(file, languageFor(word), word)
    assertEquals("Handlebars", languageLabel("hbs"))
    assertEquals("JSONC", languageLabel("jsonc"))
    assertEquals("Jinja", languageLabel("django"))
  }

  @Test
  fun `the words of the grammars j3 ships name their files and their languages`() {
    val files = mapOf(
      "scala" to "a.scala", "sc" to "a.sc", "sbt" to "a.sbt", "elixir" to "a.ex", "exs" to "a.exs", "eex" to "a.eex", "heex" to "a.heex",
      "haskell" to "a.hs", "hs" to "a.hs", "zig" to "a.zig", "svelte" to "a.svelte", "astro" to "a.astro", "graphql" to "a.graphql",
      "gql" to "a.graphql", "proto" to "a.proto", "proto3" to "a.proto", "jinja" to "a.jinja", "j2" to "a.jinja", "jinja2" to "a.jinja",
      "nix" to "a.nix", "sol" to "a.sol", "solidity" to "a.sol", "ocaml" to "a.ml", "ml" to "a.ml", "mli" to "a.mli", "csv" to "a.csv",
      "blade" to "a.blade.php", "erb" to "a.erb", "rhtml" to "a.erb", "nginx" to "nginx.conf",
    )
    for ((word, file) in files) assertEquals(file, languageFor(word), word)
    val labels = mapOf(
      "scala" to "Scala", "sc" to "Scala", "sbt" to "sbt", "exs" to "Elixir", "eex" to "EEx", "heex" to "HEEx", "hs" to "Haskell",
      "zig" to "Zig", "svelte" to "Svelte", "astro" to "Astro", "gql" to "GraphQL", "proto3" to "Protocol Buffers", "j2" to "Jinja",
      "nix" to "Nix", "sol" to "Solidity", "ml" to "OCaml", "mli" to "OCaml", "csv" to "CSV", "blade" to "Blade", "erb" to "ERB",
      "rhtml" to "ERB", "nginx" to "Nginx",
    )
    for ((word, label) in labels) assertEquals(label, languageLabel(word), word)
  }

  @Test
  fun `words for plain text, and no word, name no language`() {
    for (word in listOf("console", "text", "plain", "", "   ", "txt", "plaintext", "output")) assertNull(languageFor(word), word)
  }

  @Test
  fun `a word j3 does not know is tried as an extension`() {
    assertEquals("a.java", languageFor("java"))
    assertEquals("a.json", languageFor("json"))
    assertEquals("a.zig", languageFor("zig"))
    assertEquals("a.f90", languageFor("f90"))
  }

  @Test
  fun `the case of the word does not matter`() {
    assertEquals("a.ts", languageFor("TS"))
    assertEquals("a.kt", languageFor("Kotlin"))
    assertEquals("Dockerfile", languageFor("DOCKERFILE"))
    assertEquals("a.java", languageFor("Java"))
  }

  @Test
  fun `only the first word counts`() {
    assertEquals("a.js", languageFor("js title=\"x\""))
    assertEquals("a.rs", languageFor("rust,ignore"))
    assertEquals("a.py", languageFor("  python\tlinenos"))
    assertEquals("a.kt", languageFor("kotlin {1,3}"))
  }

  @Test
  fun `a word with a path in it, or with odd characters, names nothing`() {
    for (word in listOf("../../etc", "..", ".", "a/b", "a\\b", "/etc/passwd", "kotlin:src/Main.kt", "~", "js\u0000", "{.python}", "a.b", "x".repeat(40), "ü", "a b/c")) {
      val named = languageFor(word)
      assertTrue(named == null || (!named.contains('/') && !named.contains('\\') && !named.contains("..")), "$word -> $named")
    }
    assertNull(languageFor("../../etc"))
    assertNull(languageFor("a/b"))
    assertNull(languageFor("a\\b"))
    assertNull(languageFor("kotlin:src/Main.kt"))
    assertNull(languageFor(".."))
    assertNull(languageFor("{.python}"))
    assertNull(languageFor("x".repeat(40)))
  }

  @Test
  fun `the head of a block names the language as people write it`() {
    assertEquals("TypeScript", languageLabel("ts"))
    assertEquals("TypeScript", languageLabel("typescript"))
    assertEquals("Kotlin", languageLabel("kt"))
    assertEquals("Shell", languageLabel("bash"))
    assertEquals("C++", languageLabel("cpp"))
    assertEquals("C#", languageLabel("csharp"))
    assertEquals("Dockerfile", languageLabel("dockerfile"))
    assertEquals("Diff", languageLabel("patch"))
    assertEquals("JSON", languageLabel("json"))
    // A word j3 has no name for is shown as it was written, cut short; a word that names nothing is text.
    assertEquals("nim", languageLabel("Nim"))
    assertEquals("Text", languageLabel(""))
    assertEquals("Text", languageLabel("console"))
    assertEquals("Text", languageLabel("../../etc"))
  }

  @Test
  fun `a block over 2000 lines or 200 000 characters is not highlighted`() {
    assertTrue(highlightable("val a = 1\n".repeat(1999) + "val a = 1"))
    assertFalse(highlightable("a\n".repeat(2000) + "a"))
    assertTrue(highlightable("a".repeat(100) + ("\n" + "a".repeat(100)).repeat(1900)))
    assertTrue(highlightable(("a".repeat(999) + "\n").repeat(200)))
    assertFalse(highlightable(("a".repeat(999) + "\n").repeat(200) + "a"))
    assertTrue(highlightable(""))
  }

  @Test
  fun `lines over 5000 characters are not given to the highlighter, and places in what is left are found again`() {
    val long = "x".repeat(5001)
    val code = "val a = 1\n$long\nval b = 2\n$long"
    val lexed = withoutLongLines(code)
    assertEquals("val a = 1\n\nval b = 2\n", lexed.text)
    // `val` of the first line, the line break after it, and `val` of the third line.
    assertEquals(0 to 3, lexed.original(0, 3))
    assertEquals(9 to 10, lexed.original(9, 10))
    assertEquals(5012 to 5015, lexed.original(11, 14))
    assertEquals(code.indexOf("val b") to code.indexOf("val b") + 3, lexed.original(11, 14))
    // A line of exactly 5000 stays.
    val edge = "y".repeat(5000)
    assertEquals(edge, withoutLongLines(edge).text)
    assertEquals(3 to 9, withoutLongLines(edge).original(3, 9))
  }

  private val red = 0xFFFF0000.toInt()
  private val blue = 0xFF0000FF.toInt()
  private val ink = 0xFFDFE1E5.toInt()

  @Test
  fun `tokens in the colour of plain text make no span, and neighbours that look the same are one`() {
    val tokens = listOf(
      CodeToken(0, 3, red, false, false), CodeToken(3, 4, ink, false, false), CodeToken(4, 6, blue, false, false), CodeToken(6, 9, blue, false, false),
      CodeToken(9, 10, null, false, false), CodeToken(10, 12, ink, true, false), CodeToken(12, 12, red, false, false),
    )
    assertEquals(
      listOf(Span(0, 3, red, false, false), Span(4, 9, blue, false, false), Span(10, 12, ink, true, false)),
      spansOf(tokens, withoutLongLines("fun a = bb ccc dd"), ink),
    )
  }

  @Test
  fun `a span is put where its token was before the long lines were taken out`() {
    val long = "x".repeat(6000)
    val code = "$long\nval a"
    val lexed = withoutLongLines(code)
    assertEquals(listOf(Span(6001, 6004, red, false, false)), spansOf(listOf(CodeToken(1, 4, red, false, false)), lexed, ink))
  }

  @Test
  fun `what the source of tokens says is used only within the limits, and a source that fails gives plain text`() {
    var asked = 0
    val source = CodeTokens { text, _ -> asked++; listOf(CodeToken(0, minOf(3, text.length), red, false, false)) }
    assertEquals(listOf(Span(0, 3, red, false, false)), highlightSpans("val a", "a.kt", ink, source))
    assertEquals(emptyList<Span>(), highlightSpans("a\n".repeat(2001), "a.kt", ink, source))
    assertEquals(1, asked)
    assertEquals(emptyList<Span>(), highlightSpans("val a", "a.kt", ink) { _, _ -> throw IllegalStateException("no grammar") })
    assertEquals(emptyList<Span>(), highlightSpans("val a", "a.kt", ink) { _, _ -> null })
    // A token that reaches past the text, or lies the wrong way round, is left out.
    assertEquals(emptyList<Span>(), highlightSpans("val", "a.kt", ink) { _, _ -> listOf(CodeToken(2, 9, red, false, false), CodeToken(2, 1, red, false, false), CodeToken(-1, 2, red, false, false)) })
  }

  @Test
  fun `while a block arrives the colours of what was there stay, and the new end is plain`() {
    val before = Highlighted("val a = 1\nval", listOf(Span(0, 3, red, false, false), Span(10, 13, red, false, false)))
    // The last token may still grow: it is drawn when the next colours are in.
    assertEquals(listOf(Span(0, 3, red, false, false)), spansFor("val a = 1\nvalue = 2", before))
    assertEquals(before.spans, spansFor("val a = 1\nval", before))
    // Text that is not what was coloured with more at its end is plain.
    assertEquals(emptyList<Span>(), spansFor("var a = 1\nval", before))
    assertEquals(emptyList<Span>(), spansFor("val a", before))
    assertEquals(emptyList<Span>(), spansFor("anything", null))
  }

  @Test
  fun `colours are worked out again at most every 150 ms`() {
    assertEquals(0L, highlightWait(now = 10_000, last = null))
    assertEquals(0L, highlightWait(now = 10_000, last = 9_000))
    assertEquals(150L, highlightWait(now = 10_000, last = 10_000))
    assertEquals(50L, highlightWait(now = 10_100, last = 10_000))
    assertEquals(0L, highlightWait(now = 10_150, last = 10_000))
    // A clock that went back does not hold the colours up for longer than the one wait.
    assertEquals(150L, highlightWait(now = 5_000, last = 10_000))
  }

  @Test
  fun `colours are kept by code, language and scheme, up to a size`() {
    val cache = HighlightCache(maxChars = 20)
    val spans = listOf(Span(0, 3, red, false, false))
    cache.put("val a = 1", "a.kt", 1, spans)
    assertEquals(spans, cache.get("val a = 1", "a.kt", 1))
    assertNull(cache.get("val a = 1", "a.ts", 1))
    assertNull(cache.get("val a = 1", "a.kt", 2))
    assertNull(cache.get("val a = 2", "a.kt", 1))
    cache.put("val b = 2 // 0123", "a.kt", 1, emptyList())
    assertNull(cache.get("val a = 1", "a.kt", 1))
    assertEquals(emptyList<Span>(), cache.get("val b = 2 // 0123", "a.kt", 1))
    // What is larger than the whole cache is not kept.
    cache.put("x".repeat(21), "a.kt", 1, spans)
    assertNull(cache.get("x".repeat(21), "a.kt", 1))
    assertTrue(cache.chars <= 20)
  }

  @Test
  fun `the lines of a diff that add and remove are told from its heads and from the rest`() {
    val diff = "diff --git a/x b/x\n--- a/x\n+++ b/x\n@@ -1,2 +1,2 @@\n context\n-old\n+new\n\n+\n-"
    assertEquals(
      listOf(null, null, null, null, null, DiffSide.REMOVED, DiffSide.ADDED, null, DiffSide.ADDED, DiffSide.REMOVED),
      diffSides(diff),
    )
    assertEquals(listOf<DiffSide?>(null), diffSides(""))
  }

  @Test
  fun `while a diff arrives its last line has no ground yet`() {
    val before = Highlighted("+a\n-b\n+", emptyList(), listOf(DiffSide.ADDED, DiffSide.REMOVED, DiffSide.ADDED))
    assertEquals(before.sides, diffSidesFor("+a\n-b\n+", before))
    assertEquals(listOf(DiffSide.ADDED, DiffSide.REMOVED), diffSidesFor("+a\n-b\n++ b", before))
    assertEquals(emptyList<DiffSide?>(), diffSidesFor("+a\n+b\n+", before))
    assertEquals(emptyList<DiffSide?>(), diffSidesFor("+a", null))
  }

  @Test
  fun `how a block is drawn is told from its length and its start alone`() {
    val before = Highlighted("val a = 1", emptyList())
    assertEquals(Drawn.SAME, drawnAs("val a = 1", before))
    assertEquals(Drawn.GROWN, drawnAs("val a = 1\nval b", before))
    assertEquals(Drawn.PLAIN, drawnAs("var a = 1\nval b", before))
    assertEquals(Drawn.PLAIN, drawnAs("val a", before))
    assertEquals(Drawn.PLAIN, drawnAs("val a = 1", null))
    // A block that has grown past the limit is plain at once: the colours of its start do not stay until the next ones.
    val large = Highlighted("a".repeat(HIGHLIGHT_MAX_CHARS), emptyList())
    assertEquals(Drawn.SAME, drawnAs(large.code, large))
    assertEquals(Drawn.PLAIN, drawnAs(large.code + "a", large))
  }

  @Test
  fun `a line of 5000 characters stays whatever ends it, and the line break of a long line stays whole`() {
    val edge = "y".repeat(5000)
    assertEquals("$edge\r\nz", withoutLongLines("$edge\r\nz").text)
    val long = "y".repeat(5001)
    val lexed = withoutLongLines("a\r\n$long\r\nval b")
    assertEquals("a\r\n\r\nval b", lexed.text)
    assertEquals(5001 + 5 to 5001 + 8, lexed.original(5, 8))
  }

  @Test
  fun `inside a hunk a removed line that begins with two dashes is a removed line`() {
    val diff = "--- a/q.sql\n+++ b/q.sql\n@@ -1,2 +1,2 @@\n keep\n--- old\n+++ new\n--- a/r.sql\n+++ b/r.sql\n@@ -1 +1 @@\n-x\n+y"
    assertEquals(
      listOf(null, null, null, null, DiffSide.REMOVED, DiffSide.ADDED, null, null, null, DiffSide.REMOVED, DiffSide.ADDED),
      diffSides(diff),
    )
  }

  @Test
  fun `the names of the functions a Kotlin text declares are found`() {
    fun names(code: String) = declaredFunctions(code).map { code.substring(it.first, it.last + 1) }
    assertEquals(listOf("resolve"), names("fun resolve(token: String, now: Instant): Draft? =\n  links.find(token)"))
    assertEquals(listOf("paste", "attach"), names("class Composer {\n  override fun paste() {}\n  fun attach(file: Path) {}\n}"))
    // With types of its own, and on another type.
    assertEquals(listOf("first", "words", "orEmpty"), names("fun <T> first(all: List<T>) = all[0]\nfun String.words() = split(' ')\nfun <T : Any> List<T>?.orEmpty() = this"))
    // A type of functions, a word that only begins so, and a name in ticks are none.
    assertEquals(emptyList<String>(), names("val a: (fun() -> Unit)? = null\nval funny = fun2(1)\nfun `odd name`() {}"))
    assertEquals(emptyList<String>(), names(""))
    // A tab before the bracket, as a space is.
    assertEquals(listOf("tabbed", "spaced"), names("fun tabbed\t(a: Int) {}\nfun spaced (a: Int) {}"))
  }

  @Test
  fun `a declaration inside a string or a comment is no declaration, whatever colour it has`() {
    fun names(code: String) = declaredFunctions(code).map { code.substring(it.first, it.last + 1) }
    assertEquals(listOf("real"), names("// fun hidden() {}\nfun real() {}"))
    assertEquals(listOf("real"), names("/* fun a() {}\n fun b() {} */ fun real() {}"))
    // A comment in a comment ends where the outer one does.
    assertEquals(listOf("real"), names("/* /* fun a() */ fun b() */\nfun real() {}"))
    assertEquals(listOf("real"), names("val s = \"fun a() \\\" fun b()\"\nfun real() {}"))
    assertEquals(listOf("real"), names("val s = \"\"\"\nfun a() {}\n\"quoted\" fun b()\n\"\"\"\nfun real() {}"))
    // A quote as a character is no start of a string, and a slash alone starts no comment.
    assertEquals(listOf("first", "second"), names("val q = '\"'; fun first() {}\nval d = 4 / 2; fun second() {}"))
    assertEquals(listOf("first", "second"), names("val q = '\\''; fun first() {}\nval e = '\\\\'; fun second() {}"))
    // A string that never ends hides the rest of its line only; a comment that never ends hides the rest.
    assertEquals(listOf("after"), names("val s = \"fun a()\nfun after() {}"))
    assertEquals(emptyList<String>(), names("/* fun a() {}\nfun b() {}"))
    // A string in the braces of a string does not end the outer one.
    assertEquals(listOf("real"), names("val s = \"\${\"fun hidden()\"}\"\nfun real() {}"))
    assertEquals(listOf("real"), names("val s = \"\${ if (a) \"x\" else \"y\" } fun hidden()\"\nfun real() {}"))
    assertEquals(listOf("real"), names("val s = \"\"\"\${ \"\\\"\" + { \"}\" } } fun hidden()\n\"\"\"\nfun real() {}"))
    // Braces that never close hide the rest of the line only, and many of them in each other are still one pass.
    assertEquals(listOf("after"), names("val s = \"\${ fun a()\nfun after() {}"))
    assertEquals(emptyList<String>(), names("\"\${".repeat(2_000) + " fun a() {}"))
    // The same on a line short enough to be looked at: deeper than strings are followed, and still nothing is laid bare.
    val deep = "\"\${".repeat(40) + " fun a() {}"
    assertTrue(deep.length < HIGHLIGHT_MAX_LINE)
    assertEquals(emptyList<String>(), names(deep))
    // A brace in a comment in the braces of a string is no brace.
    assertEquals(listOf("real"), names("val s = \"\"\"\${ /* { */ 1 } fun hidden()\"\"\"\nfun real() {}"))
    assertEquals(listOf("real"), names("val s = \"\"\"\${ 1 // {\n } fun hidden()\"\"\"\nfun real() {}"))
    assertEquals(listOf("real"), names("val s = \"\${ /* \" { */ 1 } fun hidden()\"\nfun real() {}"))
  }

  @Test
  fun `what opens or closes a comment or a string on a line too long to colour still counts`() {
    fun names(code: String) = declaredFunctions(code).map { code.substring(it.first, it.last + 1) }
    val long = "x".repeat(HIGHLIGHT_MAX_LINE + 1)
    assertEquals(listOf("real"), names("/* $long\nfun hidden() {}\n*/\nfun real() {}"))
    assertEquals(listOf("real"), names("/* a\nfun hidden() {}\n$long */\nfun real() {}"))
    assertEquals(listOf("real"), names("val s = \"\"\" $long\nfun hidden() {}\n\"\"\"\nfun real() {}"))
    // Many long lines and many names: each name is found where it stands.
    // Many comments in the braces of a string of one line: each is passed once, and the rest of the line is not read for each.
    // The text is longer than a block that is coloured, so that work that grows with its square shows.
    val comments = "val s = \"\${ " + "/**/ ".repeat(300_000) + "\n"
    val began = System.nanoTime()
    assertEquals(emptyList<String>(), names(comments))
    assertEquals(emptyList<String>(), names("val s = \"\${ " + "/*\n".repeat(60_000)))
    assertTrue((System.nanoTime() - began) / 1_000_000 < 1_500, "took ${(System.nanoTime() - began) / 1_000_000} ms")
    // A line of exactly the limit is looked at, whatever ends it.
    val full = "fun onTheLine() {} //" + "x".repeat(HIGHLIGHT_MAX_LINE - 21)
    assertEquals(HIGHLIGHT_MAX_LINE, full.length)
    assertEquals(listOf("onTheLine", "next"), names("$full\r\nfun next() {}"))
    assertEquals(listOf("onTheLine", "next"), names("$full\nfun next() {}"))
    assertEquals(listOf("next"), names("${full}x\r\nfun next() {}"))
    val many = (1..30).joinToString("\n") { "val v$it = \"$long\"\nfun f$it() {}" }
    assertTrue(many.length < HIGHLIGHT_MAX_CHARS)
    val started = System.nanoTime()
    assertEquals((1..30).map { "f$it" }, names(many))
    assertTrue((System.nanoTime() - started) / 1_000_000 < 3_000)
  }

  @Test
  fun `more spans are added only where nothing is coloured yet, and all stay in order`() {
    val base = listOf(Span(0, 3, 1, false, false), Span(10, 20, 2, false, false))
    val extra = listOf(Span(4, 8, 9, false, false), Span(12, 15, 9, false, false), Span(18, 25, 9, false, false), Span(30, 33, 9, false, false))
    assertEquals(listOf(base[0], extra[0], base[1], extra[3]), withSpans(base, extra))
    assertEquals(base, withSpans(base, emptyList()))
    assertEquals(extra, withSpans(emptyList(), extra))
  }

  @Test
  fun `only Kotlin gets the names of its functions from j3`() {
    assertEquals(true, namesFunctions("a.kt"))
    assertEquals(true, namesFunctions("a.kts"))
    for (file in listOf("a.ts", "a.java", "a.swift", DIFF_FILE, "Makefile", "kt")) assertEquals(false, namesFunctions(file), file)
  }

  @Test
  fun `the search for names is bounded on a text made to be slow, and passes over lines too long to colour`() {
    // Each `fun` is followed by a long run that could be a type and never ends in a name: the work stays linear.
    // The lines are below the limit of a line, so every `fun` of them is looked at.
    val line = "fun ".repeat(1_000)
    assertTrue(line.length < HIGHLIGHT_MAX_LINE)
    val hostile = (line + "\n").repeat(49)
    val started = System.nanoTime()
    assertEquals(emptyList<IntRange>(), declaredFunctions(hostile))
    assertEquals(emptyList<IntRange>(), declaredFunctions(("fun <".repeat(900) + "\n").repeat(40)))
    assertEquals(emptyList<IntRange>(), declaredFunctions(("/* \" ' ".repeat(700) + "\n").repeat(40)))
    val wide = "fun " + "a, ".repeat(1_500) + "\n"
    declaredFunctions(wide.repeat(40))
    assertTrue((System.nanoTime() - started) / 1_000_000 < 3_000, "took ${(System.nanoTime() - started) / 1_000_000} ms")
    // A name on a line over the limit is not looked for; one after that line is found where it stands in the code.
    val long = "val x = \"" + "y".repeat(HIGHLIGHT_MAX_LINE) + "\"; fun hidden() {}\nfun shown() {}"
    val found = declaredFunctions(long)
    assertEquals(listOf("shown"), found.map { long.substring(it.first, it.last + 1) })
    // A type of its own that has a type in it.
    val nested = "fun <T : Comparable<T>> choose(value: T) = value"
    assertEquals(listOf("choose"), declaredFunctions(nested).map { nested.substring(it.first, it.last + 1) })
  }
}
