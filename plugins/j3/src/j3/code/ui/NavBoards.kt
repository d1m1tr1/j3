package j3.code.ui

import j3.code.Decl
import j3.code.FILE_UNREADABLE_LINE
import j3.code.IndexPhase
import j3.code.IndexStatus
import j3.code.Lang
import j3.code.OutlineRow
import j3.code.Resolution
import j3.code.Skip
import j3.code.SymbolKind
import j3.code.Target
import j3.code.UsageFile
import j3.code.UsageHit
import j3.code.UsageResult
import j3.code.fileNotIndexedLine
import j3.ui.ListKey
import java.awt.Color
import java.awt.Component
import java.awt.Container
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import javax.swing.JComponent

private fun layOut(component: Component) {
  component.doLayout()
  if (component is Container) for (child in component.components) layOut(child)
}

/**
 * [component] drawn off screen on the ground of the boards, [width] wide (its own width when null) and [height]
 * high (the height it asks for when null), with [margin] round it, at [zoom] times its size. No window is opened
 * and nothing of the platform is asked: it works in a test and in a dev command alike.
 */
fun drawNavPart(component: JComponent, look: NavLook, width: Int? = null, height: Int? = null, margin: Int = 16, zoom: Int = 2): BufferedImage {
  component.setSize(width ?: component.preferredSize.width, 10_000)
  layOut(component)
  val wide = width ?: component.preferredSize.width
  val high = height ?: component.preferredSize.height
  component.setSize(wide, high)
  layOut(component)
  val image = BufferedImage((wide + 2 * margin) * zoom, (high + 2 * margin) * zoom, BufferedImage.TYPE_INT_RGB)
  val g = image.createGraphics()
  try {
    g.color = if (look.dark) Color(0x1E1F22) else Color(0xFFFFFF)
    g.fillRect(0, 0, image.width, image.height)
    g.scale(zoom.toDouble(), zoom.toDouble())
    g.translate(margin, margin)
    component.paint(g)
  }
  finally {
    g.dispose()
  }
  return image
}

/** A scroll pane without its bars: a picture shows the list, not the theme's bars. */
private fun still(view: JComponent): javax.swing.JScrollPane =
  javax.swing.JScrollPane(view, javax.swing.ScrollPaneConstants.VERTICAL_SCROLLBAR_NEVER, javax.swing.ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER)

private fun target(root: String, file: String, name: String, line: Int, head: String, kind: SymbolKind = SymbolKind.METHOD, owner: String? = "Store"): Target =
  Target(root, file, Decl(name, kind, owner, 0, line, null, false, head))

private fun hit(root: String, file: String, line: Int, text: String, certain: Boolean): UsageHit {
  val at = text.indexOf("Resolve")
  return UsageHit(root, file, line, at + 1, text, certain, at until at + 7)
}

/**
 * Every navigation part in every state the boards of 2026-11-30 draw, with the boards' own sample data, each written
 * as a picture `nav-<name>.png` into [dir] (made when it is not there). Gives the files written. A dev command calls
 * it with the look of the running theme; the test of this package with [boardLook].
 */
