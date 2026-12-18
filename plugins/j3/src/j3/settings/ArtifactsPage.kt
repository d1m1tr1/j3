package j3.settings

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.intellij.openapi.options.SearchableConfigurable
import j3.ui.chat.IconBox
import j3.ui.chat.crossGlyph
import j3.ui.kit.Kit
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSpace.dp as S
import j3.ui.kit.SettingsCard
import j3.ui.kit.SettingsDivider
import javax.swing.JComponent

const val PAGES_FROM = "Pages from"
const val ADD_HOST = "Add host…"
const val ARTIFACTS_PAGE_NOTE = "Only https links of these hosts, whose path is /artifact/…, are listed as pages. j3 never opens or fetches them by itself. × removes a host at once; pages already listed from it leave the list."

/**
 * Settings › Artifacts (board `ArtifactsMore`, 4): the hosts whose links are listed as pages, each as a chip, and
 * `Add host…`. Written at once; nothing waits for Apply.
 */
internal class J3ArtifactsConfigurable : SearchableConfigurable {
  override fun getId(): String = SettingsPage.ARTIFACTS.id

  override fun getDisplayName(): String = SettingsPage.ARTIFACTS.title

  override fun createComponent(): JComponent {
    org.jetbrains.jewel.foundation.enableNewSwingCompositing()
    return j3.ui.j3ComposePanel {
      val values by J3SettingsService.getInstance().values.collectAsState()
      ArtifactsPageContent(values.artifactHosts, addHost = { askHost() }, removeHost = { host ->
        J3SettingsService.getInstance().change { it.copy(artifactHosts = j3.artifacts.withoutHost(it.artifactHosts, host)) }
      })
    }
  }

  /** Asks for a host; a plain host name is added, anything else is not. */
  private fun askHost() {
    val asked = com.intellij.openapi.ui.Messages.showInputDialog(
      "A host whose https links at /artifact/… are listed as pages, such as claude.ai", "Add Host", null, "",
      object : com.intellij.openapi.ui.InputValidator {
        override fun checkInput(inputString: String?): Boolean = inputString != null && j3.artifacts.pageHost(inputString.trim().lowercase())
        override fun canClose(inputString: String?): Boolean = checkInput(inputString)
      },
    ) ?: return
    J3SettingsService.getInstance().change { it.copy(artifactHosts = j3.artifacts.withHost(it.artifactHosts, asked)) }
  }

  override fun isModified(): Boolean = false

  override fun apply() {}
}

/** The page as the board draws it: one frame with its head, `Pages from`, the hosts as chips with `Add host…`, and the note. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ArtifactsPageContent(hosts: List<String>, addHost: () -> Unit, removeHost: (String) -> Unit = {}) {
  Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
    SettingsCard {
      FlowRow(
        Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(S.s2), itemVerticalAlignment = Alignment.CenterVertically,
      ) {
        BasicText(PAGES_FROM, Modifier.padding(end = S.s2), style = Kit.type.bodyStrong.copy(color = Kit.colors.ink))
        PageButton(ADD_HOST, press = addHost)
      }
      if (hosts.isNotEmpty()) {
        SettingsDivider()
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(S.s2), verticalArrangement = Arrangement.spacedBy(S.s2),
          itemVerticalAlignment = Alignment.CenterVertically,
        ) {
          for (host in hosts) key(host) {
            Row(
              Modifier.border(KitSpace.stroke, Kit.colors.borderStrong, RoundedCornerShape(KitRadius.dp.control)).padding(start = S.s2),
              horizontalArrangement = Arrangement.spacedBy(S.s1), verticalAlignment = Alignment.CenterVertically,
            ) {
              BasicText(host, Modifier.weight(1f, fill = false), style = Kit.type.body.copy(color = Kit.colors.ink))
              IconBox(j3.artifacts.removeHostTip(host), onClick = { removeHost(host) }) { crossGlyph(it) }
            }
          }
        }
      }
      SettingsDivider()
      BasicText(ARTIFACTS_PAGE_NOTE, style = Kit.type.secondary.copy(color = Kit.colors.inkMuted))
    }
  }
}
