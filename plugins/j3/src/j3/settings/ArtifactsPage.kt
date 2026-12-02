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
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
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
        // Keyed by host: a chip that moves into a removed one's place is not taken for it.
        for (host in hosts) androidx.compose.runtime.key(host) { Row(
          Modifier.border(1.dp, shadeColor(j3.ui.J3Palette.soft), chip).padding(start = 8.dp, end = 4.dp),
          horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(host, color = text, fontSize = 12.sp)
          RemoveHost(host, dim) { removeHost(host) }
        } }
        PageButton(ADD_HOST, press = addHost)
      }
      Text(ARTIFACTS_PAGE_NOTE, color = dim, fontSize = 12.sp)
    }
  }
}

/** The × of a host chip: its tooltip says what it removes; a click, Enter or Space removes the host at once. One focus stop. */
@Composable
private fun RemoveHost(host: String, dim: androidx.compose.ui.graphics.Color, remove: () -> Unit) {
  val tip = j3.artifacts.removeHostTip(host)
  val keys = androidx.compose.runtime.remember { j3.ui.chat.CopyKeys() }
  val current by androidx.compose.runtime.rememberUpdatedState(remove)
  org.jetbrains.jewel.ui.component.Tooltip(tooltip = { Text(tip) }) {
    Text(
      "×", color = dim, fontSize = 12.sp, lineHeight = 14.sp,
      modifier = Modifier
        .pointerHoverIcon(androidx.compose.ui.input.pointer.PointerIcon.Hand)
        .semantics(mergeDescendants = true) {
          role = androidx.compose.ui.semantics.Role.Button
          contentDescription = tip
        }
        // One focus stop and one key handler: Enter or Space removes once per press, however long it is held.
        .onKeyEvent { event ->
          val key = j3.ui.chat.copyKeyName(event.key)
          if (keys.key(event.type == KeyEventType.KeyDown, key)) current()
          key != null
        }
        .onFocusChanged { if (!it.isFocused) keys.letGo() }
        .focusable()
        .pointerInput(Unit) { detectTapGestures(onTap = { current() }) }
        .padding(horizontal = 2.dp),
    )
  }
}
