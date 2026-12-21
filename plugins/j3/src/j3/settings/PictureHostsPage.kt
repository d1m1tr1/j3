package j3.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.options.SearchableConfigurable
import j3.ui.chat.pictureGlyph
import j3.ui.kit.Kit
import j3.ui.kit.KitButton
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSpace.dp as S
import j3.ui.kit.KitSwing
import j3.ui.kit.KitSwingType
import j3.ui.kit.MotionSetting
import j3.ui.kit.Segmented
import j3.ui.kit.SettingsCard
import j3.ui.kit.SettingsRow
import java.awt.BorderLayout
import java.awt.Dimension
import javax.swing.JComponent
import javax.swing.JPanel

/** One remembered host on Settings › Appearance: the project's name and folder, and the host. */
data class HostRow(val projectName: String, val project: String, val host: String)

/** The remembered hosts of [all] as rows: by the project's name, then by host. */
fun hostRows(all: Map<String, List<String>>): List<HostRow> =
  all.flatMap { (project, hosts) -> hosts.map { HostRow(project.trimEnd('/').substringAfterLast('/').ifEmpty { project }, project, it) } }
    .sortedWith(compareBy({ it.projectName.lowercase() }, { it.project }, { it.host }))

/** The words over the list of remembered hosts, and in place of it when there are none. */
const val HOSTS_HINT = "Pictures from these hosts load without asking, in the threads of their project. Any other picture from the web waits for Load."
const val NO_HOSTS = "No host is remembered. Always from <host> under a picture adds one."

/** The label of the setting that says whether live marks move (board #74 M5). */
const val MOTION_SETTING = "Motion"

/**
 * Settings › Appearance: the card of [MOTION_SETTING], which takes effect at once, then the platform's page, and under it the hosts whose pictures load without asking
 * ([j3.ui.chat.PictureHosts]), each with Remove. Remove takes effect at once.
 */
internal class J3AppearanceConfigurable(private val platform: Configurable) : SearchableConfigurable {
  private val hosts = j3.ui.chat.PictureHosts.shared

  override fun getId(): String = SettingsPage.APPEARANCE.id
  override fun getDisplayName(): String = platform.displayName

  /** Asks the Motion control for the keyboard; set while the page is made. */
  private var askMotion: (() -> Boolean)? = null

  /** Puts the keyboard on the Motion control. False while the page is not made. On the UI thread. */
  internal fun focusMotion(): Boolean = askMotion?.invoke() ?: false

  override fun createComponent(): JComponent {
    val page = JPanel(BorderLayout())
    // The platform supplies a form. Keep its last controls reachable above the independently scrolling hosts.
    platform.createComponent()?.let { form ->
      val scroll = com.intellij.ui.components.JBScrollPane(form).apply {
        border = com.intellij.util.ui.JBUI.Borders.empty()
        isOpaque = false
        viewport.isOpaque = false
      }
      page.add(scroll, BorderLayout.CENTER)
    }
    org.jetbrains.jewel.foundation.enableNewSwingCompositing()
    val motion = motionCard()
    page.add(motion, BorderLayout.NORTH)
    val pictures = j3.ui.j3ComposePanel {
      val all by hosts.changes.collectAsState()
      val rows = remember(all) { hostRows(all.orEmpty()) }
      PictureHostsContent(rows) { row ->
        com.intellij.openapi.application.ApplicationManager.getApplication().executeOnPooledThread {
          hosts.forget(row.project, row.host)
        }
      }
    }
    // The Appearance page owns the rest of the window. A long list scrolls inside its own card, and gives way so that
    // the platform's form keeps the room of three rows to scroll in.
    val list = object : JPanel(BorderLayout()) {
      override fun getPreferredSize(): Dimension {
        val row = KitSwing.space(KitSwingType().sizes.row2)
        return Dimension(0, hostsHeight(page.height, motion.preferredSize.height, row))
      }
    }
    list.add(pictures, BorderLayout.CENTER)
    page.add(list, BorderLayout.SOUTH)
    com.intellij.openapi.application.ApplicationManager.getApplication().executeOnPooledThread { hosts.all() }
    return page
  }