fun drawNavBoards(dir: Path, look: NavLook = boardLook()): List<Path> {
  Files.createDirectories(dir)
  val written = ArrayList<Path>()
  fun save(name: String, image: BufferedImage) {
    val file = dir.resolve("nav-$name.png")
    ImageIO.write(image, "png", file.toFile())
    written.add(file)
  }
  val api = "/p/sintick-platform"
  val expire = listOf(
    target(api, "store/store.go", "expire", 88, "func (s *Store) expire() {"),
    target(api, "cache/cache.go", "expire", 41, "func (c *Cache) expire() {", owner = "Cache"),
    target(api, "store/time.go", "expire", 12, "func expire(t time.Time) bool {", SymbolKind.FUNCTION, null),
  )
  // Definition, 2: the list, with the title of each reason.
  save("definition-list-by-name", drawNavPart(candidatesContent(Resolution.Candidates("expire", expire, 3, byName = true), api, look, {}, {}), look, width = 696))
  save("definition-list-declarations", drawNavPart(candidatesContent(Resolution.Candidates("expire", expire, 3), api, look, {}, {}), look, width = 696))
  val variants = listOf("file_linux.go", "file_darwin.go", "file_windows.go").mapIndexed { index, file -> target(api, "store/$file", "open", 7 + index, "func open(path string) (*os.File, error) {", SymbolKind.FUNCTION, null) }
  save("definition-list-variants", drawNavPart(candidatesContent(Resolution.Candidates("open", variants, 3), api, look, {}, {}), look, width = 696))
  val many = (1..50).map { target(if (it % 7 == 0) "/p/sintick-web" else api, if (it % 5 == 0) "vendor/x/pkg$it/get.go" else "pkg$it/get.go", "Get", it, "func (c *Client$it) Get(key string) (string, error) {", owner = "Client$it") }
  save("definition-list-cut", drawNavPart(candidatesContent(Resolution.Candidates("Get", many, 120, byName = true), api, look, {}, {}), look))
  // Definition, 3: the one-line answers.
  val lookup = target(api, "store/store.go", "lookup", 63, "func (s *Store) lookup(id string) (*Link, error) {")
  save("definition-answer-outside", drawNavPart(answerContent(outsideParts("fmt"), look), look))
  save("definition-answer-indexing", drawNavPart(answerContent(stillIndexingParts(62, 100), look), look))
  save("definition-answer-not-found", drawNavPart(answerContent(notFoundParts(), look), look))
  save("definition-answer-gone", drawNavPart(answerContent(goneParts(lookup), look), look))
  // Definition, 4: the mark of a tab.
  save("definition-vendored-mark", drawNavPart(vendoredMarkContent(look), look))
  // IndexStatus.
  val reading = IndexStatus(api, IndexPhase.INDEXING, first = true, done = 4_210, total = 6_800)
  indexBarContent(reading, look)?.let { save("index-bar-reading", drawNavPart(it, look)) }
  val ready = IndexStatus(api, IndexPhase.READY, counts = mapOf(Lang.GO to 1_912, Lang.PHP to 0, Lang.TS to 3_104, Lang.JS to 212), skipped = 2)
  indexHoverContent(ready, look)?.let { save("index-hover", drawNavPart(it, look)) }
  val capped = IndexStatus("/p/monorepo", IndexPhase.READY, capped = true)
  save("index-cap-notice", drawNavPart(capNoticeContent(capped, look), look, width = 696))
  indexBarContent(capped, look)?.let { save("index-bar-cap", drawNavPart(it, look)) }
  save("index-strip-too-large", drawNavPart(notIndexedStrip(fileNotIndexedLine(Skip.TOO_LARGE) ?: "", look), look, width = 696, margin = 0))
  save("index-strip-unreadable", drawNavPart(notIndexedStrip(FILE_UNREADABLE_LINE, look), look, width = 696, margin = 0))
  // Usages.
  val links = UsageFile(api, "api/links.go", true, listOf(hit(api, "api/links.go", 31, "link, err := h.store.Resolve(id)", true), hit(api, "api/links.go", 58, "if _, err := h.store.Resolve(old); err != nil {", true),
                                                           hit(api, "api/links.go", 77, "return h.store.Resolve(next)", true), hit(api, "api/links.go", 90, "v, _ := h.store.Resolve(id)", true)), 4)
  val tests = UsageFile(api, "store/store_test.go", true, listOf(14 to "abc", 22 to "expired", 30 to "gone", 41 to "x", 55 to "y", 63 to "z", 70 to "q", 81 to "w").map { (line, word) -> hit(api, "store/store_test.go", line, "s.Resolve(\"$word\")", true) }, 8)
  val sweep = UsageFile(api, "jobs/sweep.go", false, listOf(hit(api, "jobs/sweep.go", 40, "r.Resolve(k)", false), hit(api, "jobs/sweep.go", 52, "next := r.Resolve(other)", false), hit(api, "jobs/sweep.go", 61, "_ = r.Resolve(k)", false)), 3)
  val usages = UsageResult("Resolve", "Store", listOf(links, tests, sweep), 12, 3, 3, cut = false)
  save("usages-list", drawNavPart(UsagesPanel(look, {}, {}, ::still).also { it.show(usages, api) }, look, width = 696, height = 372))
  val cut = UsageResult("Resolve", "Store", listOf(links.copy(count = 1_700), sweep.copy(count = 440)), 1_700, 440, 2, cut = true)
  save("usages-cut", drawNavPart(UsagesPanel(look, {}, {}, ::still).also { it.show(cut, api) }, look, width = 696, height = 300))
  save("usages-empty", drawNavPart(UsagesPanel(look, {}, {}, ::still).also { it.show(UsageResult("legacyResolve", null, emptyList(), 0, 0, 0, false), api) }, look, width = 696, height = 130))
  // Structure.
  val outline = listOf(
    OutlineRow("Store", SymbolKind.TYPE, 0, 12, "type", "Store", 10), OutlineRow("links", SymbolKind.FIELD, 1, 13, "field", "links", 20),
    OutlineRow("Resolve", SymbolKind.METHOD, 1, 41, "func", "(s *Store) Resolve(id string)", 30), OutlineRow("expire", SymbolKind.METHOD, 1, 88, "func", "(s *Store) expire()", 40),
    OutlineRow("ErrExpired", SymbolKind.VARIABLE, 0, 9, "var", "ErrExpired", 5), OutlineRow("New", SymbolKind.FUNCTION, 0, 20, "func", "New(path string) *Store", 25),
  )
  save("structure-popup", drawNavPart(structureContent("store/store.go", outline, null, look, {}, {}), look, width = 696))
  var typed = structureOpened(outline)
  for (c in "exp") typed = structureTyped(typed, c)
  typed = structureMoved(typed, ListKey.DOWN)
  save("structure-popup-filtered", drawNavPart(NavListPanel(look, structureList("store/store.go", typed), typed.selected, {}, {}), look, width = 696))
  var unmatched = structureOpened(outline)
  for (c in "zq") unmatched = structureTyped(unmatched, c)
  save("structure-popup-no-match", drawNavPart(NavListPanel(look, structureList("store/store.go", unmatched), unmatched.selected, {}, {}), look, width = 696))
  save("structure-hover-line", drawNavPart(hoverContent(hoverParts(lookup, api), look), look))
  val symbols = NavList(SYMBOLS_HEADING, listOf(NavRow("func", "Store.Resolve", "sintick-platform", "store/store.go:41"), NavRow("func", "resolveAlias", "sintick-web", "api/alias.ts:7")), "")
  save("structure-symbol-rows", drawNavPart(NavListPanel(look, symbols, 0, {}, {}), look, width = 696))
  return written
}
