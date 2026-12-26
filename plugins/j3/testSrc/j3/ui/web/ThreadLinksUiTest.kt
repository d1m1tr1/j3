package j3.ui.web

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import j3.settings.BrowserPageContent
import j3.settings.LINK_OPEN_SETTING
import j3.settings.LinkOpen
import j3.ui.chat.LinkTooltipCard
import j3.ui.chat.webLinkAt
import j3.ui.kit.Kit
import j3.ui.kit.KitMode
import j3.ui.kit.KitSpace.dp as S
import j3.ui.kit.LocalKit
import j3.ui.kit.awaitSwingTimers
import j3.ui.kit.capturePanel
import j3.ui.kit.kitValues
import j3.ui.kit.runJ3ComposeUiTest
import j3.ui.kit.testTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.SwingUtilities

/** Visual and interaction checks for #124 and #129 (links, tooltip, menu, bounds, Only you tab) in light and dark. */
@OptIn(ExperimentalTestApi::class)
class ThreadLinksUiTest {
  companion object {
    @JvmStatic
    @BeforeAll
    fun startSkia() {
      ImageBitmap(1, 1)
    }
  }

  @AfterEach
  fun settle() {
    awaitSwingTimers()
  }

  @Test
  fun `mend 8 - webLinkAt matches glyph bounds and returns null in blank space after a link at end of line`() {
    runJ3ComposeUiTest {
      var layout: TextLayoutResult? = null
      val url = "https://docs.pay.example/rounding"
      setContent {
        val kit = kitValues(KitMode.Light, 13)
        JewelTheme(testTheme(kit), swingCompatMode = false) {
          CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f)) {
            Box(Modifier.size(480.dp, 60.dp)) {
              val annotated = buildAnnotatedString {
                append("See ")
                withLink(LinkAnnotation.Clickable(url) {}) { append("guide") }
              }
              BasicText(annotated, onTextLayout = { layout = it })
            }
          }
        }
      }
      waitForIdle()
      val drawn = layout!!
      val guideBox = drawn.getBoundingBox(5)
      assertEquals(url, webLinkAt(drawn, Offset((guideBox.left + guideBox.right) / 2f, (guideBox.top + guideBox.bottom) / 2f)))
      // Blank space well past the right edge of "guide" on the same line must NOT match!
      val lineEnd = drawn.getLineRight(0)
      assertNull(webLinkAt(drawn, Offset(lineEnd + 40f, (guideBox.top + guideBox.bottom) / 2f)))
      // Plain text before the link must NOT match.
      val seeBox = drawn.getBoundingBox(1)
      assertNull(webLinkAt(drawn, Offset((seeBox.left + seeBox.right) / 2f, (seeBox.top + seeBox.bottom) / 2f)))
    }
  }

  @Test
  fun `Settings Browser segmented control toggles setting and tooltip shows address and both ways in light and dark`() {
    for ((mode, name) in listOf(KitMode.Light to "light", KitMode.Dark to "dark")) {
      runJ3ComposeUiTest {
        val picked = mutableListOf<LinkOpen>()
        setContent {
          val kit = kitValues(mode, 13)
          var setting by remember { mutableStateOf(LinkOpen.SYSTEM) }
          JewelTheme(testTheme(kit), swingCompatMode = false) {
            CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f)) {
              Box(Modifier.size(560.dp, 320.dp).background(Kit.colors.surfaceIsland).testTag("links-board").padding(S.s4)) {
                Column(verticalArrangement = Arrangement.spacedBy(S.s4)) {
                  BrowserPageContent(setting, onPick = { setting = it; picked += it }, mac = true)
                  LinkTooltipCard(linkTooltip("https://docs.pay.example/rounding", local = false, setting, browser = true, mac = true))
                  LinkTooltipCard(linkTooltip("http://localhost:5173/cart", local = true, setting, browser = true, mac = true, agentName = "Claude Code"))
                }
              }
            }
          }
        }
        onNodeWithText(LINK_OPEN_SETTING).assertIsDisplayed()
        onNodeWithText("Click: system browser · ⌘ click: a tab of j3").assertIsDisplayed()
        onNodeWithText("Click: a preview that Claude Code can use · ⌘ click: system browser").assertIsDisplayed()
        capturePanel("links-board", "links-$name", 560, 320, "links")
        onNodeWithText("j3").performClick()
        waitForIdle()
        assertEquals(listOf(LinkOpen.J3), picked)
        onNodeWithText("Click: a tab of j3 · ⌘ click: system browser").assertIsDisplayed()
      }
    }
  }

  @Test
  fun `captures light and dark pictures for #124 and #129 - link menu and Only you use this tab`() {
    if (System.getenv("J3_LINKS_SHOTS") != "1") return
    SwingUtilities.invokeAndWait {
      val state = MutableStateFlow(BrowserState("https://docs.pay.example/rounding", control = BrowserControl.USER, userOnly = true))
      val view = object : BrowserView {
        override val component: JComponent = JPanel()
        override val state = state
        override fun navigate(url: String) {}
        override fun back() {}
        override fun forward() {}
        override fun reload() {}
        override fun stop() {}
        override fun find(text: String, forward: Boolean) {}
        override fun zoom(delta: Int) {}
        override fun newTab() {}
        override var onMenu: ((j3.browser.WebSpot) -> Unit)? = null
        override var onLeave: ((Boolean) -> Unit)? = null
        override fun still(spot: j3.browser.WebSpot) = true
        override fun openInTab(url: String, spot: j3.browser.WebSpot) = false
        override fun edit(edit: j3.browser.WebEdit, spot: j3.browser.WebSpot) = false
        override val document = 1L
        override suspend fun screenshot(document: Long): ByteArray? = null
        override suspend fun picture(spot: j3.browser.WebSpot): ByteArray? = null
        override fun savePicture(spot: j3.browser.WebSpot) = false
        override fun close() {}
        override fun developerTools() {}
        override fun takeOver() {}
        override suspend fun resume() {}
        override fun dispose() {}
      }
      val scope = CoroutineScope(Dispatchers.Unconfined)
      val panel = BrowserPanel(view, privateTab = false, scope = scope, agentName = { "Claude Code" })
      val thread = j3.threads.J3Thread("t1", "Round the cart totals", "/repo", "claude", null, j3.threads.ThreadState.IDLE, "s1", 0, 0)
      panel.showThread(threadMark(thread, "t1", works = false))

      val out = Path.of(System.getenv("TEST_UNDECLARED_OUTPUTS_DIR") ?: "/tmp/j3-browser-124-129-shots").resolve("links")
      Files.createDirectories(out)
      val before = com.intellij.ui.JBColor.isBright()
      com.intellij.openapi.util.IconLoader.activate()
      try {
        for (dark in listOf(false, true)) {
          com.intellij.ui.JBColor.setDark(dark)
          val img = BufferedImage(740, 420, BufferedImage.TYPE_INT_ARGB)
          val g = img.createGraphics()
          g.color = j3.ui.kit.KitSwing.color(j3.ui.kit.KitColor.SurfaceFrame)
          g.fillRect(0, 0, img.width, img.height)

          // L2: Only you use this tab + Share with Claude Code
          panel.showState(state.value)
          panel.setSize(680, 96)
          fun layoutTree(c: java.awt.Container) {
            c.doLayout()
            for (child in c.components) if (child is java.awt.Container) layoutTree(child)
          }
          layoutTree(panel)
          val pG = g.create(24, 16, 680, 82)
          panel.paint(pG)
          pG.dispose()

          // L1: Link context menu (web link with globe icon for Open in j3)
          val webMenu = threadLinkMenu(linkMenuEntries(local = false, LinkOpen.SYSTEM, browser = true, mac = true)) {}
          val wmSize = webMenu.preferredSize
          webMenu.setSize(280, wmSize.height)
          webMenu.doLayout()
          val wG = g.create(24, 120, 280, wmSize.height)
          webMenu.paint(wG)
          wG.dispose()

          // L1: Link context menu (local preview link explicitly stating Claude Code can use it)
          val localMenu = threadLinkMenu(linkMenuEntries(local = true, LinkOpen.SYSTEM, browser = true, mac = true, agentName = "Claude Code")) {}
          val lmSize = localMenu.preferredSize
          localMenu.setSize(340, lmSize.height)
          localMenu.doLayout()
          val lG = g.create(328, 120, 340, lmSize.height)
          localMenu.paint(lG)
          lG.dispose()

          // N1 + menu preview (New thread / New browser tab) and ⋮ menu entry preview (New Browser Tab)
          val plusMenu = javax.swing.JPopupMenu().apply {
            background = j3.ui.kit.KitSwing.color(j3.ui.kit.KitColor.SurfaceIsland)
            add(menuRow(browserWord("tabs.add.thread"), "thread", "⌘N") {})
            add(menuRow(browserWord("tabs.add.browser"), "globe", "⌘T") {})
          }
          val pmSize = plusMenu.preferredSize
          plusMenu.setSize(280, pmSize.height)
          plusMenu.doLayout()
          val pmG = g.create(24, 260, 280, pmSize.height)
          plusMenu.paint(pmG)
          pmG.dispose()

          g.dispose()
          val name = if (dark) "browser-124-129-dark.png" else "browser-124-129-light.png"
          assertTrue(ImageIO.write(img, "png", out.resolve(name).toFile()))
        }
      }
      finally {
        com.intellij.ui.JBColor.setDark(!before)
      }
      scope.cancel()
    }
  }
}
