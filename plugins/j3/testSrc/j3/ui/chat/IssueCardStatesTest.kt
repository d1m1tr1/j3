package j3.ui.chat

import j3.permissions.PermissionMode
import j3.talk.GH_BOARD_SCOPE_COMMAND
import j3.talk.GitHubBoardOption
import j3.talk.IssueAct
import j3.talk.IssueChangeRecord
import j3.talk.ProjectBoardChoice
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class IssueCardStatesTest {
  @Test
  fun issueChangeCardStateMatchesBoardWords() {
    val rec = IssueChangeRecord(
      id = "c1", requestId = "r1", act = IssueAct.COMMENT,
      repo = "acme/shop", repoId = "r", accountHash = "a", isPublic = true,
      number = 92, bodyShown = "cc @mara please look",
    )
    val state = IssueChangeCardState(rec, PermissionMode.AUTO, boardTitle = "Shop roadmap", duplicateWarning = true)
    assertEquals("Comment on #92?", state.heading)
    assertEquals("acme/shop · public, everyone can read it", state.whereLine)
    assertEquals(listOf("@mara gets a message from GitHub."), state.mentionNotes)
    assertEquals("Auto · j3 asks, because others can see it", state.modeLine)
    assertEquals("For acme/shop and the board Shop roadmap only. Details › Thread takes it back.", state.scopeLine)
    assertEquals("Post", state.primaryLabel)
    assertEquals("The same text may be on #92 already.", state.duplicateLine)
    assertTrue(state.toggleDontAskAgain().dontAskAgain)
    assertEquals("Posting… · It cannot be stopped now.", state.markPosting().statusLine)
  }

  @Test
  fun boardPickerAndSettingsRowMatchBoardWords() {
    val picker = BoardPickerCardState(
      projectName = "shop",
      boards = listOf(GitHubBoardOption("b1", "Shop roadmap", "acme", 48, true, listOf("Ready"))),
      missingScope = true,
    )
    assertEquals("Which GitHub board belongs to shop?", picker.heading)
    assertEquals(GH_BOARD_SCOPE_COMMAND, picker.scopeCommand)
    assertTrue(picker.scopeWarning!!.contains("may not read boards yet"))
    assertEquals("No board for this project", picker.noneOptionLabel)
    assertEquals("Not now", picker.laterButtonLabel)

    assertEquals("Not asked yet", ProjectBoardRowState("shop", null).valueLabel)
    assertEquals("None", ProjectBoardRowState("shop", ProjectBoardChoice(none = true)).valueLabel)
    assertEquals("Shop roadmap", ProjectBoardRowState("shop", ProjectBoardChoice("b1", "Shop roadmap")).valueLabel)
  }
}
