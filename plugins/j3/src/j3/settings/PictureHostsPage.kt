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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
    page.add(motionCard(), BorderLayout.NORTH)
    val pictures = j3.ui.j3ComposePanel {
      val all by hosts.changes.collectAsState()
      val rows = remember(all) { hostRows(all.orEmpty()) }
      PictureHostsContent(rows) { row ->
        com.intellij.openapi.application.ApplicationManager.getApplication().executeOnPooledThread {
          hosts.forget(row.project, row.host)
        }
      }
    }
    // The Appearance page owns the rest of the window. A long list scrolls inside its own card.
    val list = object : JPanel(BorderLayout()) {
      override fun getPreferredSize(): Dimension {
        val limit = KitSwing.space(KitSwingType().sizes.row2 * 5)
        return Dimension(0, if (page.height > 0) minOf(limit, page.height * 2 / 5) else limit)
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
    holder.add(j3.ui.j3ComposePanel {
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
        MotionContent(values.motion) { choice -> settings.change { it.copy(motion = choice) } }
      }
    }, BorderLayout.CENTER)
    return holder
  }

  override fun isModified(): Boolean = platform.isModified
  override fun apply() = platform.apply()
  override fun reset() = platform.reset()
  override fun disposeUIResources() = platform.disposeUIResources()
}

/** The Motion card (board #74 M5): its words, and System, On and Off as one control. A choice takes effect at once. */
@Composable
internal fun MotionContent(setting: MotionSetting, choose: (MotionSetting) -> Unit) {
  SettingsCard {
    SettingsRow(MOTION_SETTING, settingsPageWord("motion.note")) {
      Segmented(
        listOf(settingsPageWord("motion.system"), settingsPageWord("motion.on"), settingsPageWord("motion.off")), setting.ordinal,
        { choose(MotionSetting.entries[it]) }, Modifier.semantics { contentDescription = MOTION_SETTING },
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
