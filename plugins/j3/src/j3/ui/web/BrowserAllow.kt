package j3.ui.web

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.application.ex.ApplicationManagerEx
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import j3.ui.chat.AgentQuestionDialog
import j3.ui.chat.QuestionRow
import j3.ui.chat.QuestionView
import j3.ui.kit.Kit
import j3.ui.kit.KitButton
import j3.ui.kit.SettingsCard
import j3.ui.kit.SettingsRow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What stands between the user and j3's browser on this Linux (board `BrowserOnLinux`). */
internal enum class BrowserAllow {
  /** Nothing does, or the engine is not there at all. */
  NOTHING,
  ASK,
  /** The question for the password is open. */
  ASKING,
  FAILED,
  /** Allowed; it counts from the next start of j3. */
  RESTART,
  /** This Linux allows it to no program. */
  NEVER;

  /** Whether the user may ask for the browser, and gets a question instead. */
  val offers: Boolean get() = this == ASK || this == ASKING || this == FAILED || this == RESTART
}

internal fun browserAllowOf(engine: Boolean, sandbox: LinuxSandbox): BrowserAllow = when {
  !engine || sandbox == LinuxSandbox.WORKS -> BrowserAllow.NOTHING
  sandbox == LinuxSandbox.NEEDS_PROFILE -> BrowserAllow.ASK
  else -> BrowserAllow.NEVER
}

/** What is so after the user answered: a closed question for the password changes nothing. */
internal fun afterRule(result: RuleResult): BrowserAllow = when (result) {
  RuleResult.ADDED -> BrowserAllow.RESTART
  RuleResult.CANCELLED -> BrowserAllow.ASK
  RuleResult.FAILED -> BrowserAllow.FAILED
}

@Service(Service.Level.APP)
internal class BrowserPermission(private val scope: CoroutineScope) {
  private val now = MutableStateFlow(browserAllowOf(browserEngineThere(), sandboxHere))
  val state: StateFlow<BrowserAllow> = now.asStateFlow()

  /** Asks whether j3 may open pages, and then for the restart. On the UI thread. */
  fun ask(project: Project?) {
    when (now.value) {
      BrowserAllow.ASK, BrowserAllow.FAILED -> if (AllowBrowserDialog(project).showAndGet()) allow(project)
      BrowserAllow.RESTART -> restart(project)
      BrowserAllow.NOTHING, BrowserAllow.ASKING, BrowserAllow.NEVER -> Unit
    }
  }

  private fun allow(project: Project?) {
    now.value = BrowserAllow.ASKING
    // The settings may be open: the question for the restart comes over them.
    val modality = ModalityState.current().asContextElement()
    scope.launch {
      var next = BrowserAllow.FAILED
      try {
        next = afterRule(allowBrowserPages())
      }
      finally {
        now.value = next
      }
      withContext(Dispatchers.EDT + modality) {
        when (next) {
          BrowserAllow.RESTART -> restart(project)
          BrowserAllow.FAILED -> if (project?.isDisposed != true) com.intellij.openapi.ui.Messages.showErrorDialog(project, browserWord("allow.failed"), browserWord("allow.off"))
          else -> Unit
        }
      }
    }
  }

  /** The question for the restart is on its way or open. On the UI thread. */
  private var restartAsked = false

  /** On the UI thread. */
  fun restart(project: Project?) {
    if (restartAsked) return
    restartAsked = true
    val live = project?.takeIf { !it.isDisposed }
    scope.launch(Dispatchers.EDT + ModalityState.current().asContextElement()) {
      try {
        val working = withContext(Dispatchers.IO) { j3.update.workingThreads() }
        if (!RestartForBrowserDialog(live?.takeIf { !it.isDisposed }, working).showAndGet()) return@launch
        // What was changed in open settings is stored first; when it cannot be, the settings say why and j3 goes on.
        if (j3.settings.J3SettingsDialog.storeOpen()) ApplicationManagerEx.getApplicationEx().restart(true)
      }
      finally {
        restartAsked = false
      }
    }
  }

