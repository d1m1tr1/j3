package j3.code.ui

import j3.code.Decl
import j3.code.IndexPhase
import j3.code.IndexStatus
import j3.code.Lang
import j3.code.OutlineRow
import j3.code.Resolution
import j3.code.SymbolKind
import j3.code.Target
import j3.code.UsageFile
import j3.code.UsageHit
import j3.code.UsageResult
import j3.code.goneLine
import j3.code.outsideLine
import j3.code.symbolRow
import j3.code.usagesEmptyLine
import j3.code.usagesTitle
import j3.ui.ListKey
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Which rows and which words the navigation lists show, and where the keys move in them: the boards of 2026-11-30. */
class NavModelsTest {
  private fun target(root: String, file: String, name: String, line: Int, head: String, kind: SymbolKind = SymbolKind.METHOD, owner: String? = "Store") =
    Target(root, file, Decl(name, kind, owner, 0, line, null, false, head))

  private val expire = listOf(
    target("/p/api", "store/store.go", "expire", 88, "func (s *Store) expire() {"),
    target("/p/api", "cache/cache.go", "expire", 41, "func (c *Cache) expire() {", owner = "Cache"),
    target("/p/api", "store/time.go", "expire", 12, "func expire(t time.Time) bool {", SymbolKind.FUNCTION, null),
  )

  @Test
  fun `the list of a click with several answers`() {
    val byName = candidatesList(Resolution.Candidates("expire", expire, 3, byName = true), "/p/api")
    assertEquals("By name: expire · 3", byName.title)
    assertEquals(
      listOf(
        NavRow("func", "func (s *Store) expire()", "", "store/store.go:88"), NavRow("func", "func (c *Cache) expire()", "", "cache/cache.go:41"),
        NavRow("func", "func expire(t time.Time) bool", "", "store/time.go:12"),
      ),
      byName.rows,
    )
    assertEquals("↑↓ to move · ⏎ to open · found by name: the type is not known here", byName.footer)

    val declared = candidatesList(Resolution.Candidates("expire", expire, 3), "/p/api")
    assertEquals("Declarations of expire · 3", declared.title)
    assertEquals("↑↓ to move · ⏎ to open", declared.footer, "only a list by name says so under it")

    val cut = candidatesList(Resolution.Candidates("expire", expire.take(2), 120), "/p/api")
    assertEquals("Declarations of expire · 120 · first 2", cut.title)

    val elsewhere = candidatesList(Resolution.Candidates("Do", listOf(target("/p/web", "vendor/x/y.go", "Do", 3, "func Do() {", SymbolKind.FUNCTION, null), expire[0]), 2), "/p/api")
    assertEquals(listOf("web · vendored", ""), elsewhere.rows.map { it.middle }, "another repository and a vendored package are said in the middle")
  }

  private val outline = listOf(
    OutlineRow("Store", SymbolKind.TYPE, 0, 12, "type", "Store", 10), OutlineRow("links", SymbolKind.FIELD, 1, 13, "field", "links", 20),
    OutlineRow("Resolve", SymbolKind.METHOD, 1, 41, "func", "(s *Store) Resolve(id string)", 30), OutlineRow("expire", SymbolKind.METHOD, 1, 88, "func", "(s *Store) expire()", 40),
    OutlineRow("ErrExpired", SymbolKind.VARIABLE, 0, 9, "var", "ErrExpired", 5), OutlineRow("New", SymbolKind.FUNCTION, 0, 20, "func", "New(path string) *Store", 25),
  )

