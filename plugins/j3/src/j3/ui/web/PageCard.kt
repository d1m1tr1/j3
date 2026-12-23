package j3.ui.web

import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.components.ActionLink
import com.intellij.util.ui.JBUI
import j3.ui.kit.KitColor
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSwing
import java.awt.Dimension
import java.awt.Font
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Insets
import java.awt.Point
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JTextArea

private const val CARD_WIDTH = 328
private const val CARD_KEYS = 56

/** The card of a page (B2): what it is, in words, with a link where there is something to do. */
internal class PageCardView(private val card: PageCard, mark: Icon?, font: Font, small: Font, private val onLink: (CardLink) -> Unit) : JPanel(GridBagLayout()) {
  /** The link, for the focus of the popup; null when the card only tells. */
  val link: ActionLink? = card.link?.let { link ->
    val words = when (link) {
      CardLink.SYSTEM_BROWSER -> "card.link.system"
      CardLink.SHOW_IN_FILES -> "card.link.files"
      CardLink.TRY_AGAIN -> "card.link.retry"
    }
    ActionLink(browserWord(words)) { follow() }.apply {
      foreground = KitSwing.color(KitColor.Link)
      this.font = font
    }
  }

  /** What a press on the link does. */
  fun follow() {
    card.link?.let(onLink)
  }

  private val inner = KitSwing.space(CARD_WIDTH - 2 * KitSpace.s4)

  init {
    background = KitSwing.color(KitColor.SurfaceIsland)
    border = JBUI.Borders.empty(KitSpace.s3, KitSpace.s4)
    getAccessibleContext().accessibleName = card.title
    getAccessibleContext().accessibleDescription = (listOf(card.text) + card.rows.map { (key, value) -> "$key $value" }).joinToString(" ")
    var row = 0
    fun put(part: JComponent, x: Int = 0, wide: Boolean = true) = add(part, GridBagConstraints().apply {
      gridx = x
      gridy = row
      gridwidth = if (wide) 2 else 1
      weightx = if (wide || x == 1) 1.0 else 0.0
      anchor = GridBagConstraints.NORTHWEST
      fill = GridBagConstraints.HORIZONTAL
      insets = Insets(if (row == 0) 0 else KitSwing.space(if (wide) KitSpace.s2 else KitSpace.s1), 0, 0, if (wide || x == 1) 0 else KitSwing.space(KitSpace.s2))
    })
    put(plain(card.title, font.deriveFont(Font.BOLD), KitColor.Ink).apply {
      icon = mark
      iconTextGap = KitSwing.space(KitSpace.s2)
    })
    row++
    put(lines(card.text, font, inner, byWord = true))
    for ((key, value) in card.rows) {
      row++
      put(plain(key, small, KitColor.InkMuted).apply { preferredSize = Dimension(KitSwing.space(CARD_KEYS), preferredSize.height) }, wide = false)
      put(lines(value, font, inner - KitSwing.space(CARD_KEYS + KitSpace.s2), byWord = card.link != CardLink.SHOW_IN_FILES), x = 1, wide = false)
    }
    if (link != null) {
      row++
      add(link, GridBagConstraints().apply {
        gridy = row
        gridwidth = 2
        anchor = GridBagConstraints.WEST
        insets = Insets(KitSwing.space(KitSpace.s2), 0, 0, 0)
      })
    }
  }

  override fun getPreferredSize() = Dimension(KitSwing.space(CARD_WIDTH), super.getPreferredSize().height)
}

private fun plain(words: String, font: Font, color: KitColor) = JLabel().apply {
  putClientProperty("html.disable", true)
  text = words
  this.font = font
  foreground = KitSwing.color(color)
}

/** Words over as many lines as [width] needs. */
private fun lines(words: String, font: Font, width: Int, byWord: Boolean) = JTextArea(words).apply {
  isEditable = false
  isFocusable = false
  isOpaque = false
  border = null
  lineWrap = true
  wrapStyleWord = byWord
  this.font = font
  foreground = KitSwing.color(KitColor.Ink)
  // The height of a text follows its width.
  setSize(width, Short.MAX_VALUE.toInt())
  preferredSize = Dimension(width, preferredSize.height)
}

/** Shows [card] under [anchor]. Esc and a press outside close it; what is given back does it from here. */
internal fun showPageCard(card: PageCardView, anchor: JComponent): () -> Unit {
  val popup = JBPopupFactory.getInstance().createComponentPopupBuilder(card, card.link ?: card)
    .setRequestFocus(true).setFocusable(true).setCancelKeyEnabled(true).setCancelOnClickOutside(true).createPopup()
  popup.show(RelativePoint(anchor, Point(0, anchor.height + KitSwing.space(KitSpace.s1))))
  return { if (!popup.isDisposed) popup.cancel() }
}
