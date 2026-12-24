package j3.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import j3.ui.kit.KitMode
import j3.ui.kit.LocalKit
import j3.ui.kit.awaitSwingTimers
import j3.ui.kit.capturePanel
import j3.ui.kit.kitValues
import j3.ui.kit.testTheme
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isToggleable
import j3.permissions.PermissionMode
import j3.settings.BoardChoices
import j3.settings.BoardMenu
import j3.settings.BoardRows
import j3.talk.BoardAsk
import j3.talk.GitHubBoardOption
import j3.talk.IssueAct
import j3.talk.IssueCardAction
import j3.talk.IssueChangeRecord
import j3.talk.IssueChangeStatus
import j3.talk.ProjectBoardChoice
import j3.talk.doneWords
import j3.talk.issueWord

/** The cards F5 and F6 of board FluentTools, their lines and the rows in Settings, drawn and pressed (#92). */
@OptIn(ExperimentalTestApi::class)
class IssueCardsUiTest {
  companion object {
    @JvmStatic
    @BeforeAll
    fun startSkia() {
      ImageBitmap(1, 1)
    }
  }

  @AfterEach
  fun settle() {
    awaitSwingTimers()
  }

  private fun ComposeUiTest.shows(mode: KitMode = KitMode.Light, width: Int = 640, height: Int = 420, content: @androidx.compose.runtime.Composable () -> Unit) {
    val kit = kitValues(mode, base = 13)
    setContent {
      JewelTheme(testTheme(kit), swingCompatMode = false) {
        CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f)) {
          Column(Modifier.size(width.dp, height.dp).background(kit.colors.surfaceIsland).testTag("card").padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
        }
      }
    }
  }

  private val create = IssueChangeRecord(
    "c", "r", IssueAct.CREATE, "acme/shop", "9", "a", isPublic = true, title = "Totals are rounded per line", labels = listOf("bug"), labelsPresent = true, asked = true, boardTitle = "Shop roadmap", boardOwner = "acme",
    bodyShown = "An order with three lines can be one cent off.\n\nSteps: add three goods at 0.335 and look at the total.\nExpected: 1.01. Seen: 1.02.",
  )
  private val comment = create.copy(id = "m", act = IssueAct.COMMENT, number = 92, title = null, labels = emptyList(), labelsPresent = false, issueTitle = "Checkout is slow", bodyShown = "@mara the slow part is the tax lookup.\nFixed in 4f2c1aa.")
  private val edit = comment.copy(id = "e", act = IssueAct.EDIT, oldBody = "The checkout takes 4 s.\nWe do not know why.", bodyShown = "The checkout takes 4 s.\nThe tax lookup takes 3 s.\nKeep the rates for a day.")
  private val move = comment.copy(id = "v", act = IssueAct.MOVE, bodyShown = null, fromColumn = "In progress", toColumn = "Ready for test")
  private val boards = listOf(GitHubBoardOption("B1", "Shop roadmap", "acme", 48, true, listOf("Ready")), GitHubBoardOption("B2", "Everything", "acme", 210, false, listOf("Ready")), GitHubBoardOption("B3", "Ideas", "mine", 12, false, emptyList()))

  @androidx.compose.runtime.Composable
  private fun Panel(issue: IssueChangeRecord?, ask: BoardPickerCardState? = null, blocked: Boolean = false, press: suspend (String, IssueCardAction) -> Unit = { _, _ -> }, pick: suspend (GitHubBoardOption?) -> Unit = {}) =
    IssuePanel(issue, ask, "claude", "Claude Code", PermissionMode.SUPERVISED, true, blocked, 280.dp, press, pick, {}, {})

  @Test
  fun `a press sends once and says that it cannot be stopped, and no key does it from elsewhere`() = runComposeUiTest {
    val on = kotlinx.coroutines.CompletableDeferred<Unit>()
    val sent = ArrayList<Pair<String, IssueCardAction>>()
    shows { Panel(create, press = { id, action -> sent += id to action; on.await() }) }
    // It takes no focus, so that Enter in the message box is not for it.
    onNode(SemanticsMatcher.expectValue(SemanticsProperties.Focused, true)).assertDoesNotExist()
    onNodeWithTag("card").performKeyInput { pressKey(Key.Enter); withKeyDown(Key.MetaLeft) { pressKey(Key.Enter) } }
    runOnIdle { assertTrue(sent.isEmpty()) }
    onNode(isToggleable()).performClick()
    repeat(3) { onNodeWithText("Post").let { post -> if (runCatching { post.assertExists() }.isSuccess) post.performClick() } }
    waitForIdle()
    assertEquals(listOf("c" to IssueCardAction.DONT_ASK_AGAIN), sent)
    onNodeWithText("It cannot be stopped now.").assertExists()
    onNodeWithText("Posting…").assertIsNotEnabled()
    onNodeWithText("Cancel").assertDoesNotExist()
    on.complete(Unit)
    waitForIdle()
  }

  @Test
  fun `Cancel sends no permission, a request for approval stands before it, and what was ticked stays`() = runComposeUiTest {
    val sent = ArrayList<IssueCardAction>()
    var blocked by mutableStateOf(false)
    shows { Panel(comment, blocked = blocked, press = { _, action -> sent += action }) }
    onNode(isToggleable()).performClick()
    runOnIdle { blocked = true }
    onNodeWithText("Post").assertDoesNotExist()
    runOnIdle { blocked = false }
    waitForIdle()
    assertEquals(androidx.compose.ui.state.ToggleableState.On, onNode(isToggleable()).fetchSemanticsNode().config[SemanticsProperties.ToggleableState])
    onNodeWithText("Cancel").performClick()
    waitForIdle()
    assertEquals(listOf(IssueCardAction.CANCEL), sent)
  }

  @Test
  fun `a board is picked by a press, and one without the field Status cannot be`() = runComposeUiTest {
    val picked = ArrayList<GitHubBoardOption?>()
    shows { Panel(null, BoardPickerCardState("shop", "acme/shop", BoardAsk(boards)), pick = { picked += it }) }
    fun row(said: String) = onNode(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf(said)))
    row("Ideas, mine · 12 cards · no field Status").performClick()
    waitForIdle()
    assertTrue(picked.isEmpty())
    row("Shop roadmap, acme · 48 cards · linked to acme/shop").requestFocus()
    row("Shop roadmap, acme · 48 cards · linked to acme/shop").performKeyInput { pressKey(Key.Enter) }
    waitForIdle()
    row("No board for this project").performClick()
    waitForIdle()
    assertEquals(listOf(boards[0], null), picked)
  }

  @Test
  fun `Try again on the line tries that change again`() = runComposeUiTest {
    val sent = ArrayList<Pair<String, IssueCardAction>>()
    shows { IssueEndLine(IssueEndState(comment.copy(status = IssueChangeStatus.FAILED_NOT_SENT, resultLine = issueWord("end.offline")), again = true)) { id, action -> sent += id to action } }
    onNode(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Try again"))).performClick()
    waitForIdle()
    assertEquals(listOf("m" to IssueCardAction.TRY_AGAIN), sent)
  }

  @Test
  fun `the pictures of F5 and F6`() {
    for (mode in listOf(KitMode.Light, KitMode.Dark)) for (width in listOf(640, 320)) {
      val theme = mode.name.lowercase()
      fun picture(name: String, height: Int, content: @androidx.compose.runtime.Composable () -> Unit) = runComposeUiTest {
        shows(mode, width, height, content)
        capturePanel("card", "$name-$width-$theme", width, height, "settings")
      }
      picture("f5-create", 420) { Panel(create) }
      picture("f5-comment-edit", 660) {
        Panel(comment)
        Panel(edit)
      }
      picture("f5-move-posting", 440) {
        Panel(move)
        Panel(comment.copy(status = IssueChangeStatus.SENDING))
      }
      picture("f5-lines", 320) {
        fun end(status: IssueChangeStatus, words: String, again: Boolean = false, record: IssueChangeRecord = comment) = IssueEndState(record.copy(status = status, resultLine = words), again)
        for (line in listOf(
          end(IssueChangeStatus.SUCCEEDED, doneWords(IssueAct.CREATE, 214, create.title, null), record = create.copy(number = 214)), end(IssueChangeStatus.SUCCEEDED, doneWords(IssueAct.MOVE, 92, null, "Ready for test")),
          end(IssueChangeStatus.CANCELLED, issueWord("end.cancel")), end(IssueChangeStatus.FAILED_NOT_SENT, issueWord("end.offline"), again = true), end(IssueChangeStatus.FAILED_NOT_SENT, issueWord("end.changed", 92)),
          end(IssueChangeStatus.FAILED_NOT_SENT, issueWord("end.secret")), end(IssueChangeStatus.NOT_KNOWN, issueWord("unknown.comment")),
        )) IssueEndLine(line) { _, _ -> }
        NoBoardLine(issueWord("board.notMoved", "shop")) {}
      }
      picture("f6-boards", 480) {
        Panel(null, BoardPickerCardState("shop", "acme/shop", BoardAsk(boards)))
        Panel(null, BoardPickerCardState("shop", "acme/shop", BoardAsk(noRight = true)))
      }
      picture("f6-settings", 380) {
        fun row(name: String, choice: ProjectBoardChoice?) = ProjectBoardRowState("/p/$name", name, choice)
        val shop = row("shop", ProjectBoardChoice("B1", "Shop roadmap", "acme"))
        BoardRows(listOf(row("price-feed", null), row("website", ProjectBoardChoice(none = true)), shop), BoardChoices({ BoardAsk(boards) }, { _, _ -> }))
        BoardMenu(shop, BoardAsk(boards), {}, j3.ui.kit.MenuNav(focused = 0)) {}
      }
    }
  }

  @Test
  fun `at 320 in a low tab a long text leaves the box and the buttons in sight, and a press goes through the thread`() = j3.withTempHome { home ->
    j3.agents.agentTest { scope ->
      val store = j3.threads.ThreadStore()
      val agent = j3.agents.AgentDefinitions.replay
      val id = store.create(home.toString(), "replay", null, "Totals").id
      val model = ChatViewModel(id, store, j3.sessions.ThreadSession(id, store, agent, scope), "Claude Code", agent.modes, scope).loaded()
      store.setIssueChanges(id) { listOf(create.copy(bodyShown = List(60) { "Line $it of a long text that wraps in a narrow tab." }.joinToString("\n"))) }
      // GitHub is not asked: the press is taken back.
      model.desk = j3.talk.IssueDesk(store, { "acme/shop" }, { _, _ -> error("not asked") }, { null }, { _, _ -> }, { { text -> text } }, { 1L }, {})
      runComposeUiTest(effectContext = kotlinx.coroutines.test.StandardTestDispatcher()) {
        val kit = kitValues(KitMode.Light, base = 13)
        setContent {
          JewelTheme(testTheme(kit), swingCompatMode = false) {
            CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f)) {
              val state by model.state.collectAsState()
              Column(Modifier.size(320.dp, 560.dp).testTag("chat").background(kit.colors.surfaceIsland).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                androidx.compose.foundation.layout.Box(Modifier.weight(1f))
                IssuePanel(state.issue, state.boardAsk, "claude", "Claude Code", state.permissionMode, state.takesAnswers, false, issueRoom(536.dp), model::pressIssue, model::pickBoard, model::boardLater, model::lookForBoards)
                Composer(state, model, focusAsked = 0)
              }
            }
          }
        }
        waitUntil(timeoutMillis = 10_000) { model.state.value.issue != null }
        waitForIdle()
        capturePanel("chat", "f5-chat-320", 320, 560, "settings")
        val box = onAllNodes(hasSetTextAction()).fetchSemanticsNodes().last().boundsInRoot
        assertTrue(box.bottom <= 560f && box.height >= 16f, "$box")
        assertTrue(onNodeWithText("Post").getBoundsInRoot().bottom.value <= box.top)
        assertTrue(onNodeWithText("Create an issue on GitHub?").getBoundsInRoot().top.value >= 0f)
        onNodeWithText("Cancel").performClick()
        waitUntil(timeoutMillis = 10_000) { model.state.value.issue == null && store.get(id)!!.durableMessages.isNotEmpty() }
        assertEquals("Not posted. You pressed Cancel.", store.transcript(id).filterIsInstance<j3.threads.TranscriptItem.Notice>().single { it.issueEnd != null }.text)
      }
    }
  }

  @Test
  fun `after Cancel the other button does nothing`() = runComposeUiTest {
    val on = kotlinx.coroutines.CompletableDeferred<Unit>()
    val sent = ArrayList<IssueCardAction>()
    shows { Panel(comment, press = { _, action -> sent += action; on.await() }) }
    onNodeWithText("Cancel").performClick()
    waitForIdle()
    onNodeWithText("Post").assertIsNotEnabled()
    onNodeWithText("Post").performClick()
    waitForIdle()
    assertEquals(listOf(IssueCardAction.CANCEL), sent)
    on.complete(Unit)
    waitForIdle()
  }
}