  /** The Motion card as a Swing part as high as its content is drawn: the words may wrap in a narrow window. */
  private fun motionCard(): JComponent {
    var high = 0
    val holder = object : JPanel(BorderLayout()) {
      override fun getPreferredSize(): Dimension = Dimension(0, high)
    }
    holder.isOpaque = false
    // A first guess, until the content is measured: a panel of no height would never draw it.
    high = KitSwing.space(KitSwingType().sizes.row2 * 2)
    val asked = androidx.compose.runtime.mutableIntStateOf(0)
    val panel = j3.ui.j3ComposePanel {
      val settings = J3SettingsService.getInstance()
      val values by settings.values.collectAsState()
      val scale = androidx.compose.ui.platform.LocalDensity.current.density
      Box(Modifier.fillMaxWidth().wrapContentHeight(Alignment.Top, unbounded = true).onSizeChanged { size ->
        val drawn = kotlin.math.ceil(size.height / scale).toInt()
        if (drawn > 0 && drawn != high) {
          high = drawn
          holder.revalidate()
        }
      }.padding(bottom = S.s4)) {
        MotionContent(values.motion, asked.intValue) { choice -> settings.change { it.copy(motion = choice) } }
      }
    }
    holder.add(panel, BorderLayout.CENTER)
    askMotion = {
      asked.intValue++
      panel.requestFocusInWindow()
    }
    return holder
  }

  override fun isModified(): Boolean = platform.isModified
  override fun apply() = platform.apply()
  override fun reset() = platform.reset()
  override fun disposeUIResources() {
    askMotion = null
    platform.disposeUIResources()
  }
}

/**
 * How high the list of hosts is on a page of [page], under a Motion card of [motion]: five rows of [row], two fifths of the
 * page at most, and less where the form between them would keep under three rows. A page not laid out yet has height 0.
 */
internal fun hostsHeight(page: Int, motion: Int, row: Int): Int =
  if (page <= 0) row * 5 else minOf(row * 5, page * 2 / 5, page - motion - row * 3).coerceAtLeast(row)

/**
 * The Motion card (board #74 M5): its words, and System, On and Off as one control. A choice takes effect at once. The
 * control takes the keyboard each time [asked] goes up.
 */
@Composable
internal fun MotionContent(setting: MotionSetting, asked: Int = 0, choose: (MotionSetting) -> Unit) {
  val focus = remember { FocusRequester() }
  LaunchedEffect(asked) { if (asked > 0) focus.requestFocus() }
  SettingsCard {
    SettingsRow(MOTION_SETTING, settingsPageWord("motion.note")) {
      Segmented(
        listOf(settingsPageWord("motion.system"), settingsPageWord("motion.on"), settingsPageWord("motion.off")), setting.ordinal,
        { choose(MotionSetting.entries[it]) }, Modifier.focusRequester(focus).semantics { contentDescription = MOTION_SETTING },
      )
    }
  }
}

@Composable
internal fun PictureHostsContent(rows: List<HostRow>, remove: (HostRow) -> Unit) {
  Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
    SettingsCard {
      BasicText(settingsPageWord("pictures.title"), style = Kit.type.bodyStrong.copy(color = Kit.colors.ink))
      BasicText(
        if (rows.isEmpty()) NO_HOSTS else HOSTS_HINT, Modifier.padding(top = S.s1),
        style = Kit.type.secondary.copy(color = Kit.colors.inkMuted),
      )
      for (row in rows) key(row.project, row.host) {
        Box(Modifier.fillMaxWidth().padding(vertical = S.s2).height(KitSpace.stroke).background(Kit.colors.border))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
          val ink = Kit.colors.inkMuted
          Canvas(Modifier.size(S.s4)) { pictureGlyph(ink) }
          Column(Modifier.weight(1f)) {
            BasicText(row.host, style = Kit.type.body.copy(color = Kit.colors.ink))
            BasicText(row.projectName, style = Kit.type.secondary.copy(color = ink))
          }
          KitButton(
            settingsPageWord("page.remove"), { remove(row) },
            said = settingsPageWord("pictures.remove", row.host, row.projectName),
          )
        }
      }
    }
  }
}