  @Test
  fun `the structure popup's rows, and what typing leaves of them`() {
    val opened = structureOpened(outline)
    val list = structureList("store/store.go", opened)
    assertEquals("Structure · store.go", list.title)
    assertEquals("type to filter · ⏎ to go", list.footer)
    assertEquals(
      listOf(
        NavRow("type", "Store", "", "12"), NavRow("field", "  links", "", "13"), NavRow("func", "  (s *Store) Resolve(id string)", "", "41"),
        NavRow("func", "  (s *Store) expire()", "", "88"), NavRow("var", "ErrExpired", "", "9"), NavRow("func", "New(path string) *Store", "", "20"),
      ),
      list.rows,
    )
    assertEquals(0, opened.selected)
    assertEquals(2, structureOpened(outline, line = 50).selected, "it opens on the declaration the caret is in or after")
    assertEquals(4, structureOpened(outline, line = 9).selected)
    assertEquals(0, structureOpened(outline, line = 1).selected)
    assertEquals(-1, structureOpened(emptyList()).selected)

    var state = opened
    for (c in "exp") state = structureTyped(state, c)
    assertEquals("exp", state.typed)
    assertEquals(listOf("Store", "expire", "ErrExpired"), state.shown.map { it.name }, "a member that fits keeps its type above it")
    assertEquals(1, state.selected, "the first row that fits by itself is picked, not the type kept above it")
    assertEquals("expire", structurePicked(state)?.name)
    assertEquals("filter: exp · ⏎ to go", structureList("store.go", state).footer)

    val none = structureTyped(state, 'z')
    assertEquals(emptyList<OutlineRow>(), none.shown)
    assertEquals(-1, none.selected)
    assertNull(structurePicked(none))
    assertEquals(none, structureMoved(none, ListKey.DOWN))
    assertEquals(listOf(Part("Nothing in this file matches ", dim = true), Part("\"expz\"", mono = true)), structureList("store.go", none).none, "one row says so")
    assertEquals(emptyList<Part>(), structureList("store.go", state).none)
    assertEquals(emptyList<Part>(), structureList("store.go", structureOpened(emptyList())).none, "a file with nothing in it has nothing typed to say")
    assertEquals(state, structureErased(none), "backspace brings the rows back")
    assertEquals(opened, structureErased(structureErased(structureErased(state))))
    assertEquals(opened, structureErased(opened))
    assertEquals(state, structureTyped(state, '\n'), "a control character is not typed")
    assertEquals(opened, structureTyped(opened, ' '), "nor a blank before anything else")
    var long = opened
    repeat(150) { long = structureTyped(long, 'e') }
    assertEquals(100, long.typed.length)
  }

  @Test
  fun `the keys move the picked row and stop at the ends`() {
    var state = structureOpened(outline)
    state = structureMoved(state, ListKey.DOWN)
    state = structureMoved(state, ListKey.DOWN)
    assertEquals(2, state.selected)
    assertEquals(5, structureMoved(state, ListKey.END).selected)
    assertEquals(5, structureMoved(structureMoved(state, ListKey.END), ListKey.DOWN).selected)
    assertEquals(0, structureMoved(state, ListKey.HOME).selected)
    assertEquals(0, structureMoved(structureMoved(state, ListKey.HOME), ListKey.UP).selected)
    val filtered = structureMoved(structureTyped(structureOpened(outline), 'e'), ListKey.END)
    assertEquals(filtered.shown.size - 1, filtered.selected, "among the rows shown")
  }

