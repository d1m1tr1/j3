package j3.dev

import com.intellij.ide.ui.LafManager
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.PathManager
import j3.ui.kit.KitSwing
import com.intellij.util.ui.UIUtil
import j3.J3Paths
import j3.browser.WebEdit
import j3.browser.WebSpot
import j3.ui.J3_DARK
import j3.ui.J3_LIGHT
import j3.ui.web.BrowserControl
import j3.ui.web.BrowserPanel
import j3.ui.web.BrowserState
import j3.ui.web.BrowserView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import java.awt.Color
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.event.ComponentEvent
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import javax.imageio.ImageIO
import javax.swing.JComponent
import javax.swing.SwingUtilities

private const val SHOP = "http://localhost:5173/shop"

/** The page area of frame 5 in docs/design/2026-12-14-web-preview/generate.py.
 * The site's own light palette does not change when j3 changes theme. */
private class Shop(private val columns: Int) : JComponent() {
  val pageHeight = if (columns == 4) 226 else 358

  override fun paintComponent(g: Graphics) {
    val brush = g.create() as Graphics2D
    try {
      brush.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
      brush.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
      val scale = com.intellij.ui.scale.JBUIScale.scale(1f).toDouble()
      brush.scale(scale, scale)
      val w = (width / scale).toInt()
      val ink = 0x23262B
      fun tile(x: Int, y: Int, width: Int, height: Int, radius: Int, color: Int) {
        brush.color = Color(color)
        brush.fillRoundRect(x, y, width, height, radius * 2, radius * 2)
      }
      fun words(text: String, x: Int, y: Int, size: Int, color: Int = ink, bold: Boolean = false) {
        brush.font = Font(Font.SANS_SERIF, if (bold) Font.BOLD else Font.PLAIN, size)
        brush.color = Color(color)
        brush.drawString(text, x, y)
      }
      tile(0, 0, w + 1, (height / scale).toInt() + 1, 0, 0xFBFAF7)
      words("Tern & Co.", 16, 28, 13, bold = true)
      words("Shop", w - 166, 27, 12)
      words("About", w - 122, 27, 12)
      tile(w - 74, 12, 58, 22, 10, ink)
      words("Cart · 2", w - 65, 27, 12, 0xFFFFFF)
      tile(16, 44, w - 32, 56, 8, 0xE9EEF8)
      words("Winter coats, made to last", 28, 68, 15, bold = true)
      words("Free repairs for ten years.", 28, 85, 12, 0x555A62)
      val items = listOf(Triple("Field coat", 240, 0xC9B79C), Triple("Wool scarf", 45, 0x9FB0C4),
                         Triple("Rain shell", 180, 0xB6C2A8), Triple("Mittens", 30, 0xD2A6A0))
      val space = w - 32 + 10
      for ((index, item) in items.withIndex()) {
        val col = index % columns
        val x = 16 + col * space / columns
        val y = 110 + index / columns * 124
        val card = (col + 1) * space / columns - col * space / columns - 10
        tile(x, y, card, 114, 8, 0xE4E2DC)
        tile(x + 1, y + 1, card - 2, 112, 7, 0xFFFFFF)
        tile(x + 9, y + 9, card - 18, 54, 5, item.third)
        words(item.first, x + 9, y + 82, 11)
        words("€ " + item.second, x + 9, y + 100, 11, 0x6B6E75)
      }
    }
    finally {
      brush.dispose()
    }
  }
}

private class ShopView(initial: BrowserState, columns: Int) : BrowserView {
  override val component = Shop(columns)
  override val state = MutableStateFlow(initial)
  override fun navigate(url: String) {}
  override fun back() {}
  override fun forward() {}
  override fun reload() {}
  override fun stop() {}
  override fun find(text: String, forward: Boolean) {}
  override fun zoom(delta: Int) {}
  override var onMenu: ((WebSpot) -> Unit)? = null
  override fun still(spot: WebSpot) = true
  override fun openInTab(url: String, spot: WebSpot) = true
  override fun edit(edit: WebEdit, spot: WebSpot) = true
  override val document = 0L
  override suspend fun screenshot(document: Long): ByteArray? = null
  override suspend fun picture(spot: WebSpot): ByteArray? = null
  override fun savePicture(spot: WebSpot) = true
  override fun newTab() {}
  override fun close() {}
  override fun developerTools() {}
  override fun takeOver() {}
  override suspend fun resume() {}
  override fun dispose() {}
}

