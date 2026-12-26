package j3.ui.web

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import j3.ui.kit.KitSpace
import com.intellij.ide.BrowserUtil
import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import j3.ui.chat.LineIcon
import j3.ui.kit.ButtonKind
import j3.ui.kit.IconButton
import j3.ui.kit.Kit
import j3.ui.kit.KitButton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

internal val LocalPreview = compositionLocalOf<PreviewTarget?> { null }

internal class PreviewTarget(val project: Project, val threadId: String, private val scope: CoroutineScope) {
  fun agentName(): String {
    val agentId = runCatching { j3.sessions.ThreadSessions.getInstance().store.get(threadId)?.agentId }.getOrNull()
    return agentId?.let { j3.agents.AgentDefinitions.byId(it)?.name } ?: "the agent"
  }

  fun link(
    url: String,
    button: LinkButton = LinkButton.PRIMARY,
    modifier: Boolean = false,
    tooltipSawLocal: Boolean? = null,
  ) {
    val address = browserUrl(url) ?: return
    scope.launch(Dispatchers.EDT) {
      val enabled = browserEnabled()
      val fresh = if (enabled) resolveLocalPreviewFresh(address) else LocalLookupState.REMOTE
      if (project.isDisposed) return@launch
      val setting = j3.settings.J3SettingsService.getInstance().values.value.linkOpen
      when (decideLinkAfterFreshCheck(address, tooltipSawLocal, fresh, button, modifier, setting, enabled)) {
        LinkTarget.J3_PREVIEW -> openLocalPreview(project, threadId, address)
        LinkTarget.J3_USER -> openUserLink(project, threadId, address)
        LinkTarget.SYSTEM -> BrowserUtil.browse(address)
        LinkTarget.NOTHING -> Unit
      }
    }
  }

  fun openMenu(url: String, setting: j3.settings.LinkOpen, anchor: MenuAnchor? = captureMenuAnchor()) {
    val address = browserUrl(url) ?: return
    scope.launch(Dispatchers.EDT) {
      val enabled = browserEnabled()
      val fresh = if (enabled) resolveLocalPreviewFresh(address) else LocalLookupState.REMOTE
      val local = enabled && fresh == LocalLookupState.LOCAL
      if (project.isDisposed) return@launch
      val entries = linkMenuEntries(local, setting, enabled, agentName = agentName(), asks = browserAllow().offers)
      showThreadLinkMenu(entries, anchor) { act ->
        when (act) {
          LinkMenuAct.SYSTEM -> openInSystem(address)
          LinkMenuAct.J3 -> if (!browserEnabled()) BrowserPermission.get().ask(project) else if (local) openPreviewFreshOrSafe(address) else openUserLink(project, threadId, address)
          LinkMenuAct.COPY -> copyAddress(address)
        }
      }
    }
  }

  private fun openPreviewFreshOrSafe(address: String) {
    scope.launch(Dispatchers.EDT) {
      val enabled = browserEnabled()
      val fresh = if (enabled) resolveLocalPreviewFresh(address) else LocalLookupState.REMOTE
      if (project.isDisposed) return@launch
      if (enabled && fresh == LocalLookupState.LOCAL) openLocalPreview(project, threadId, address)
      else BrowserUtil.browse(address)
    }
  }

  fun openInJ3(url: String) {
    val address = browserUrl(url) ?: return
    scope.launch(Dispatchers.EDT) {
      val enabled = browserEnabled()
      val fresh = if (enabled) resolveLocalPreviewFresh(address) else LocalLookupState.REMOTE
      if (project.isDisposed) return@launch
      if (!enabled) BrowserUtil.browse(address)
      else if (fresh == LocalLookupState.LOCAL) openLocalPreview(project, threadId, address)
      else openUserLink(project, threadId, address)
    }
  }

  fun openInSystem(url: String) {
    val address = browserUrl(url) ?: return
    BrowserUtil.browse(address)
  }

  fun copyAddress(url: String) {
    val address = browserUrl(url) ?: url
    j3.ui.chat.copyToClipboard(address)
  }

  fun open(server: FoundServer) {
    if (server.threadId != threadId) return
    val servers = PreviewServers.get()
    val current = servers.found.value
    if (current.stale || server !in current.servers) return
    openLocalPreview(project, threadId, server.address)
    servers.hide(threadId, server.address)
  }
}

@Composable
internal fun PreviewOffer() {
  val target = LocalPreview.current ?: return
  val servers = PreviewServers.get()
  val scan by servers.found.collectAsState()
  if (scan.stale) return
  val dismissed by servers.dismissed.collectAsState()
  val hidden = dismissed.filter { it.first == target.threadId }.mapTo(HashSet()) { it.second }
  val server = offerFor(scan.servers, target.threadId, hidden) ?: return
  val colors = Kit.colors
  Row(
    Modifier.fillMaxWidth().background(colors.surfaceSunken).padding(horizontal = KitSpace.dp.s3, vertical = KitSpace.dp.s1),
    horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s2), verticalAlignment = Alignment.CenterVertically,
  ) {
    LineIcon(listOf("M2 2H14V7H2ZM2 9H14V14H2ZM4 4.5H5M4 11.5H5"), colors.success)
    val code = Kit.type.code.fontFamily
    val lead = "A server of this thread answers at "
    BasicText(
      buildAnnotatedString {
        append(lead)
        withStyle(SpanStyle(fontFamily = code)) { append(server.address) }
      },
      modifier = Modifier.weight(1f).clearAndSetSemantics { contentDescription = lead + server.short },
      style = Kit.type.body.copy(color = colors.ink),
    )
    KitButton("Open preview", { target.open(server) }, kind = ButtonKind.Primary)
    IconButton(listOf("M4 4L12 12M12 4L4 12"), "Dismiss preview", { servers.hide(target.threadId, server.address) })
  }
}
