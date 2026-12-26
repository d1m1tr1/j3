package j3.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.intellij.openapi.options.SearchableConfigurable
import com.intellij.openapi.util.SystemInfoRt
import j3.ui.kit.Kit
import j3.ui.kit.KitSpace.dp as S
import j3.ui.kit.Segmented
import j3.ui.kit.SettingsCard
import javax.swing.JComponent

const val LINK_OPEN_SETTING: String = "Open links of a thread in"

fun linkOpenNote(mac: Boolean = SystemInfoRt.isMac): String =
  if (mac) "Click with ⌘ or the middle button opens the other one."
  else "Click with Ctrl or the middle button opens the other one."

/** Settings › Browser (#129, board LinksAndSize L1): hidden when j3's browser is not available. */
internal class J3BrowserConfigurable(private val project: com.intellij.openapi.project.Project? = null) : SearchableConfigurable {
  override fun getId(): String = SettingsPage.BROWSER.id

  override fun getDisplayName(): String = SettingsPage.BROWSER.title

  override fun createComponent(): JComponent {
    org.jetbrains.jewel.foundation.enableNewSwingCompositing()
    if (!j3.ui.web.sandboxCanWork()) {
      val permission = j3.ui.web.BrowserPermission.get()
      return j3.ui.j3ComposePanel {
        val state by permission.state.collectAsState()
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) { j3.ui.web.BrowserAllowCard(state) { permission.ask(project) } }
      }
    }
    return j3.ui.j3ComposePanel {
      val values by J3SettingsService.getInstance().values.collectAsState()
      BrowserPageContent(values.linkOpen, onPick = { next ->
        J3SettingsService.getInstance().change { it.copy(linkOpen = next) }
      })
    }
  }

  override fun isModified(): Boolean = false

  override fun apply() {}
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BrowserPageContent(selected: LinkOpen, onPick: (LinkOpen) -> Unit, mac: Boolean = SystemInfoRt.isMac) {
  Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
    SettingsCard {
      FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(S.s2),
        itemVerticalAlignment = Alignment.CenterVertically,
      ) {
        Column(Modifier.padding(end = S.s3), verticalArrangement = Arrangement.spacedBy(S.s0_5)) {
          BasicText(LINK_OPEN_SETTING, style = Kit.type.bodyStrong.copy(color = Kit.colors.ink))
          BasicText(linkOpenNote(mac), style = Kit.type.secondary.copy(color = Kit.colors.inkMuted))
        }
        val choices = LinkOpen.entries
        Segmented(
          choices.map { it.label },
          choices.indexOf(selected).coerceAtLeast(0),
          onChoose = { index -> choices.getOrNull(index)?.let(onPick) },
        )
      }
    }
  }
}
