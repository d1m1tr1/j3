package j3.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.intellij.openapi.options.SearchableConfigurable
import j3.ui.J3Palette
import j3.ui.shadeColor
import org.jetbrains.jewel.ui.component.Text
import javax.swing.JComponent

const val PAGES_FROM = "Pages from"
const val ADD_HOST = "Add host…"
const val ARTIFACTS_PAGE_NOTE = "Only https links of these hosts, whose path is /artifact/…, are listed as pages. j3 never opens or fetches them by itself."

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
      ArtifactsPageContent(values.artifactHosts, addHost = { askHost() })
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
internal fun ArtifactsPageContent(hosts: List<String>, addHost: () -> Unit) {
  val line = shadeColor(J3Palette.line)
  val dim = shadeColor(J3Palette.dim)
  val text = shadeColor(J3Palette.text)
  val frame = RoundedCornerShape(8.dp)
  Column(Modifier.fillMaxWidth().clip(frame).border(1.dp, line, frame)) {
    Text(SettingsPage.ARTIFACTS.title, color = text, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
    Box(Modifier.fillMaxWidth().height(1.dp).background(line))
    Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Text(PAGES_FROM, color = text)
      FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        val chip = RoundedCornerShape(8.dp)
        for (host in hosts) Text(host, color = text, fontSize = 11.sp, modifier = Modifier.border(1.dp, shadeColor(j3.ui.J3Palette.soft), chip).padding(horizontal = 6.dp))
        PageButton(ADD_HOST, press = addHost)
      }
      Text(ARTIFACTS_PAGE_NOTE, color = dim, fontSize = 12.sp)
    }
  }
}
