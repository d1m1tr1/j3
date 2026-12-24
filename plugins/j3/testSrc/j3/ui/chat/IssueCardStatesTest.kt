package j3.ui.chat

import j3.permissions.PermissionMode
import j3.talk.BoardAsk
import j3.talk.GitHubBoardOption
import j3.talk.IssueAct
import j3.talk.IssueChangeRecord
import j3.talk.IssueChangeStatus
import j3.talk.ProjectBoardChoice
import j3.talk.issueWord
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class IssueCardStatesTest {
  private val rec = IssueChangeRecord(
    id = "c1", requestId = "r1", act = IssueAct.COMMENT, repo = "acme/shop", repoId = "r", accountHash = "a", isPublic = true, number = 92, bodyShown = "cc @mara please look",
    issueTitle = "Checkout is slow", boardTitle = "Shop roadmap", duplicateWarning = true,
  )

  @Test
  fun issueChangeCardStateMatchesBoardWords() {
    val state = IssueChangeCardState(rec, PermissionMode.AUTO)
    assertEquals("Comment on #92?", state.heading)
    assertEquals("public, everyone can read it", state.visibility)
    assertEquals("#92 Checkout is slow", state.issueLine)
    assertEquals(listOf("@mara gets a message from GitHub."), state.mentionNotes)
    assertEquals("Auto · j3 asks, because others can see it", state.modeLine)
    assertEquals("For acme/shop and the board Shop roadmap only. Details › Thread takes it back.", state.scopeLine)
    assertEquals("For acme/shop only. Details › Thread takes it back.", state.copy(record = rec.copy(boardTitle = null)).scopeLine)
    assertEquals("Post", state.primaryLabel)
    assertEquals("The same text may be on #92 already.", state.duplicateLine)
    assertTrue(state.toggleDontAskAgain().dontAskAgain)
    assertTrue(state.markPosting().posting && IssueChangeCardState(rec.copy(status = IssueChangeStatus.SENDING), PermissionMode.AUTO).posting)
    // A new title is on the card; the old one is not said to be new.
    assertEquals("Checkout is fast", state.copy(record = rec.copy(act = IssueAct.EDIT, title = "Checkout is fast")).titleLine)
    assertNull(state.copy(record = rec.copy(act = IssueAct.EDIT, title = "Checkout is slow")).titleLine)
  }

  @Test
  fun `an edit shows what changes and a line around it`() {
    fun diff(old: String, new: String) = issueDiff(old, new).map { "${it.sign}${it.text}" }
    assertEquals(listOf(" c", "-d", "+D", " e"), diff("a\nb\nc\nd\ne\nf", "a\nb\nc\nD\ne\nf"))
    assertEquals(listOf(" a", "+b"), diff("a", "a\nb"))
    assertEquals(emptyList<String>(), diff("a\r\nb", "a\nb"))
  }

  @Test
  fun `the line of each end has its link`() {
    fun link(status: IssueChangeStatus, again: Boolean = false, change: (IssueChangeRecord) -> IssueChangeRecord = { it }) = IssueEndState(change(rec.copy(status = status, resultLine = "x")), again).link
    assertEquals(IssueLink.OPEN, link(IssueChangeStatus.SUCCEEDED))
    assertEquals(IssueLink.OPEN, link(IssueChangeStatus.NOT_KNOWN))
    assertNull(link(IssueChangeStatus.CANCELLED))
    assertNull(link(IssueChangeStatus.FAILED_NOT_SENT))
    assertEquals(IssueLink.AGAIN, link(IssueChangeStatus.FAILED_NOT_SENT, again = true))
    assertEquals(IssueLink.SIGN_IN, link(IssueChangeStatus.FAILED_NOT_SENT, again = true) { it.copy(signedOut = true) })
    assertEquals(IssueLink.OPEN, link(IssueChangeStatus.FAILED_NOT_SENT) { it.copy(resultLine = issueWord("end.changed", 92)) })
    // Only a page of GitHub is opened.
    assertNull(link(IssueChangeStatus.SUCCEEDED) { it.copy(url = "https://example.com/x") })
  }

  @Test
  fun boardPickerAndSettingsRowMatchBoardWords() {
    val board = GitHubBoardOption("b1", "Shop roadmap", "acme", 48, true, listOf("Ready"))
    val picker = BoardPickerCardState("shop", "acme/shop", BoardAsk(listOf(board), noRight = true))
    assertEquals("Which GitHub board belongs to shop?", picker.heading)
    assertEquals("gh auth refresh -s project", picker.scopeCommand)
    assertTrue("may not read boards yet" in picker.subtitle)
    assertEquals("acme · 48 cards · linked to acme/shop", picker.facts(board))
    assertEquals("mine · 1 card · no field Status", picker.facts(GitHubBoardOption("b2", "Ideas", "mine", 1, false, emptyList())))
    fun value(choice: ProjectBoardChoice?) = ProjectBoardRowState("/p/shop", "shop", choice).let { it.value to it.owner }
    assertEquals(listOf("Not asked yet" to null, "None" to null, "Shop roadmap" to "acme"), listOf(value(null), value(ProjectBoardChoice(none = true)), value(ProjectBoardChoice("b1", "Shop roadmap", "acme"))))
  }
}
