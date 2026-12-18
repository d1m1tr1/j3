package j3.code.ui

import j3.code.OutlineRow
import j3.code.Resolution
import j3.code.SymbolKind
import j3.code.Target
import j3.code.Decl
import j3.code.UsageHit
import j3.code.UsageFile
import j3.code.UsageResult
import j3.ui.kit.KitColor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.awt.Color
import java.awt.event.KeyEvent
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import javax.swing.JComponent

/** The navigation parts drawn off screen, without the app: every state of the boards as a picture, and what the keys do to the real components. */
class NavBoardsTest {
  private fun has(image: BufferedImage, rgb: Int): Boolean {
    for (y in 0 until image.height step 2) for (x in 0 until image.width) if (image.getRGB(x, y) and 0xFFFFFF == rgb) return true
    return false
  }

  @Test
  fun `every state of the boards is drawn`(@TempDir temp: Path) {
    // Where a run keeps what a test leaves behind, the pictures are left there to be looked at.
    val kept = System.getenv("TEST_UNDECLARED_OUTPUTS_DIR")?.let { Path.of(it, "nav-boards") }
    val dir = kept ?: temp
    val written = drawNavBoards(dir)
    println("j3 nav boards: ${written.size} pictures in $dir")
    assertEquals(23, written.size)
    for (file in written) {
      assertTrue(Files.size(file) > 500, "$file is no picture")
      val image = ImageIO.read(file.toFile())
      when (file.fileName.toString()) {
        "nav-index-bar-reading.png" -> assertTrue(has(image, KitColor.InkMuted.dark))
        "nav-index-bar-cap.png" -> assertTrue(has(image, KitColor.Warning.dark))
        else -> assertTrue(has(image, KitColor.Ink.dark) || has(image, KitColor.InkMuted.dark) || has(image, KitColor.Warning.dark), "${file.fileName}: no words drawn")
      }
    }
    fun image(name: String): BufferedImage = ImageIO.read(dir.resolve("nav-$name.png").toFile())
    assertTrue(has(image("definition-list-by-name"), KitColor.Selection.dark), "the picked row is filled")
    assertTrue(has(image("definition-list-by-name"), KitColor.SurfaceIsland.dark) && has(image("definition-list-by-name"), KitColor.BorderStrong.dark), "the ground and the line of a popup")
    assertTrue(has(image("definition-list-by-name"), KitColor.InkOnSelectionMuted.dark), "paths use the selection ink")
    assertTrue(has(image("usages-list"), KitColor.Selection.dark), "the name is marked in a usage")
    // One row high, with no row picked: the line that nothing matches what was typed.
    assertEquals((2 * 5 + 24 + 1 * 27 + 1 + 30 + 2 * 16) * 2, image("structure-popup-no-match").height)
    assertTrue(!has(image("structure-popup-no-match"), KitColor.Selection.dark) && has(image("structure-popup-no-match"), KitColor.Ink.dark))
    val meter = image("index-bar-reading")
    assertTrue(has(meter, KitColor.Accent.dark) && has(meter, KitColor.SurfaceControl.dark), "the bar and its track")
    assertTrue(has(image("index-cap-notice"), KitColor.Warning.dark))
    assertTrue(has(image("index-strip-too-large"), KitColor.SurfaceSunken.dark))
    assertEquals(696 * 2, image("index-strip-too-large").width)
    assertEquals((5 + 18 + 5 + 1) * 2, image("index-strip-too-large").height, "the strip is as high as the board's")
    // A row of a list is 26 high and a pixel apart, the title 24, the footer 30, the padding 4 and the line 1: three rows.
    assertEquals((2 * 5 + 24 + 3 * 27 + 1 + 30 + 2 * 16) * 2, image("definition-list-by-name").height)
    // In the light theme the same parts are drawn with the light shades.
    val light = drawNavBoards(temp.resolve("light"), boardLook(dark = false))
    fun imageFrom(name: String) = ImageIO.read(light.single { it.fileName.toString() == name }.toFile())
    val reading = imageFrom("nav-index-bar-reading.png")
    assertTrue(has(reading, KitColor.InkMuted.light))
    assertTrue(has(reading, KitColor.Accent.light) && has(reading, KitColor.SurfaceControl.light))
    assertTrue(has(imageFrom("nav-index-bar-cap.png"), KitColor.Warning.light))
    assertTrue(has(ImageIO.read(light.first().toFile()), KitColor.Selection.light), "the picked row of the light theme")
  }