  companion object {
    fun get(): BrowserPermission = service()
  }
}

/** [BrowserAllow] now; NOTHING where no app runs, as in a test. */
internal fun browserAllow(): BrowserAllow =
  if (com.intellij.openapi.application.ApplicationManager.getApplication() == null || sandboxCanWork()) BrowserAllow.NOTHING else BrowserPermission.get().state.value

/** The words of the restart row about [working] threads; null with none. */
internal fun restartWorking(working: Int): String? = when {
  working <= 0 -> null
  working == 1 -> browserWord("allow.working.one")
  else -> browserWord("allow.working.more", working)
}

private class AllowBrowserDialog(project: Project?) : AgentQuestionDialog(project, browserWord("allow.window"), false, true) {
  init { init() }

  @Composable
  override fun Question(maxHeight: Int) = AllowBrowserView(maxHeight, ::doCancelAction) { close(OK_EXIT_CODE) }
}

private class RestartForBrowserDialog(project: Project?, private val working: Int) : AgentQuestionDialog(project, browserWord("allow.window"), false, true) {
  init { init() }

  @Composable
  override fun Question(maxHeight: Int) = RestartForBrowserView(working, maxHeight, ::doCancelAction) { close(OK_EXIT_CODE) }
}

/** Board `BrowserOnLinux`, U1. */
@Composable
internal fun AllowBrowserView(maxHeight: Int = Int.MAX_VALUE, onCancel: () -> Unit, onAllow: () -> Unit) =
  QuestionView(browserWord("allow.title"), browserWord("allow.notNow"), browserWord("allow.allow"), maxHeight = maxHeight, onCancel = onCancel, onGo = onAllow) {
    QuestionRow(browserWord("allow.why"), false) { Words(browserWord("allow.why.text")) }
    QuestionRow(browserWord("allow.what"), false) {
      Column {
        Words(browserWord("allow.what.text"))
        BasicText(RULE_FILE, style = Kit.type.code.copy(color = Kit.colors.ink))
      }
    }
    QuestionRow(browserWord("allow.then"), false) { Words(browserWord("allow.then.text")) }
  }

/** Board `BrowserOnLinux`, U2. */
@Composable
internal fun RestartForBrowserView(working: Int, maxHeight: Int = Int.MAX_VALUE, onCancel: () -> Unit, onRestart: () -> Unit) =
  QuestionView(browserWord("allow.restart.title"), browserWord("allow.later"), browserWord("allow.restart"), maxHeight = maxHeight, onCancel = onCancel, onGo = onRestart) {
    QuestionRow(browserWord("allow.done"), false) { Words(browserWord("allow.done.text")) }
    restartWorking(working)?.let { QuestionRow(browserWord("allow.working"), false) { Words(it) } }
  }

@Composable
private fun Words(text: String) = BasicText(text, style = Kit.type.body.copy(color = Kit.colors.ink))

/** The card of Settings › Browser while the browser does not work here (board `BrowserOnLinux`, U3). */
@Composable
internal fun BrowserAllowCard(state: BrowserAllow, onAsk: () -> Unit) {
  if (state == BrowserAllow.NOTHING) return
  val (title, note, button) = when (state) {
    BrowserAllow.RESTART -> Triple("allow.ready", "allow.ready.text", "allow.restart")
    BrowserAllow.FAILED -> Triple("allow.off", "allow.failed", "allow.again")
    BrowserAllow.NEVER -> Triple("allow.off", "allow.never", null)
    else -> Triple("allow.off", "allow.off.text", "allow.allow")
  }
  SettingsCard {
    SettingsRow(browserWord(title), browserWord(note)) {
      if (button != null) KitButton(browserWord(button), onAsk, enabled = state != BrowserAllow.ASKING)
    }
  }
}
