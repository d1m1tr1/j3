package j3.code.go

import j3.code.C
import j3.code.Click
import j3.code.E
import j3.code.IndexLimits
import j3.code.IndexView
import j3.code.N
import j3.code.O
import j3.code.OverlayIndex
import j3.code.Resolution
import j3.code.indexOfTexts
import j3.code.offsetOf
import j3.code.resolve
import j3.code.runClicks
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GoClicksTest {
  private val table = listOf(
    // cmd/main.go
    Click("cmd/main.go", "s := store.New()", "New", E("store/store.go", "func New()", line = 7)),
    Click("cmd/main.go", "s := store.New()", "store", E("cmd/main.go", "\"example.com/shop/store\"")),
    Click("cmd/main.go", "s.Save(o); err", "s", E("cmd/main.go", "s := store.New()")),
    Click("cmd/main.go", "s.Save(o); err", "Save", E("store/store.go", "func (s *Store) Save", line = 5)),
    Click("cmd/main.go", "fmt.Println(err)", "Println", O("fmt")),
    Click("cmd/main.go", "fmt.Println(err)", "err", E("cmd/main.go", "if err := s.Save(o)")),
    Click("cmd/main.go", "fmt.Println(err)", "fmt", E("cmd/main.go", "\"fmt\"")),
    Click("cmd/main.go", "os.Exit(1)", "Exit", O("os")),
    Click("cmd/main.go", "t.Save(o)", "Save", E("store/store.go", "func (s *Store) Save", line = 5)),
    Click("cmd/main.go", "u.Save(o)", "Save", E("store/store.go", "func (s *Store) Save", line = 5)),
    Click("cmd/main.go", "var t store.Store", "Store", E("store/store.go", "type Store struct")),
    Click("cmd/main.go", "n := helper(store.Max)", "helper", E("cmd/util.go", "func helper(")),
    Click("cmd/main.go", "n := helper(store.Max)", "Max", E("store/store.go", "const Max", line = 9)),
    Click("cmd/main.go", "geo.Dist(1, 2)", "Dist", E("internal/geo/v2/geo.go", "func Dist(")),
    Click("cmd/main.go", "geo.Dist(1, 2)", "geo", E("cmd/main.go", "\"example.com/shop/internal/geo/v2\"")),
    Click("cmd/main.go", "libx.Hello()", "Hello", E("x/x.go", "func Hello()", root = LIB)),
    Click("cmd/main.go", "libx.Hello()", "libx", E("cmd/main.go", "libx \"example.com/lib/x\"")),
    Click("cmd/main.go", "y.Do()", "Do", E("vendor/github.com/x/y/y.go", "func Do()", line = 4)),
    Click("cmd/main.go", "z.Run()", "Run", O("github.com/none/z")),
    Click("cmd/main.go", "cfg := config{verbose: true}", "config", E("cmd/util.go", "type config struct")),
    Click("cmd/main.go", "cfg := config{verbose: true}", "verbose", E("cmd/util.go", "verbose bool")),
    Click("cmd/main.go", "if cfg.verbose {", "verbose", E("cmd/util.go", "verbose bool")),
    Click("cmd/main.go", "if cfg.verbose {", "cfg", E("cmd/main.go", "cfg := config{")),
    Click("cmd/main.go", "n := n + 1", "n", E("cmd/main.go", "n := n + 1")),
    Click("cmd/main.go", "_ = n\n", "n", E("cmd/main.go", "n := n + 1")),
    Click("cmd/main.go", "(code, n)", "n", E("cmd/main.go", "n := helper(")),
    Click("cmd/main.go", "fmt.Sprint(code, n)", "code", E("cmd/main.go", "run(func(code int) string {")),
    Click("cmd/main.go", "range o.Items", "Items", E("store/store.go", "Items []Item")),
    Click("cmd/main.go", "range o.Items", "o", E("cmd/main.go", "o := store.Order{")),
    Click("cmd/main.go", "fmt.Println(i, item.Name)", "Name", E("store/store.go", "type Item struct{ Name string }")),
    Click("cmd/main.go", "fmt.Println(i, item.Name)", "item", E("cmd/main.go", "for i, item := range")),
    Click("cmd/main.go", "`store.New() in a raw string`", "New", N),
    Click("cmd/main.go", "// main wires the Store together.", "Store", N),
    Click("cmd/main.go", "_ = store.Shared.Save", "Save", E("store/store.go", "func (s *Store) Save")),
    Click("cmd/main.go", "_ = store.Shared.Save", "Shared", E("store/store.go", "var Shared Store")),
    Click("cmd/main.go", "sv.Save(o)", "Save", E("store/store.go", "Save(o Order) error")),
    Click("cmd/main.go", "var sv store.Saver = u", "Saver", E("store/store.go", "type Saver interface")),
    Click("cmd/main.go", "var sv store.Saver = u", "u", E("cmd/main.go", "u := &store.Store{}")),
    Click("cmd/main.go", "defer cleanup()", "cleanup", N),
    Click("cmd/main.go", "run(func(code int)", "run", E("cmd/main.go", "func run(f func(int) string)")),
    Click("cmd/main.go", "o := store.Order{ID: 1}", "ID", E("store/store.go", "ID    int")),
    Click("cmd/main.go", "o := store.Order{ID: 1}", "Order", E("store/store.go", "type Order struct")),
    Click("cmd/main.go", "return f(0)", "f", E("cmd/main.go", "func run(f func(int) string)")),
    Click("cmd/main.go", "code int) string {", "string", O("string")),
    // cache/cache.go
    Click("cache/cache.go", "return c.inner.Save(o)", "Save", E("store/store.go", "func (s *Store) Save", line = 5)),
    Click("cache/cache.go", "return c.inner.Save(o)", "inner", E("cache/cache.go", "inner *store.Store")),
    Click("cache/cache.go", "return c.inner.Save(o)", "c", E("cache/cache.go", "func (c *Cache) Save(")),
    Click("cache/cache.go", "c.hits++", "hits", E("cache/cache.go", "hits  int")),
    Click("cache/cache.go", "Save(o store.Order) error", "Order", E("store/store.go", "type Order struct")),
    Click("cache/cache.go", "func (c *Cache) Hits()", "Cache", E("cache/cache.go", "type Cache struct")),
    // api/handler.go
    Click("api/handler.go", "h.log.Log(\"handle\")", "Log", E("api/handler.go", "Log(msg string)")),
    Click("api/handler.go", "return h.Save(o)", "Save", E("store/store.go", "func (s *Store) Save", line = 5)),
    Click("api/handler.go", "if h.limit > store.Max", "limit", E("api/handler.go", "limit int")),
    Click("api/handler.go", "errors.New(\"limit\")", "New", O("errors")),
    Click("api/handler.go", "total := Generated(h.limit)", "Generated", N),
    Click("api/handler.go", "make([]U, 0", "U", E("api/handler.go", "func Map[T, U any]")),
    Click("api/handler.go", "append(out, f(v))", "f", E("api/handler.go", "func Map[T, U any]")),
    Click("api/handler.go", "append(out, f(v))", "v", E("api/handler.go", "for _, v := range in")),
    Click("api/handler.go", "append(out, f(v))", "out", E("api/handler.go", "out := make(")),
    Click("api/handler.go", "len(in))", "len", O("len")),
    Click("api/handler.go", "*store.Store\n", "Store", E("store/store.go", "type Store struct")),
    Click("api/handler.go", "log   Logger", "Logger", E("api/handler.go", "type Logger interface")),
    Click("api/handler.go", "Handle(o store.Order)", "Handle", E("api/handler.go", "func (h *Handler) Handle(")),
    // store
    Click("store/files.go", "return open() +", "open", C(2, "store/file_darwin.go")),
    Click("store/files.go", "s.db.Query(\"all\")", "Query", E("store/store.go", "func (d *DB) Query(")),
    Click("store/files.go", "s.db.Query(\"all\")", "db", E("store/store.go", "type Store struct{ db *DB }")),
    Click("store/store.go", "return o, err\n", "err", E("store/store.go", "func (s *Store) load(")),
    Click("store/store.go", "count++", "count", E("store/store.go", "count   int")),
    Click("store/store.go", "o.ID = id", "ID", E("store/store.go", "ID    int")),
    Click("store/store.go", "len(d.name)", "name", E("store/store.go", "name string")),
    Click("store/store.go", "Default = New()", "New", E("store/store.go", "func New()")),
    Click("store/store.go", "[]Item", "Item", E("store/store.go", "type Item struct")),
    Click("store/store_test.go", "s := New()", "New", E("store/store.go", "func New()")),
    Click("store/store_test.go", "t *testing.T", "T", O("testing")),
    Click("store/ext_test.go", "fresh := store.New()", "New", E("store/store.go", "func New()")),
    // N11 (cmd/more.go): a call's result by its position, a range's element, a type switch's case, a conversion, a dot import, generics.
    Click("cmd/more.go", "db := st.Orders()", "Orders", E("store/open.go", "func (s *Store) Orders()")),
    Click("cmd/more.go", "db := st.Orders()", "st", E("cmd/more.go", "st, err := store.Open(")),
    Click("cmd/more.go", "_ = ord.Items", "Items", E("store/store.go", "Items []Item")),
    Click("cmd/more.go", "_ = ptr.ID", "ID", E("store/store.go", "ID    int")),
    Click("cmd/more.go", "_ = b.Get()", "Get", E("store/open.go", "func (b *Box[T]) Get()")),
    Click("cmd/more.go", "{Value: 1}", "Value", E("store/open.go", "type Box[T any] struct{ Value T }")),
    Click("cmd/more.go", "store.Box[int]{", "Box", E("store/open.go", "type Box[T any]")),
    Click("cmd/more.go", "conv.Save(store.Order{})", "Save", E("store/store.go", "func (s *Store) Save", line = 5)),
    Click("cmd/more.go", "    v.Save(store.Order{})", "Save", E("store/store.go", "func (s *Store) Save", line = 5)),
    Click("cmd/more.go", "_ = v.Boxes", "Boxes", E("store/open.go", "type Shelf struct")),
    Click("cmd/more.go", "_ = it.Name", "Name", E("store/store.go", "type Item struct{ Name string }")),
    Click("cmd/more.go", "_ = v.Save", "Save", C(3, "store/store.go")),
    Click("cmd/more.go", "_ = v\n", "v", E("cmd/more.go", "switch v := x.(type)")),
    Click("cmd/more.go", "Check(1)", "Check", E("testkit/kit.go", "func Check(")),
    Click("cmd/more.go", "Expect(2)", "Expect", O("github.com/onsi/gomega")),
    Click("cmd/more.go", "var kit Kit", "Kit", E("testkit/kit.go", "type Kit struct")),
    Click("cmd/more.go", "kit.Probe()", "Probe", E("testkit/kit.go", "func (k *Kit) Probe()")),
    Click("cmd/more.go", "_ = store.Default.Save", "Save", E("store/store.go", "func (s *Store) Save", line = 5)),
    Click("cmd/more.go", "got.Save(store.Order{})", "Save", E("store/store.go", "Save(o Order) error")),
  )

  private val shop = indexOfTexts(SHOP, GO_SHOP) { GoParser }
  private val lib = indexOfTexts(LIB, GO_LIB) { GoParser }

  private fun run(views: List<IndexView>, rows: List<Click>, files: Map<String, String>): Map<String, Int> =
    runClicks("go", views, rows, files, GoParser, GoRules)

  @Test
  fun `the click table`() {
    assertTrue(table.size >= 40, "at least 40 rows")
    val counts = run(listOf(shop, lib), table, GO_SHOP)
    assertEquals(0, counts["wrong"])
    assertTrue(GO_SHOP.filterKeys { it.endsWith(".go") }.all { !GoParser.parse(it.value, it.key).broken }, "every fixture file parses clean")
  }

  @Test
  fun `the generated file and the vendored folder are not in the index, a file named vendor is`() {
    assertTrue("api/gen.go" !in shop.paths())
    assertTrue(shop.paths().none { it.startsWith("vendor/") })
    val odd = indexOfTexts("/o", mapOf("src/vendor.go" to "package src\n\nfunc V() {}\n", "vendored/a.go" to "package vendored\n\nfunc W() {}\n")) { GoParser }
    assertEquals(setOf("src/vendor.go", "vendored/a.go"), odd.paths().toSet())
  }

  @Test
  fun `in a worktree the same clicks land in the worktree, and a changed file is the one seen`() {
    // The worktree changed store/store.go (New moved down a line); every other file is shared with the main checkout.
    val changed = GO_SHOP.getValue("store/store.go").replace("func New()", "// New makes a Store.\nfunc New()")
    val own = indexOfTexts("/w/t1", GO_SHOP.filterKeys { !it.endsWith(".go") } + ("store/store.go" to changed)) { GoParser }
    val worktree = OverlayIndex("/w/t1", shop, own, shop.paths().filter { it != "store/store.go" }.toSet())
    val files = GO_SHOP + ("store/store.go" to changed)
    val rows = listOf(
      Click("cmd/main.go", "s := store.New()", "New", E("store/store.go", "func New()", root = "/w/t1", line = 8)),
      Click("cmd/main.go", "s.Save(o); err", "Save", E("store/store.go", "func (s *Store) Save", root = "/w/t1")),
      Click("cmd/more.go", "_ = v.Save", "Save", C(3, "store/store.go")),
      Click("cmd/main.go", "n := helper(store.Max)", "helper", E("cmd/util.go", "func helper(", root = "/w/t1")),
      Click("cache/cache.go", "return c.inner.Save(o)", "Save", E("store/store.go", "func (s *Store) Save", root = "/w/t1")),
      Click("store/files.go", "return open() +", "open", C(2, "store/file_darwin.go")),
    )
    run(listOf(worktree, lib), rows, files)
    val found = resolve(listOf(worktree, lib), "cmd/more.go", GoParser.parse(files.getValue("cmd/more.go"), "cmd/more.go"),
                        offsetOf(files.getValue("cmd/more.go"), "_ = v.Save", "Save"), GoRules, IndexLimits()) as Resolution.Candidates
    assertTrue(found.targets.all { it.root == "/w/t1" }, "no candidate is the main checkout's copy")
  }
}
