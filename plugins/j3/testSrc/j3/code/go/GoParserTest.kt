package j3.code.go

import j3.code.Decl
import j3.code.FileSymbols
import j3.code.SymbolKind
import j3.code.TokKind
import j3.code.synthetic
import j3.code.torture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GoParserTest {
  private fun parse(text: String): FileSymbols = goParse(text)

  private fun FileSymbols.one(name: String, kind: SymbolKind? = null): Decl =
    decls.single { it.name == name && (kind == null || it.kind == kind) }

  private fun FileSymbols.names(kind: SymbolKind): List<String> = decls.filter { it.kind == kind }.map { it.name }

  private val store = "package store\n\ntype Store struct{ db *DB }\n\nfunc (s *Store) Save(o Order) error { return nil }\n\n" +
                      "func New() *Store { return &Store{} }\n\nconst Max = 3"

  @Test
  fun `declarations of a file`() {
    val file = parse(store)
    assertEquals("store", file.unit)
    assertFalse(file.broken)
    val type = file.one("Store")
    assertEquals(SymbolKind.TYPE to 3, type.kind to type.line)
    assertTrue(type.exported)
    assertEquals("type Store struct{ db *DB }", type.head)
    val db = file.one("db")
    assertEquals(Triple(SymbolKind.FIELD, "Store", "DB"), Triple(db.kind, db.owner, db.type))
    val save = file.one("Save")
    assertEquals(Triple(SymbolKind.METHOD, "Store", 5), Triple(save.kind, save.owner, save.line))
    assertNull(save.scope)
    assertEquals(store.indexOf("Save"), save.start)
    val body = store.indexOf("return nil")
    for (name in listOf("s", "o")) {
      val parameter = file.one(name)
      assertEquals(SymbolKind.PARAMETER, parameter.kind)
      assertTrue(body in parameter.scope!!, "$name is seen in the body")
      assertFalse(store.indexOf("New") in parameter.scope!!, "$name is not seen after it")
    }
    assertEquals("Store", file.one("s").type)
    assertEquals("Order", file.one("o").type)
    val new = file.one("New")
    assertEquals(SymbolKind.FUNCTION to 7, new.kind to new.line)
    val max = file.one("Max")
    assertEquals(SymbolKind.CONSTANT to 9, max.kind to max.line)
    assertEquals(listOf("DB", "Store", "Order", "error", "nil", "Store", "Store"), file.uses.map { it.name })
  }

  @Test
  fun `generics, grouped declarations and raw strings`() {
    val text = "package a\n\nfunc Map[T, U any](in []T, f func(T) U) []U { return nil }\n\nvar ( a = 1; b = 2 )\n\n" +
               "const (\n\tOne = iota\n\tTwo\n)\n\nvar text = `\nfunc fake() {\n`\n\ntype Pair[K comparable, V any] struct { Key K; Val V }\n" +
               "type (\n\tID string\n\tAlias = store.Store\n)\ntype Grid [4]int\n"
    val file = parse(text)
    assertFalse(file.broken)
    assertEquals(listOf("Map"), file.names(SymbolKind.FUNCTION))
    assertEquals(listOf("a", "b", "text"), file.names(SymbolKind.VARIABLE))
    assertEquals(listOf("One", "Two"), file.names(SymbolKind.CONSTANT))
    assertTrue(file.decls.none { it.name == "fake" })
    assertEquals(listOf("in", "f"), file.names(SymbolKind.PARAMETER))
    val t = file.decls.first { it.name == "T" }
    assertEquals(SymbolKind.TYPE, t.kind)
    assertNotNull(t.scope, "a type parameter is seen in its function only")
    assertEquals(listOf("Key", "Val"), file.names(SymbolKind.FIELD))
    assertNull(file.one("Key").type, "a type parameter is no type that can be followed")
    assertEquals("string", file.one("ID").type)
    assertEquals("store.Store", file.one("Alias").type)
    assertNull(file.one("Grid").scope)
    assertTrue(file.decls.none { it.name == "K" && it.scope == null })
  }

  @Test
  fun `imports, their aliases and their names`() {
    val file = parse("package a\n\nimport (\n\t\"fmt\"\n\tlibx \"example.com/lib/x\"\n\t_ \"embed\"\n\t. \"math\"\n\t\"gopkg.in/yaml.v3\"\n\t\"example.com/geo/v2\"\n)\nimport \"os\"\n")
    assertEquals(listOf(null to "fmt", "libx" to "example.com/lib/x", "_" to "embed", "." to "math", null to "gopkg.in/yaml.v3",
                        null to "example.com/geo/v2", null to "os"), file.imports.map { it.alias to it.target })
    assertEquals(listOf("fmt", "libx", "yaml", "geo", "os"), file.names(SymbolKind.IMPORT))
    assertEquals(emptyList<String>(), file.uses.map { it.name })
  }

  @Test
  fun `locals, their scopes and what a second short declaration means`() {
    val text = """
      package a

      func run(in []int) (total int, err error) {
          x, err := load()
          y, err := load()
          if v, ok := m[x]; ok {
              total += v
          } else {
              total -= v
          }
          for i, item := range in {
              var local Store
              _ = i + item
              _ = local
          }
          switch kind := y.(type) {
          case int:
              _ = kind
          }
          fn := func(a int) int { return a + x }
          s := &Store{}
          p := new(pkg.Point)
          const limit = 3
          return
      }
    """.trimIndent()
    val file = parse(text)
    assertFalse(file.broken)
    assertEquals(1, file.decls.count { it.name == "err" }, "err is the result; the short declarations use it")
    assertEquals(SymbolKind.PARAMETER, file.one("err").kind)
    assertEquals(listOf("x", "y", "v", "ok", "i", "item", "local", "kind", "fn", "s", "p"), file.names(SymbolKind.VARIABLE))
    val v = file.one("v")
    assertTrue(text.indexOf("total += v") in v.scope!!)
    assertTrue(text.indexOf("total -= v") in v.scope!!, "an if's own name is seen in its else")
    assertFalse(text.indexOf("for i, item") in v.scope!!)
    val item = file.one("item")
    assertTrue(text.indexOf("_ = i + item") in item.scope!!)
    assertFalse(text.indexOf("switch kind") in item.scope!!)
    assertTrue(text.indexOf("_ = kind") in file.one("kind").scope!!)
    assertEquals("Store", file.one("local").type)
    assertEquals("Store", file.one("s").type)
    assertEquals("pkg.Point", file.one("p").type)
    assertEquals("()${text.indexOf("load()")}:load#0", file.one("x").type, "a call's first result, for the rules to work out")
    assertEquals("()${text.lastIndexOf("load()")}:load#0", file.one("y").type)
    assertEquals("range:${text.indexOf("in {")}:in#1", file.one("item").type)
    val switched = text.indexOf("_ = kind")
    assertTrue(file.one("kind").type!!.startsWith("case:") && "=int;" in file.one("kind").type!!, "found ${file.one("kind").type}")
    assertTrue(switched > 0)
    val a = file.one("a")
    assertTrue(text.indexOf("return a + x") in a.scope!!)
    assertFalse(text.indexOf("s := &Store") in a.scope!!)
    assertEquals(SymbolKind.CONSTANT, file.one("limit").kind)
    assertNotNull(file.one("limit").scope)
  }

  @Test
  fun `uses carry what stands before the dot`() {
    val file = parse("package a\n\nfunc f() {\n\ts.db.Query(1)\n\tg().Save()\n\txs[0].Name = pkg.Max\n\t_ = Store{db: 1, hits: h}\n\t_ = map[string]int{key: 1}\n\t_ = []pkg.Item{{Name: n}}\n}\n")
    fun use(name: String, nth: Int = 0) = file.uses.filter { it.name == name }[nth]
    assertEquals(null to false, use("s").qualifier to use("s").member)
    assertEquals("s" to true, use("db").qualifier to use("db").member)
    assertEquals("s.db" to true, use("Query").qualifier to use("Query").member)
    assertEquals(null to true, use("Save").qualifier to use("Save").member)
    assertEquals(null to true, use("Name").qualifier to use("Name").member)
    assertEquals("pkg" to true, use("Max").qualifier to use("Max").member)
    assertEquals("Store{}" to true, use("db", 1).qualifier to use("db", 1).member, "a key of a literal says which type's literal")
    assertEquals("Store{}" to true, use("hits").qualifier to use("hits").member)
    assertEquals(null to false, use("h").qualifier to use("h").member)
    assertEquals(null to false, use("key").qualifier to use("key").member, "a key of a map literal is a plain name")
    assertEquals("pkg.Item{}" to true, use("Name", 1).qualifier to use("Name", 1).member)
    assertEquals(null to false, use("n").qualifier to use("n").member)
  }

  @Test
  fun `structs, interfaces and what they embed`() {
    val text = "package a\n\ntype Handler struct {\n\t*store.Store\n\tLogger\n\tlog, out Logger `json:\"log\"`\n\tinner struct{ deep int }\n\tcb func(code int) error\n}\n\n" +
               "type Saver interface {\n\tio.Closer\n\tSave(o Order) (n int, err error)\n\tLoad() Order\n}\n"
    val file = parse(text)
    assertFalse(file.broken)
    assertEquals(listOf("Store", "Logger", "log", "out", "inner", "cb"), file.decls.filter { it.owner == "Handler" }.map { it.name })
    assertEquals("store.Store", file.one("Store").type)
    assertEquals("Logger", file.one("out").type)
    assertEquals(SymbolKind.INTERFACE, file.one("Saver").kind)
    assertEquals(listOf("Closer", "Save", "Load"), file.decls.filter { it.owner == "Saver" }.map { it.name })
    assertEquals("io.Closer", file.one("Closer").type)
    assertTrue(file.decls.none { it.name == "deep" }, "a field of a nameless struct belongs to nothing that can be named")
    val used = file.uses.map { it.name }
    assertTrue(used.containsAll(listOf("store", "Store", "Logger", "io", "Closer", "Order")), used.toString())
    assertTrue(used.none { it in setOf("deep", "code", "o", "n", "err", "log", "out", "Save") }, used.toString())
  }

  @Test
  fun `a half-written file still gives what follows the open brace`() {
    val text = "package a\n\nfunc first() {\n\tif x {\n\t\ty := \"open\n\nfunc second() int { return 1 }\n\ntype After struct{}\n"
    val file = parse(text)
    assertTrue(file.broken)
    assertEquals(listOf("first", "second"), file.names(SymbolKind.FUNCTION))
    assertNull(file.one("second").scope)
    assertEquals(listOf("After"), file.names(SymbolKind.TYPE))
    for (text in listOf("", "package", "package a\nfunc", "func (", "func (s *Store", "type", "type X", "var (", "import (\n\"a", "x := ", "}", ")))", "func f() { /* open")) {
      parse(text)
    }
  }

  @Test
  fun `statements end where Go ends them`() {
    val kinds = goTokens("x := 1\nreturn\ny++ // c\nz(\n)\n").map { it.kind }
    assertEquals(4, kinds.count { it == TokKind.SEMI })
    assertEquals(1, kinds.count { it == TokKind.COMMENT })
    assertEquals(listOf(TokKind.IDENT, TokKind.PUNCT, TokKind.STRING, TokKind.SEMI), goTokens("a = \"x \\\" y\"").map { it.kind })
    assertTrue(goLex("a = \"open").open)
    assertTrue(goLex("/* open").open)
    assertTrue(goLex("a = `open").open)
    assertFalse(goLex("a = 'x' // \"\n").open)
  }

  private fun open(text: String): Boolean {
    val lexed = goLex(text)
    if (lexed.open) return true
    val stack = ArrayList<Char>()
    for (token in lexed.tokens) {
      if (token.kind != TokKind.PUNCT || token.end - token.start != 1) continue
      when (val c = text[token.start]) {
        '(', '[', '{' -> stack += c
        ')', ']', '}' -> {
          val want = when (c) { ')' -> '('; ']' -> '['; else -> '{' }
          if (stack.isEmpty() || stack.removeLast() != want) return true
        }
      }
    }
    return stack.isNotEmpty()
  }

  @Test
  fun `results, slices and maps are written for the rules`() {
    val text = "package a\n\nfunc Open(name string) (*Store, error) { return nil, nil }\n\nfunc New() *Store { return nil }\n\n" +
               "func Pair() (a, b int) { return }\n\nfunc Many() map[string]*pkg.Order { return nil }\n\nfunc none() {}\n\n" +
               "type S struct {\n\tItems []Item\n\tGrid [4]*Cell\n\tByID map[int]Item\n}\n\nfunc v(xs ...Item) {}\n"
    val file = parse(text)
    assertEquals("Store,error", file.one("Open").type)
    assertEquals("Store", file.one("New").type)
    assertEquals("int,int", file.one("Pair").type)
    assertEquals("map[string]pkg.Order", file.one("Many").type)
    assertNull(file.one("none").type)
    assertEquals("[]Item", file.one("Items").type)
    assertEquals("[]Cell", file.one("Grid").type)
    assertEquals("map[int]Item", file.one("ByID").type)
    assertEquals("[]Item", file.one("xs").type)
  }

  @Test
  fun `every prefix of every fixture file parses`() {
    for ((path, text) in GO_SHOP + GO_LIB) {
      if (!path.endsWith(".go")) continue
      parse(text)
      assertFalse(parse(text).broken, path)
      var length = 0
      while (length <= text.length) {
        val prefix = text.substring(0, length)
        var best = Long.MAX_VALUE
        var found: FileSymbols? = null
        // The best of three: a pause of the machine is not the parser's time.
        repeat(3) {
          if (best > 20_000_000) {
            val started = System.nanoTime()
            found = parse(prefix)
            best = minOf(best, System.nanoTime() - started)
          }
        }
        assertTrue(best <= 20_000_000) { "$path cut at $length took ${best / 1_000_000} ms" }
        assertEquals(open(prefix), found!!.broken) { "$path cut at $length: broken only where a brace, string or comment is open" }
        length += 7
      }
    }
  }

  private val pieces = listOf(
    "func ", "func (s *Store) Save(", "type ", "struct {", "interface {", "var (", "const ", "import (", " := ", "if x := f(); x {", "for i := range ", "switch v := x.(type) {",
    "case ", "} else {", "map[string]", "[]T{", "&Store{", "a.b.c", "x, y", "\"str", "`raw", "'r", "/* c", "// c\n", "\n", "{", "}", "(", ")", "[", "]", ",", ";", ".", ":", "...", "<-", "*", "é", "\u0000",
    "package p\n", "return ", "go func() {", "defer ", "chan ", "T[int]", "0x1F", "1.5e+3", "\\", "_", "name: value,",
    "var x ", "type x[T any] ", "if x {} else ", "x := ", "const c = ", "L: ", "func f(a int) ", "import \"a\" ", "struct { a int } ",
  )

  @Test
  fun `nothing makes the parser fall over`() {
    torture(::goParse, (GO_SHOP + GO_LIB).filterKeys { it.endsWith(".go") }.values.toList(), pieces)
  }

  @Test
  fun `the wrapped parser answers even when its insides fail`() {
    val file = GoParser.parse("package a\nfunc A() {}\n", "a.go")
    assertEquals(listOf("A"), file.decls.map { it.name })
  }

  @Test
  fun `speed on a synthetic corpus`() {
    val samples = GO_SHOP.filterKeys { it.endsWith(".go") }.values.map { it.replace("Save", "SaveNAME").replace("helper", "helperNAME") }
    val files = (0 until 300).map { synthetic(samples, 8_000, it) }
    for (file in files.take(40)) parse(file)
    val bytes = files.sumOf { it.length.toLong() }
    val started = System.nanoTime()
    var names = 0
    for (file in files) names += parse(file).decls.size
    val seconds = (System.nanoTime() - started) / 1e9
    println("j3 nav speed go: ${files.size} files, ${bytes / 1_000} kB, ${"%.0f".format(files.size / seconds)} files/s, ${"%.1f".format(bytes / 1e6 / seconds)} MB/s, $names declarations")
    assertTrue(bytes / 1e6 / seconds > 1.0, "slower than 1 MB/s")
  }

  @Test
  fun `a name is not seen in the value it is declared with`() {
    val text = "package p\n\nvar x = 1\n\nfunc f() {\n\tx := x + 1\n\t_ = x\n\tvar y = y0(x)\n\tif z := x; z > 0 {\n\t\t_ = z\n\t}\n\tfor i, v := range list {\n\t\t_ = i + v\n\t}\n}\n"
    val file = parse(text)
    val local = file.decls.single { it.name == "x" && it.scope != null }
    assertFalse(text.indexOf("x + 1") in local.scope!!, "the right side still means the outer x")
    assertTrue(text.indexOf("_ = x") + 4 in local.scope!!)
    assertFalse(text.indexOf("y0(x)") in file.one("y").scope!!)
    val z = file.one("z")
    assertTrue(text.indexOf("z > 0") in z.scope!!)
    assertTrue(text.indexOf("_ = z") + 4 in z.scope!!)
    assertTrue(text.indexOf("_ = i + v") + 4 in file.one("i").scope!!)
    assertTrue(text.indexOf("_ = i + v") + 8 in file.one("v").scope!!)
  }

  @Test
  fun `a header's name and a body's name of the same spelling are two`() {
    val text = "package p\n\nfunc f(ok bool) {\n\tif x := 1; x > 0 {\n\t\tx, y := 2, 3\n\t\t_, _ = x, y\n\t}\n\tq := 1\n\tif ok{ q := 2; _ = q }\n\t_ = q\n}\n"
    val file = parse(text)
    assertEquals(2, file.decls.count { it.name == "x" })
    val inner = file.decls.filter { it.name == "x" }.minByOrNull { it.scope!!.last - it.scope!!.first }!!
    assertEquals(text.indexOf("x, y := 2"), inner.start)
    assertEquals(2, file.decls.count { it.name == "q" }, "a brace right after a plain name in a header opens the body")
  }

  @Test
  fun `a label is no use of a name, and a literal's key says that it is one`() {
    val file = parse("package p\n\nvar L int\n\nfunc f() {\nL:\n\tfor {\n\t\tbreak L\n\t}\n\tgoto L\n\t_ = L\n\t_ = M{K: 1}\n}\n")
    assertEquals(1, file.uses.count { it.name == "L" }, "only the plain use is one")
    val key = file.uses.single { it.name == "K" }
    assertEquals("M{}" to true, key.qualifier to key.member)
  }

  @Test
  fun `function literals in a header full of names take time in proportion`() {
    val count = 120_000
    val text = StringBuilder("package p\n\nfunc f() {\n\tif ")
    for (i in 0 until count) text.append("a").append(i).append(" := 0; ")
    for (i in 0 until count) text.append("func() {}(); ")
    text.append("true {}\n}\n")
    val source = text.toString()
    parse("package p\n")
    val started = System.nanoTime()
    val file = parse(source)
    val took = (System.nanoTime() - started) / 1_000_000
    println("j3 nav header literals: $took ms")
    assertTrue(file.decls.size >= count)
    assertTrue(took <= 2_000) { "took $took ms" }
  }
}
