package j3.dev

import j3.ui.kit.Kit
import j3.ui.kit.KitColor
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSpace.dp as S
import j3.ui.kit.KitSwing
import j3.ui.kit.kitType
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import j3.ui.LocalShown
import j3.ui.Shown
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Density
import j3.ui.Ink
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import javax.swing.JComponent

/**
 * The states sheet of the dev build: every control of a family in each state it has, at the three widths of a
 * panel, in one picture, and the contrast of every colour of words on its ground. Drawn off screen: no window opens.
 */
internal object StatesSheet {
  /** The widths of a panel that a sheet is drawn at. */
  val WIDTHS = listOf(280, 360, 520)

  /**
   * [content] in j3's theme, [width] wide and as tall as it comes, [maxHeight] at most; with [whole], [maxHeight]
   * tall whatever it holds, as a window is. The picture is the last of [frames] after the first. [act] may send the page
   * something after its first frame (the pointer), and then the frames go on. On the UI thread only.
   */
  @OptIn(org.jetbrains.jewel.foundation.ExperimentalJewelApi::class)
  fun compose(width: Int, maxHeight: Int = 1600, whole: Boolean = false, frames: Int = 3, act: (androidx.compose.ui.ImageComposeScene) -> Unit = {}, content: @Composable () -> Unit): BufferedImage {
    var height = 0
    val scene = androidx.compose.ui.ImageComposeScene(width, maxHeight, Density(1f)) {
      org.jetbrains.jewel.bridge.theme.SwingBridgeTheme {
        j3.ui.kit.ProvideKit { Box(Modifier.fillMaxWidth().onGloballyPositioned { height = it.size.height }) { content() } }
      }
    }
    try {
      // The first frames lay the page out and let what it starts settle; the last one is the picture.
      var image = scene.render(0)
      act(scene)
      for (frame in 1..frames) image = scene.render(frame * 16_000_000L)
      val bytes = image.encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG)?.bytes ?: return BufferedImage(width, 1, BufferedImage.TYPE_INT_RGB)
      val drawn = javax.imageio.ImageIO.read(java.io.ByteArrayInputStream(bytes))
      return drawn.getSubimage(0, 0, width, if (whole) maxHeight else height.coerceIn(1, maxHeight))
    }
    finally {
      scene.close()
    }
  }

  /** [component] laid out [width] wide at the height it wants then, and drawn. On the UI thread only. */
  fun swing(component: JComponent, width: Int): BufferedImage {
    component.setSize(width, 10_000)
    com.intellij.util.ui.UIUtil.uiTraverser(component).forEach { it.doLayout() }
    val height = component.preferredSize.height.coerceIn(1, 4_000)
    component.setSize(width, height)
    com.intellij.util.ui.UIUtil.uiTraverser(component).forEach { it.doLayout() }
    val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
    val graphics = image.createGraphics()
    graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
    component.paint(graphics)
    graphics.dispose()
    return image
  }

  /** [images] one under the other, each under its [titles] line, on the ground of the window. */
  fun stack(images: List<BufferedImage>, titles: List<String> = emptyList(), gap: Int = KitSpace.s3): BufferedImage {
    val caption = kitType().badge
    val head = if (titles.isEmpty()) 0 else caption.line + KitSpace.s1
    val width = images.maxOfOrNull { it.width } ?: 1
    val height = images.sumOf { it.height + head } + gap * (images.size - 1).coerceAtLeast(0)
    val out = BufferedImage(width.coerceAtLeast(1), height.coerceAtLeast(1), BufferedImage.TYPE_INT_RGB)
    val graphics = out.createGraphics()
    graphics.color = KitSwing.color(KitColor.SurfaceFrame)
    graphics.fillRect(0, 0, out.width, out.height)
    graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
    graphics.font = Font(Font.SANS_SERIF, Font.PLAIN, caption.size)
    var y = 0
    for ((at, image) in images.withIndex()) {
      titles.getOrNull(at)?.let {
        graphics.color = KitSwing.color(KitColor.InkMuted)
        graphics.drawString(it, KitSpace.s1, y + KitSpace.s0_5 + graphics.fontMetrics.ascent)
      }
      graphics.drawImage(image, 0, y + head, null)
      y += image.height + head + gap
    }
    graphics.dispose()
    return out
  }

  /** [images] side by side, their tops level. */
  fun beside(images: List<BufferedImage>, gap: Int = KitSpace.s6): BufferedImage {
    val width = images.sumOf { it.width } + gap * (images.size + 1)
    val height = (images.maxOfOrNull { it.height } ?: 1) + 2 * gap
    val out = BufferedImage(width.coerceAtLeast(1), height, BufferedImage.TYPE_INT_RGB)
    val graphics = out.createGraphics()
    graphics.color = KitSwing.color(KitColor.SurfaceFrame)
    graphics.fillRect(0, 0, out.width, out.height)
    var x = gap
    for (image in images) {
      graphics.drawImage(image, x, gap, null)
      x += image.width + gap
    }
    graphics.dispose()
    return out
  }

  /**
   * The contrast of each of [inks] in the theme that is [dark] or light, as lines for the log. One that is under
   * its limit begins with `ERROR`, unless it is the known exception in its own colours and at its own ratio
   * ([j3.ui.acceptedLow]): that one begins with `known`. The first of the pair is how many begin with `ERROR`.
   */
  fun contrastLines(theme: String, dark: Boolean, inks: List<Ink>): Pair<Int, List<String>> {
    fun start(ink: Ink) = when {
      ink.readable -> "ok "
      j3.ui.acceptedLow(ink, dark) -> "known exception, as the boards draw it: "
      else -> "ERROR contrast under its limit: "
    }
    return inks.count { !it.readable && !j3.ui.acceptedLow(it, dark) } to inks.map { start(it) + "$theme · " + it.line() }
  }
}

