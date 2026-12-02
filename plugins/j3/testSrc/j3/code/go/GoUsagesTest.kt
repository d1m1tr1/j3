package j3.code.go

import j3.code.U
import j3.code.indexOfTexts
import j3.code.runUsages
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Usages of the symbols the click table lands on: what is certain clicks back to the symbol, and no use that does is missed. */
class GoUsagesTest {
  private val table = listOf(
    U("cmd/main.go", "s := store.New()", "New", 4, 0),
    U("cmd/main.go", "s := store.New()", "store", 7, 0),
    U("cmd/main.go", "s.Save(o); err", "s", 1, 0),
    U("cmd/main.go", "fmt.Println(err)", "err", 2, 0),
    U("cmd/main.go", "fmt.Println(err)", "fmt", 4, 0),
    U("cmd/main.go", "t.Save(o)", "Save", 9, 1),
    U("cmd/main.go", "var t store.Store", "Store", 16, 0),
    U("cmd/main.go", "n := helper(store.Max)", "helper", 1, 0),
    U("cmd/main.go", "n := helper(store.Max)", "Max", 2, 0),
    U("cmd/main.go", "geo.Dist(1, 2)", "Dist", 1, 0),
    U("cmd/main.go", "geo.Dist(1, 2)", "geo", 1, 0),
    U("cmd/main.go", "libx.Hello()", "Hello", 1, 0),
    U("cmd/main.go", "libx.Hello()", "libx", 1, 0),
    U("cmd/main.go", "y.Do()", "Do", 1, 0),
    U("cmd/main.go", "cfg := config{verbose: true}", "config", 1, 0),
    U("cmd/main.go", "cfg := config{verbose: true}", "verbose", 2, 0),
    U("cmd/main.go", "if cfg.verbose {", "cfg", 1, 0),
    U("cmd/main.go", "n := n + 1", "n", 1, 0),
    U("cmd/main.go", "(code, n)", "n", 3, 0),
    U("cmd/main.go", "fmt.Sprint(code, n)", "code", 1, 0),
    U("cmd/main.go", "range o.Items", "Items", 2, 0),
    U("cmd/main.go", "range o.Items", "o", 5, 0),
    U("cmd/main.go", "fmt.Println(i, item.Name)", "item", 1, 0),
    U("cmd/main.go", "_ = store.Shared.Save", "Shared", 1, 0),
    U("cmd/main.go", "sv.Save(o)", "Save", 2, 1),
    U("cmd/main.go", "var sv store.Saver = u", "Saver", 2, 0),
    U("cmd/main.go", "var sv store.Saver = u", "u", 2, 0),
    U("cmd/main.go", "run(func(code int)", "run", 1, 0),
    U("cmd/main.go", "o := store.Order{ID: 1}", "ID", 3, 0),
    U("cmd/main.go", "o := store.Order{ID: 1}", "Order", 11, 0),
    U("cache/cache.go", "return c.inner.Save(o)", "inner", 1, 0),
    U("cache/cache.go", "return c.inner.Save(o)", "c", 2, 0),
    U("cache/cache.go", "c.hits++", "hits", 2, 0),
    U("cache/cache.go", "func (c *Cache) Hits()", "Cache", 2, 0),
    U("api/handler.go", "h.log.Log(\"handle\")", "Log", 1, 0),
    U("api/handler.go", "if h.limit > store.Max", "limit", 2, 0),
    U("api/handler.go", "make([]U, 0", "U", 3, 0),
    U("api/handler.go", "append(out, f(v))", "v", 1, 0),
    U("api/handler.go", "append(out, f(v))", "out", 3, 0),
    U("api/handler.go", "log   Logger", "Logger", 1, 0),
    U("api/handler.go", "Handle(o store.Order)", "Handle", 0, 0),
    U("store/files.go", "s.db.Query(\"all\")", "Query", 1, 0),
    U("store/files.go", "s.db.Query(\"all\")", "db", 1, 0),
    U("store/store.go", "return o, err\n", "err", 1, 0),
    U("store/store.go", "count++", "count", 1, 0),
    U("store/store.go", "len(d.name)", "name", 1, 0),
    U("store/store.go", "[]Item", "Item", 2, 0),
    // N11: what a call's result, a range, a type switch and a dot import make certain.
    U("cmd/more.go", "db := st.Orders()", "Orders", 1, 0),
    U("cmd/more.go", "_ = b.Get()", "Get", 1, 0),
    U("cmd/more.go", "{Value: 1}", "Value", 2, 0),
    U("cmd/more.go", "_ = v.Boxes", "Boxes", 2, 0),
    U("cmd/more.go", "Check(1)", "Check", 1, 0),
    U("cmd/more.go", "kit.Probe()", "Probe", 1, 0),
    U("cmd/more.go", "var kit Kit", "Kit", 2, 0),
  )

  @Test
  fun `the usages table`() {
    assertTrue(table.size >= 30, "at least 30 symbols")
    val shop = indexOfTexts(SHOP, GO_SHOP) { GoParser }
    val lib = indexOfTexts(LIB, GO_LIB) { GoParser }
    runUsages("go", listOf(shop, lib), table, mapOf(SHOP to GO_SHOP, LIB to GO_LIB), GoParser, GoRules)
  }
}