  private fun press(component: JComponent, code: Int, char: Char = KeyEvent.CHAR_UNDEFINED) {
    val pressed = KeyEvent(component, KeyEvent.KEY_PRESSED, 0, 0, code, char)
    for (listener in component.keyListeners) listener.keyPressed(pressed)
    if (char != KeyEvent.CHAR_UNDEFINED) {
      val typed = KeyEvent(component, KeyEvent.KEY_TYPED, 0, 0, KeyEvent.VK_UNDEFINED, char)
      for (listener in component.keyListeners) listener.keyTyped(typed)
    }
  }

  @Test
  fun `the keys of the list of candidates open the picked target and Esc closes`() {
    val targets = listOf("a.go", "b.go", "c.go").mapIndexed { index, file -> Target("/p", file, Decl("Get", SymbolKind.FUNCTION, null, 0, index + 1, null, true, "func Get()")) }
    val opened = ArrayList<String>()
    var cancelled = 0
    val content = candidatesContent(Resolution.Candidates("Get", targets, 3), "/p", boardLook(), { opened += it.relative }, { cancelled++ })
    assertTrue(content.isFocusable)
    assertEquals("In other build variants: Get · 3", content.accessibleContext.accessibleName, "one name in three files of one folder")
    assertEquals("func func Get() a.go:1", content.accessibleContext.accessibleDescription, "the picked row is said")
    press(content, KeyEvent.VK_ENTER)
    press(content, KeyEvent.VK_DOWN)
    press(content, KeyEvent.VK_DOWN)
    press(content, KeyEvent.VK_DOWN)
    press(content, KeyEvent.VK_ENTER)
    press(content, KeyEvent.VK_UP)
    press(content, KeyEvent.VK_ENTER)
    press(content, KeyEvent.VK_HOME)
    press(content, KeyEvent.VK_ENTER)
    press(content, KeyEvent.VK_END)
    press(content, KeyEvent.VK_ENTER)
    assertEquals(listOf("a.go", "c.go", "b.go", "a.go", "c.go"), opened)
    press(content, KeyEvent.VK_ESCAPE)
    assertEquals(1, cancelled)
  }

  @Test
  fun `typing in the structure popup filters it and Enter goes to the picked row`() {
    val outline = listOf(
      OutlineRow("Store", SymbolKind.TYPE, 0, 12, "type", "Store", 10), OutlineRow("Resolve", SymbolKind.METHOD, 1, 41, "func", "(s *Store) Resolve(id string)", 30),
      OutlineRow("expire", SymbolKind.METHOD, 1, 88, "func", "(s *Store) expire()", 40), OutlineRow("New", SymbolKind.FUNCTION, 0, 20, "func", "New(path string) *Store", 25),
    )
    val went = ArrayList<String>()
    var cancelled = 0
    val content = structureContent("store/store.go", outline, 50, boardLook(), { went += it.name }, { cancelled++ })
    assertEquals("Structure · store.go", content.accessibleContext.accessibleName)
    press(content, KeyEvent.VK_ENTER)
    for (c in "exp") press(content, KeyEvent.VK_UNDEFINED, c)
    press(content, KeyEvent.VK_ENTER)
    press(content, KeyEvent.VK_BACK_SPACE)
    press(content, KeyEvent.VK_BACK_SPACE)
    press(content, KeyEvent.VK_BACK_SPACE)
    press(content, KeyEvent.VK_END)
    press(content, KeyEvent.VK_ENTER)
    press(content, KeyEvent.VK_UNDEFINED, 'q')
    press(content, KeyEvent.VK_ENTER)
    assertEquals(listOf("Resolve", "expire", "New"), went, "the row of the caret's line, the filtered row, the last row; nothing where nothing fits")
    press(content, KeyEvent.VK_ESCAPE)
    assertEquals(1, cancelled)
  }