  @Test
  fun `the one-line answers and the hover line, with what stands in the code font`() {
    assertEquals(listOf(Part("fmt", mono = true), Part(" is defined outside the project")), outsideParts("fmt"))
    assertEquals(outsideLine("fmt"), outsideParts("fmt").joinToString("") { it.text })
    val lookup = target("/p/api", "store/store.go", "lookup", 63, "func (s *Store) lookup(id string) (*Link, error) {")
    assertEquals(listOf(Part("lookup", mono = true), Part(" is no longer in "), Part("store.go", mono = true)), goneParts(lookup))
    assertEquals(goneLine(lookup), goneParts(lookup).joinToString("") { it.text })
    assertEquals(listOf(Part("Still indexing · 62%")), stillIndexingParts(62, 100))
    assertEquals(listOf(Part("Not found in this project")), notFoundParts())
    assertEquals(listOf(Part("func (s *Store) lookup(id string) (*Link, error)", mono = true), Part(" · store/store.go:63", dim = true)), hoverParts(lookup, "/p/api"))
    assertEquals(" · api › store/store.go:63", hoverParts(lookup, "/p/web")[1].text)
    assertEquals(4_000, ANSWER_SHOWN_MILLIS)
    val dotted = target("/p/api", "a.go", "x", 1, "x := \" · \"", SymbolKind.VARIABLE, null)
    assertEquals(listOf(Part("x := \" · \"", mono = true), Part(" · a.go:1", dim = true)), hoverParts(dotted, "/p/api"), "cut at the last dot, which is the place's")
    val odd = target("/p/api", "dir · copy/a.go", "x", 1, "x := 1", SymbolKind.VARIABLE, null)
    assertEquals(listOf(Part("x := 1", mono = true), Part(" · dir · copy/a.go:1", dim = true)), hoverParts(odd, "/p/api"), "a dot in the path is the path's")
    assertEquals(j3.code.hoverText(odd, "/p/web"), hoverParts(odd, "/p/web").joinToString("") { it.text })
  }

  @Test
  fun `the status bar's part, the hover on the breadcrumb and the notice of the cap`() {
    val reading = IndexStatus("/p/sintick-platform", IndexPhase.INDEXING, first = true, done = 4_210, total = 6_800)
    assertEquals(IndexBar("Indexing code · 4,210 of 6,800 files", 62, false), indexBar(reading))
    assertEquals("Indexing, 62 percent", indexBarSaid(62))
    assertNull(indexHoverLines(reading))
    assertEquals(0, indexBar(reading.copy(done = 0, total = 0))!!.percent)
    assertEquals(100, indexBar(reading.copy(done = 9_000))!!.percent)
    val ready = IndexStatus("/p/sintick-platform", IndexPhase.READY, counts = mapOf(Lang.GO to 1_912, Lang.PHP to 0, Lang.TS to 3_104, Lang.JS to 212), skipped = 2)
    assertNull(indexBar(ready), "done: nothing is shown")
    assertEquals(listOf("Code index · sintick-platform", "Go 1,912 · PHP 0 · TypeScript 3,104 · JavaScript 212", "2 files skipped · kept in memory, rebuilt after a restart"), indexHoverLines(ready))
    assertNull(indexBar(ready.copy(phase = IndexPhase.INDEXING)), "read again beside an index that answers: nothing is shown")
    assertEquals(3, indexHoverLines(ready.copy(phase = IndexPhase.INDEXING))!!.size)
    assertNull(indexHoverLines(IndexStatus("/p/x", IndexPhase.NONE)))
    assertEquals("Go 1,912 · PHP 0 · TypeScript 3,104 · JavaScript 212 · Swift 41", indexHoverLines(ready.copy(counts = ready.counts + (Lang.SWIFT to 41)))!![1], "Swift where the root has it")
    assertEquals("Go 3 · Swift 1,200", indexHoverLines(ready.copy(counts = mapOf(Lang.SWIFT to 1_200, Lang.GO to 3, Lang.KOTLIN to 9)))!![1], "in the status's order, and only what j3 indexes itself")
    assertEquals(listOf("Code index · x", "No files of an indexed language", "kept in memory, rebuilt after a restart"), indexHoverLines(IndexStatus("/p/x", IndexPhase.READY)))
    assertEquals(mapOf(Lang.GO to 2, Lang.PHP to 0, Lang.SWIFT to 1), j3.code.languageCounts(listOf("a.go", "b/c.go", "notes.md", "App.swift", "Main.kt"), mapOf("big.php" to j3.code.Skip.TOO_LARGE, "vendor/x.ts" to j3.code.Skip.VENDORED, "gen.go" to j3.code.Skip.GENERATED, "x.kt" to j3.code.Skip.LINK)))
    val capped = IndexStatus("/p/monorepo", IndexPhase.READY, capped = true)
    assertEquals(IndexBar("Code index: first 50,000 files", null, true), indexBar(capped))
    assertEquals(listOf(Part("Only the first 50,000 files of "), Part("monorepo", mono = true), Part(" are indexed for navigation")), capNoticeParts(capped))
  }

