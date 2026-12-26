package j3.ui.web

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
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
import androidx.compose.ui.test.onNodeWithTag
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
import org.jetbrains.jewel.markdown.rendering.InlinesStyling
import org.jetbrains.jewel.markdown.rendering.MarkdownStyling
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
  fun `mend 8 - webLinkAt hits every interior pixel across glyphs, last glyph, wrapped lines, and RTL while rejecting blank space`() {
    runJ3ComposeUiTest {
      var ltrLayout: TextLayoutResult? = null
      var wrappedLayout: TextLayoutResult? = null
      var rtlLayout: TextLayoutResult? = null
      val url = "https://docs.pay.example/rounding"
      setContent {
        val kit = kitValues(KitMode.Light, 13)
        JewelTheme(testTheme(kit), swingCompatMode = false) {
          CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f)) {
            Column {
              Box(Modifier.size(480.dp, 40.dp)) {
                val annotated = buildAnnotatedString {
                  append("See ")
                  withLink(LinkAnnotation.Clickable(url) {}) { append("guide") }
                }
                BasicText(annotated, onTextLayout = { ltrLayout = it })
              }
              // Narrow box forces the link itself to wrap across multiple visual lines.
              Box(Modifier.size(110.dp, 80.dp)) {
                val wrapped = buildAnnotatedString {
                  append("Open ")
                  withLink(LinkAnnotation.Clickable(url) {}) { append("very-long-wrapping-guide-link") }
                }
                BasicText(wrapped, onTextLayout = { wrappedLayout = it })
              }
              // Right-to-left Hebrew link surrounded by LTR text.
              Box(Modifier.size(480.dp, 40.dp)) {
                val rtl = buildAnnotatedString {
                  append("See ")
                  withLink(LinkAnnotation.Clickable(url) {}) { append("קישור") }
                  append(" now")
                }
                BasicText(rtl, onTextLayout = { rtlLayout = it })
              }
            }
          }
        }
      }
      waitForIdle()

      fun assertEveryInteriorPixelHits(drawn: TextLayoutResult, linkStart: Int, linkEnd: Int, label: String) {
        var checked = 0
        for (idx in linkStart until linkEnd) {
          val box = drawn.getBoundingBox(idx)
          val minX = minOf(box.left, box.right)
          val maxX = maxOf(box.left, box.right)
          val y = (box.top + box.bottom) / 2f
          if (maxX - minX < 1f) continue
          var x = kotlin.math.ceil(minX.toDouble()).toInt()
          val lastX = kotlin.math.floor(maxX.toDouble()).toInt()
          while (x <= lastX) {
            val px = x.toFloat().coerceIn(minX + 0.05f, maxX - 0.05f)
            assertEquals(url, webLinkAt(drawn, Offset(px, y)), "$label char[$idx] at x=$px in [$minX..$maxX]")
            checked++
            x++
          }
        }
        assertTrue(checked >= (linkEnd - linkStart) * 3, "$label sampled too few pixels: $checked")
      }

      // 1. LTR link including trailing halves and final glyph at text end ("guide" = 4..9).
      val ltr = ltrLayout!!
      assertEveryInteriorPixelHits(ltr, 4, 9, "LTR")
      val lineEnd = ltr.getLineRight(0)
      val midY = (ltr.getLineTop(0) + ltr.getLineBottom(0)) / 2f
      assertNull(webLinkAt(ltr, Offset(lineEnd + 2f, midY)), "blank space right after last glyph must be null")
      assertNull(webLinkAt(ltr, Offset(lineEnd + 40f, midY)), "distant blank space must be null")
      val seeBox = ltr.getBoundingBox(1)
      assertNull(webLinkAt(ltr, Offset((seeBox.left + seeBox.right) / 2f, midY)), "plain text before link must be null")

      // 2. Wrapped link spanning >= 2 lines: every interior pixel on every line hits; blank space after each line is null.
      val wrapped = wrappedLayout!!
      assertTrue(wrapped.lineCount >= 2, "expected wrapped link to span >= 2 lines, got ${wrapped.lineCount}")
      assertEveryInteriorPixelHits(wrapped, 5, 5 + "very-long-wrapping-guide-link".length, "wrapped")
      for (line in 0 until wrapped.lineCount) {
        val y = (wrapped.getLineTop(line) + wrapped.getLineBottom(line)) / 2f
        assertNull(webLinkAt(wrapped, Offset(wrapped.getLineRight(line) + 3f, y)), "blank space after wrapped line $line")
      }

      // 3. RTL link ("קישור" = 4..9): every interior pixel hits; plain text around it is null.
      val rtl = rtlLayout!!
      assertEveryInteriorPixelHits(rtl, 4, 9, "RTL")
      val rtlMidY = (rtl.getLineTop(0) + rtl.getLineBottom(0)) / 2f
      assertNull(webLinkAt(rtl, Offset(rtl.getLineRight(0) + 10f, rtlMidY)), "blank space after RTL line")
    }
  }

  @OptIn(org.jetbrains.jewel.foundation.ExperimentalJewelApi::class)
  @Suppress("DEPRECATION")
  private fun testMarkdownStyling(kit: j3.ui.kit.KitValues): MarkdownStyling {
    val span = androidx.compose.ui.text.SpanStyle()
    val inlines = InlinesStyling(
      textStyle = kit.text.body,
      inlineCode = span,
      link = androidx.compose.ui.text.SpanStyle(color = kit.colors.link),
      linkDisabled = span,
      linkFocused = span,
      linkHovered = span,
      linkPressed = span,
      linkVisited = span,
      emphasis = span,
      strongEmphasis = span,
      inlineHtml = span,
    )
    val pad = androidx.compose.foundation.layout.PaddingValues(0.dp)
    val zero = 0.dp
    val none = androidx.compose.ui.graphics.Color.Unspecified
    val rect = androidx.compose.ui.graphics.RectangleShape
    return MarkdownStyling(
      blockVerticalSpacing = zero,
      paragraph = MarkdownStyling.Paragraph(inlines),
      heading = MarkdownStyling.Heading(
        MarkdownStyling.Heading.H1(inlines, zero, none, zero, pad),
        MarkdownStyling.Heading.H2(inlines, zero, none, zero, pad),
        MarkdownStyling.Heading.H3(inlines, zero, none, zero, pad),
        MarkdownStyling.Heading.H4(inlines, zero, none, zero, pad),
        MarkdownStyling.Heading.H5(inlines, zero, none, zero, pad),
        MarkdownStyling.Heading.H6(inlines, zero, none, zero, pad),
      ),
      blockQuote = MarkdownStyling.BlockQuote(pad, zero, none, null, androidx.compose.ui.graphics.StrokeCap.Butt, none),
      code = MarkdownStyling.Code(
        MarkdownStyling.Code.Indented(kit.text.code, pad, rect, none, zero, none, false, false),
        MarkdownStyling.Code.Fenced(kit.text.code, pad, rect, none, zero, none, false, false, kit.text.code, pad, MarkdownStyling.Code.Fenced.InfoPosition.Hide),
      ),
      list = MarkdownStyling.List(
        MarkdownStyling.List.Ordered(
          kit.text.body, zero, zero, androidx.compose.ui.text.style.TextAlign.Start, zero, zero, pad,
          MarkdownStyling.List.Ordered.NumberFormatStyles(MarkdownStyling.List.Ordered.NumberFormatStyles.NumberFormatStyle.Decimal),
        ),
        MarkdownStyling.List.Unordered('•', kit.text.body, zero, zero, zero, pad, zero, null),
      ),
      image = MarkdownStyling.Image(androidx.compose.ui.Alignment.Center, androidx.compose.ui.layout.ContentScale.Fit, pad, rect, none, zero, none),
      thematicBreak = MarkdownStyling.ThematicBreak(pad, zero, none),
      htmlBlock = MarkdownStyling.HtmlBlock(kit.text.body, pad, rect, none, zero, none, false),
    )
  }

  @OptIn(org.jetbrains.jewel.foundation.ExperimentalJewelApi::class)
  @Test
  fun `mend 7 - Cmd+Enter held over 250ms keeps modifier on focused link and unconsumed Cmd+Enter never leaks to a mouse click`() {
    runJ3ComposeUiTest {
      val opened = mutableListOf<Triple<String, LinkButton, Boolean>>()
      val plainClicks = mutableListOf<String>()
      val url = "https://docs.pay.example/rounding"
      val modKey = if (com.intellij.openapi.util.SystemInfoRt.isMac) Key.MetaLeft else Key.CtrlLeft
      setContent {
        val kit = kitValues(KitMode.Light, 13)
        val styling = remember(kit) { testMarkdownStyling(kit) }
        val renderer = remember(styling) { j3.ui.chat.J3BlockRenderer(styling, emptyList()) }
        val block = remember(url) {
          org.jetbrains.jewel.markdown.MarkdownBlock.Paragraph(
            listOf(
              org.jetbrains.jewel.markdown.InlineMarkdown.Text("See "),
              org.jetbrains.jewel.markdown.InlineMarkdown.Link(
                destination = url,
                title = null,
                inlineContent = listOf(org.jetbrains.jewel.markdown.InlineMarkdown.Text("guide")),
              ),
            ),
          )
        }
        JewelTheme(testTheme(kit), swingCompatMode = false) {
          CompositionLocalProvider(
            LocalKit provides kit,
            LocalDensity provides Density(1f),
            j3.ui.chat.LocalThreadLinkHandler provides j3.ui.chat.ThreadLinkHandler(
              onOpen = { u, b, m, _ -> opened += Triple(u, b, m) },
              onMenu = {},
              tooltip = { null },
            ),
          ) {
            Column {
              Box(Modifier.size(480.dp, 40.dp)) {
                renderer.RenderParagraph(
                  block = block,
                  styling = styling.paragraph,
                  enabled = true,
                  onUrlClick = { plainClicks += it },
                  modifier = Modifier.testTag("para"),
                )
              }
              Box(Modifier.size(40.dp, 20.dp).focusable().testTag("other"))
            }
          }
        }
      }
      waitForIdle()
      val linkNode = onNodeWithText("See guide")
      // 1. Focus the link via Tab and press plain Enter -> modifier = false.
      linkNode.performKeyInput { pressKey(Key.Tab) }
      waitForIdle()
      linkNode.performKeyInput { pressKey(Key.Enter) }
      waitForIdle()
      assertEquals(listOf(Triple(url, LinkButton.PRIMARY, false)), opened, "plain Enter on focused link")

      // 2. Hold Cmd+Enter for 350ms (> old 250ms timer) -> modifier = true.
      opened.clear()
      linkNode.performKeyInput {
        keyDown(modKey)
        keyDown(Key.Enter)
      }
      Thread.sleep(350)
      linkNode.performKeyInput {
        keyUp(Key.Enter)
        keyUp(modKey)
      }
      waitForIdle()
      assertEquals(
        listOf(Triple(url, LinkButton.PRIMARY, true)),
        opened,
        "Cmd+Enter held > 250ms must pass modifier=true (plainClicks=$plainClicks)",
      )

      // 3. Unconsumed Cmd+Enter (focus on "other", NOT on the link) followed immediately by a plain mouse click -> modifier = false!
      opened.clear()
      val otherNode = onNodeWithTag("other")
      otherNode.requestFocus()
      waitForIdle()
      otherNode.performKeyInput {
        keyDown(modKey)
        keyDown(Key.Enter)
        keyUp(Key.Enter)
        keyUp(modKey)
      }
      waitForIdle()
      assertTrue(opened.isEmpty(), "unconsumed Cmd+Enter outside link must not open anything")
      // Now click the link with the mouse (no modifier held): must NOT inherit the earlier Cmd+Enter!
      linkNode.performMouseInput {
        moveTo(Offset(42f, 8f))
        press()
        release()
      }
      waitForIdle()
      assertEquals(
        listOf(Triple(url, LinkButton.PRIMARY, false)),
        opened,
        "unconsumed Cmd+Enter must never leak modifier=true to a subsequent plain mouse click",
      )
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
  fun `link menu uses quiet Kit MenuLine separator and Only you use this tab renders cleanly in light and dark`() {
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

      val writeShots = System.getenv("J3_LINKS_SHOTS") == "1"
      val out = Path.of(System.getenv("TEST_UNDECLARED_OUTPUTS_DIR") ?: "/tmp/j3-browser-124-129-shots").resolve("links")
      if (writeShots) Files.createDirectories(out)
      val before = com.intellij.ui.JBColor.isBright()
      com.intellij.openapi.util.IconLoader.activate()
      try {
        for (dark in listOf(false, true)) {
          com.intellij.ui.JBColor.setDark(dark)
          val img = BufferedImage(740, 290, BufferedImage.TYPE_INT_ARGB)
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

          // L1: Real link context menu (web link with globe icon and quiet MenuLine separator)
          val webMenu = threadLinkMenu(linkMenuEntries(local = false, LinkOpen.SYSTEM, browser = true, mac = true)) {}
          assertTrue(webMenu.components.any { it is MenuLine }, "web link menu must use quiet MenuLine")
          assertTrue(webMenu.components.none { it is javax.swing.JPopupMenu.Separator }, "must not use bright JSeparator")
          val wmSize = webMenu.preferredSize
          webMenu.setSize(280, wmSize.height)
          layoutTree(webMenu)
          val wG = g.create(24, 120, 280, wmSize.height)
          webMenu.paint(wG)
          wG.dispose()

          // L1: Real link context menu (local preview link stating agent access, quiet MenuLine separator)
          val localMenu = threadLinkMenu(linkMenuEntries(local = true, LinkOpen.SYSTEM, browser = true, mac = true, agentName = "Claude Code")) {}
          assertTrue(localMenu.components.any { it is MenuLine }, "local link menu must use quiet MenuLine")
          val lmSize = localMenu.preferredSize
          localMenu.setSize(340, lmSize.height)
          layoutTree(localMenu)
          val lG = g.create(328, 120, 340, lmSize.height)
          localMenu.paint(lG)
          lG.dispose()

          g.dispose()
          if (writeShots) {
            val name = if (dark) "browser-124-129-dark.png" else "browser-124-129-light.png"
            assertTrue(ImageIO.write(img, "png", out.resolve(name).toFile()))
          }
        }
      }
      finally {
        com.intellij.ui.JBColor.setDark(!before)
      }
      scope.cancel()
    }
  }
}