/** Paint only this detached production panel. Its view cannot open a browser or visit any address. */
private fun shopPicture(width: Int, state: BrowserState): BufferedImage {
  val view = ShopView(state, if (width == 664) 4 else 2)
  // Never record the shop as a visit, even on the user tab.
  val scope = CoroutineScope(Dispatchers.EDT).apply { cancel() }
  try {
    val panel = BrowserPanel(view, false, scope, agentName = { "Codex" })
    panel.setSize(KitSwing.space(width), KitSwing.space(460))
    panel.dispatchEvent(ComponentEvent(panel, ComponentEvent.COMPONENT_RESIZED))
    fun layout() = UIUtil.uiTraverser(panel).forEach { it.doLayout() }
    // The address wraps at its actual width. Lay it out before measuring the toolbar.
    repeat(3) { layout() }
    val top = SwingUtilities.convertPoint(view.component, 0, 0, panel).y
    panel.setSize(panel.width, top + KitSwing.space(view.component.pageHeight))
    repeat(2) { layout() }
    val height = (panel.height.toDouble() * width / panel.width).toInt()
    val picture = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
    val g = picture.createGraphics()
    try {
      g.scale(width.toDouble() / panel.width, height.toDouble() / panel.height)
      panel.printAll(g)
    }
    finally {
      g.dispose()
    }
    return picture
  }
  finally {
    view.dispose()
  }
}

private fun shotsHome(): Path? {
  if (!ApplicationManager.getApplication().isInternal) return null
  val user = Path.of(System.getProperty("user.home"))
  val home = J3Paths.home()
  if (home.parent == user && devHomeProblem(System.getProperty("j3.home"), user.toString()) == null &&
      !Files.isSymbolicLink(home) && home.toRealPath() == user.toRealPath().resolve(home.fileName)) return home
  if (home != user.resolve(".j3-dev-jcef/home")) return null
  val paths = listOf(home, PathManager.getConfigDir(), PathManager.getSystemDir(), PathManager.getPluginsDir(), PathManager.getLogDir())
  return home.takeIf { trialFolders(user, paths) }
}

/** browser-shots: both j3 themes. Only the shop content and tab state are simulated. */
internal suspend fun browserShots(): String {
  val home = withContext(Dispatchers.IO) { shotsHome() } ?: return "not run: outside a dev home"
  val shop = BrowserState(address = SHOP, title = "Tern & Co.", back = true)
  val scenes = listOf(
    "shop" to shop,
    "takeover" to shop.copy(control = BrowserControl.AGENT),
    "resume" to shop.copy(control = BrowserControl.USER),
    "error" to shop.copy(unavailable = true),
  )
  var pictures = 0
  inBothThemes { theme ->
    val expected = if (theme == "light") J3_LIGHT else J3_DARK
    withContext(Dispatchers.EDT) { check(LafManager.getInstance().currentUIThemeLookAndFeel?.id == expected) }
    for (width in listOf(664, 360)) {
      for ((scene, state) in scenes) {
        val image = withContext(Dispatchers.EDT) { shopPicture(width, state) }
        withContext(Dispatchers.IO) {
          check(shotsHome() == home)
          val file = Files.createTempFile(home, ".browser-", ".png")
          try {
            Files.newOutputStream(file).use { check(ImageIO.write(image, "png", it)) }
            Files.move(file, home.resolve("dev-browser-$scene-$width-$theme.png"), ATOMIC_MOVE, REPLACE_EXISTING)
          }
          finally {
            Files.deleteIfExists(file)
          }
        }
        pictures++
      }
    }
  }
  return "pictures=$pictures widths=664,360 shop=simulated"
}