  private fun hit(file: String, line: Int, text: String, certain: Boolean = true, root: String = "/p/api"): UsageHit {
    val at = text.indexOf("Resolve")
    return UsageHit(root, file, line, at + 1, text, certain, at until at + 7)
  }

  private val links = UsageFile("/p/api", "api/links.go", true, listOf(hit("api/links.go", 31, "link, err := h.store.Resolve(id)"), hit("api/links.go", 58, "if _, err := h.store.Resolve(old); err != nil {")), 2)
  private val tests = UsageFile("/p/api", "store/store_test.go", true, (1..5).map { hit("store/store_test.go", 10 + it, "s.Resolve(\"$it\")") }, 8)
  private val sweep = UsageFile("/p/web", "jobs/sweep.go", false, listOf(hit("jobs/sweep.go", 40, "r.Resolve(k)", false, "/p/web")), 1)
  private val result = UsageResult("Resolve", "Store", listOf(links, tests, sweep), 10, 1, 3, cut = true)

  @Test
  fun `the rows of the usages list`() {
    val rows = usageRows(result, "/p/api")
    val testsKey = UsageFileKey("/p/api", "store/store_test.go", true)
    assertEquals(
      listOf(
        UsageRow.File(UsageFileKey("/p/api", "api/links.go", true), "api/links.go", 2), UsageRow.Hit(links.hits[0]), UsageRow.Hit(links.hits[1]),
        UsageRow.File(testsKey, "store/store_test.go", 8), UsageRow.Hit(tests.hits[0]), UsageRow.Hit(tests.hits[1]), UsageRow.More(testsKey, "6 more in this file", opens = true),
        UsageRow.ByName, UsageRow.File(UsageFileKey("/p/web", "jobs/sweep.go", false), "web › jobs/sweep.go", 1), UsageRow.Hit(sweep.hits[0]),
      ),
      rows,
    )
    val open = usageOpened(emptySet(), rows[6])
    assertEquals(setOf(testsKey), open)
    val opened = usageRows(result, "/p/api", open)
    assertEquals(5, opened.count { it is UsageRow.Hit && it.hit.relative == "store/store_test.go" }, "all that one search shows of the file")
    assertEquals(UsageRow.More(testsKey, "3 more in this file", opens = false), opened[9], "what lies beyond the cut is counted and cannot be opened")
    assertEquals(open, usageOpened(open, opened[9]))
    assertEquals(open, usageOpened(open, opened[0]))
    assertEquals(emptyList<UsageRow>(), usageRows(UsageResult("x", null, emptyList(), 0, 0, 0, false), "/p/api"))
    // A file with at most four usages shows them all; with more, the first two and how many more.
    val four = UsageFile("/p/api", "a.go", true, (1..4).map { hit("a.go", it, "s.Resolve($it)") }, 4)
    val five = UsageFile("/p/api", "b.go", true, (1..5).map { hit("b.go", it, "s.Resolve($it)") }, 5)
    val three = UsageFile("/p/api", "c.go", false, (1..3).map { hit("c.go", it, "s.Resolve($it)", false) }, 3)
    val few = usageRows(UsageResult("Resolve", "Store", listOf(four, five, three), 9, 3, 3, false), "/p/api")
    val fiveKey = UsageFileKey("/p/api", "b.go", true)
    assertEquals(
      listOf(UsageRow.File(UsageFileKey("/p/api", "a.go", true), "a.go", 4)) + four.hits.map { UsageRow.Hit(it) } +
      listOf(UsageRow.File(fiveKey, "b.go", 5), UsageRow.Hit(five.hits[0]), UsageRow.Hit(five.hits[1]), UsageRow.More(fiveKey, "3 more in this file", opens = true), UsageRow.ByName,
             UsageRow.File(UsageFileKey("/p/api", "c.go", false), "c.go", 3)) + three.hits.map { UsageRow.Hit(it) },
      few,
    )
    assertEquals("10 certain · 1 by name · 3 files", usagesCounts(result))
    assertEquals("", usagesCounts(UsageResult("x", null, emptyList(), 0, 0, 0, false)))
  }