/** A row of the sheet: [content] as it is, and then once more as it is under the pointer. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StateRow(title: String, content: @Composable () -> Unit) {
  BasicText(title, style = Kit.type.badge.copy(color = Kit.colors.inkMuted))
  FlowRow(horizontalArrangement = Arrangement.spacedBy(S.s1_5), verticalArrangement = Arrangement.spacedBy(S.s1_5)) {
    content()
    CompositionLocalProvider(LocalShown provides Shown(hovered = true)) { content() }
  }
}

/** The buttons of the Compose parts in each of their states. [long] is a label longer than a panel is wide. */
@Composable
internal fun ButtonStatesPage(long: String) {
  Column(Modifier.fillMaxWidth().background(Kit.colors.surfaceIsland).padding(S.s2 + S.s0_5), verticalArrangement = Arrangement.spacedBy(S.s2)) {
    StateRow("PillButton: main, plain, both disabled; then all hovered") {
      j3.ui.chat.PillButton(j3.ui.chat.APPROVE_ONCE, primary = true, tip = null) {}
      j3.ui.chat.PillButton(j3.ui.chat.DENY_ONCE, primary = false, tip = null) {}
      j3.ui.chat.PillButton(j3.ui.chat.APPROVE_ONCE, primary = true, tip = null, enabled = false) {}
      j3.ui.chat.PillButton(j3.ui.chat.DENY_ONCE, primary = false, tip = null, enabled = false) {}
    }
    StateRow("PillButton with a long label") { j3.ui.chat.PillButton(long, primary = false, tip = null) {} }
    StateRow("Icon buttons: enabled, disabled, of Details; then hovered") {
      j3.ui.chat.IconBox("Attach", {}) { ink -> with(j3.ui.chat.ControlGlyphs) { plus(ink) } }
      j3.ui.chat.IconBox("Attach", {}, enabled = false) { ink -> with(j3.ui.chat.ControlGlyphs) { plus(ink) } }
      j3.ui.details.GlyphButton("Open a terminal here", j3.ui.details.terminalGlyph) {}
      j3.ui.details.GlyphButton("Copy path", j3.ui.details.copyGlyph) {}
      j3.ui.details.GlyphButton("Restore", j3.ui.details.restoreGlyph, off = true) {}
      j3.ui.details.GlyphButton("Run", j3.ui.details.runTriangle) {}
      j3.ui.details.GlyphButton("Stop", j3.ui.details.stopSquare) {}
    }
    StateRow("Links") {
      j3.ui.details.LinkText("Show in thread") {}
      j3.ui.details.LinkText("Account limits", small = true) {}
    }
  }
}