  @Test
  fun `the usages list opens a usage by the keys and hands the list over as text`() {
    val hits = (1..6).map { UsageHit("/p", "a.go", it * 10, 3, "s.Resolve($it)", true, 2..8) }
    val result = UsageResult("Resolve", "Store", listOf(UsageFile("/p", "a.go", true, hits, 6)), 6, 0, 1, false)
    val opened = ArrayList<Int>()
    val added = ArrayList<String>()
    val panel = UsagesPanel(boardLook(), { opened += it.line }, { added += it })
    panel.show(result, "/p")
    val list = panel.focusTarget()
    assertTrue(list.isFocusable)
    press(list, KeyEvent.VK_DOWN)
    press(list, KeyEvent.VK_ENTER)
    press(list, KeyEvent.VK_END)
    // The last stop is the line that opens the rest of the file: Enter opens it and the keys go on into what it opened.
    press(list, KeyEvent.VK_ENTER)
    press(list, KeyEvent.VK_ENTER)
    press(list, KeyEvent.VK_END)
    press(list, KeyEvent.VK_ENTER)
    assertEquals(listOf(10, 30, 60), opened)
    drawNavPart(panel, boardLook(), width = 500, height = 200)
    val head = panel.getComponent(0) as JComponent
    val at = java.awt.Point(head.width - 30, head.height / 2)
    val click = java.awt.event.MouseEvent(head, java.awt.event.MouseEvent.MOUSE_CLICKED, 0, 0, at.x, at.y, 1, false, java.awt.event.MouseEvent.BUTTON1)
    for (listener in head.mouseListeners) listener.mouseClicked(click)
    assertEquals(listOf(usagesMessage(result, "/p")), added)
    val right = java.awt.event.MouseEvent(head, java.awt.event.MouseEvent.MOUSE_CLICKED, 0, java.awt.event.InputEvent.BUTTON3_DOWN_MASK, at.x, at.y, 1, true, java.awt.event.MouseEvent.BUTTON3)
    for (listener in head.mouseListeners) listener.mouseClicked(right)
    assertEquals(1, added.size, "the other button of the mouse adds nothing")
    assertTrue(head.isFocusable, "the keys reach Add to message")
    press(head, KeyEvent.VK_ENTER)
    press(head, KeyEvent.VK_SPACE)
    assertEquals(3, added.size)
    assertTrue(head.accessibleContext.accessibleName.endsWith("Add to message"), head.accessibleContext.accessibleName)
    press(list, KeyEvent.VK_HOME)
    assertEquals("a.go:10 s.Resolve(1)", list.accessibleContext.accessibleDescription, "the usage the keys are on is said")
    assertTrue(added.first().startsWith("Usages of Store.Resolve (6 certain · 0 by name · 1 file)\na.go:10  s.Resolve(1)\n"))
  }

  @Test
  fun `a place too long for its row is cut at its start, and the sizes are the boards'`() {
    val look = boardLook()
    val long = "a/very/deep/" + "folder/".repeat(40) + "store.go:88"
    val cut = fittedTail(look, look.code(), long, 200)
    assertTrue(cut.startsWith("…") && cut.endsWith("store.go:88"), cut)
    assertTrue(look.width(look.code(), cut) <= 200)
    assertEquals("store.go:88", fittedTail(look, look.code(), "store.go:88", 200))
    assertEquals("", fittedTail(look, look.code(), long, 0))
    val ready = j3.code.IndexStatus("/p/x", j3.code.IndexPhase.READY)
    assertEquals(380 + 2 * 12 + 2, indexHoverContent(ready, look)!!.preferredSize.width, "380 wide inside its padding and its line")
    val reading = j3.code.IndexStatus("/p/x", j3.code.IndexPhase.INDEXING, first = true, done = 1, total = 2)
    assertEquals(look.width(look.secondary, "Indexing code · 1 of 2 files") + 16 + 64, indexBarContent(reading, look)!!.preferredSize.width, "the meter starts one kit gap after the words")
    val panel = UsagesPanel(look, {}, {})
    panel.show(UsageResult("x", null, emptyList(), 0, 0, 0, false), "/p")
    assertEquals(6 + 22 + 6 + 1, (panel.getComponent(0) as JComponent).preferredSize.height, "the head is as high as its button and its padding")
  }

  @Test
  fun `the rows in sight follow the picked one`() {
    assertEquals(0, listWindow(0, 0, 50))
    assertEquals(0, listWindow(0, 13, 50))
    assertEquals(1, listWindow(0, 14, 50))
    assertEquals(36, listWindow(0, 49, 50))
    assertEquals(20, listWindow(30, 20, 50), "back up to it")
    assertEquals(30, listWindow(30, 35, 50), "no further than needed")
    assertEquals(0, listWindow(5, 2, 3), "a short list is all in sight")
    assertEquals(36, listWindow(99, -1, 50))
  }
}