  @Test
  fun `the keys stop only at usages and at lines that open more`() {
    val rows = usageRows(result, "/p/api")
    assertEquals(1, usageMoved(rows, -1, ListKey.DOWN), "the first usage, not its file's row")
    assertEquals(2, usageMoved(rows, 1, ListKey.DOWN))
    assertEquals(4, usageMoved(rows, 2, ListKey.DOWN), "over the next file's row")
    assertEquals(6, usageMoved(rows, 5, ListKey.DOWN), "onto the line that opens more")
    assertEquals(9, usageMoved(rows, 6, ListKey.DOWN), "over the heading and the file")
    assertEquals(9, usageMoved(rows, 9, ListKey.DOWN))
    assertEquals(6, usageMoved(rows, 9, ListKey.UP))
    assertEquals(1, usageMoved(rows, 1, ListKey.UP))
    assertEquals(1, usageMoved(rows, 5, ListKey.HOME))
    assertEquals(9, usageMoved(rows, 1, ListKey.END))
    assertEquals(4, usageMoved(rows, 3, ListKey.DOWN), "from a row the keys do not stop at, to the next they do")
    assertEquals(2, usageMoved(rows, 3, ListKey.UP))
    assertEquals(-1, usageMoved(emptyList(), -1, ListKey.DOWN))
    val opened = usageRows(result, "/p/api", setOf(UsageFileKey("/p/api", "store/store_test.go", true)))
    assertTrue(!usageRowTaken(opened[9]) && usageRowTaken(opened[8]))
    assertEquals(11 + 1, usageMoved(opened, 8, ListKey.DOWN), "past a line that opens nothing")
  }

  @Test
  fun `the title, the empty state and what Add to message adds`() {
    assertEquals(listOf(Part("Usages of ", bold = true), Part("Store.Resolve", mono = true, bold = true)), usagesTitleParts(result))
    assertEquals(usagesTitle(result), usagesTitleParts(result).joinToString("") { it.text })
    val empty = UsageResult("legacyResolve", null, emptyList(), 0, 0, 0, false)
    assertEquals(listOf(Part("No usages of ", dim = true), Part("legacyResolve", mono = true), Part(" in this project", dim = true)), usagesEmptyParts(empty))
    assertEquals(usagesEmptyLine(empty), usagesEmptyParts(empty).joinToString("") { it.text })
    val of = UsageResult("of", null, emptyList(), 0, 0, 0, false)
    assertEquals(listOf(Part("No usages of ", dim = true), Part("of", mono = true), Part(" in this project", dim = true)), usagesEmptyParts(of), "the name, not a word of the sentence")
    assertEquals("Usages of legacyResolve\nNo usages of legacyResolve in this project\n", usagesMessage(empty, "/p/api"))
    val message = usagesMessage(result, "/p/api").lines()
    assertEquals("Usages of Store.Resolve (10 certain · 1 by name · 3 files)", message[0])
    assertEquals("api/links.go:31  link, err := h.store.Resolve(id)", message[1])
    assertEquals("By name · the type is not known", message[8])
    assertEquals("web › jobs/sweep.go:40  r.Resolve(k)", message[9])
    assertEquals("Showing the first 8 of 11 usages · narrow it with the text search", message[10])
    assertEquals("Add to message", ADD_TO_MESSAGE)
  }

  @Test
  fun `a symbol as a row of the palette's section`() {
    val row = symbolNavRow(symbolRow(target("/p/sintick-platform", "store/store.go", "Resolve", 41, "func (s *Store) Resolve(id string) (*Link, error) {")))
    assertEquals(NavRow("func", "Store.Resolve", "sintick-platform", "store/store.go:41"), row)
    assertEquals("Symbols", SYMBOLS_HEADING)
  }
}
