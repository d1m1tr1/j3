package j3.ui.web

import j3.browser.WebCommand
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BrowserAccessTest {
  @Test fun navigationInvalidatesReadResultsButMayFollowAnAction() {
    for (command in listOf(WebCommand.Diagnostics, WebCommand.Read, WebCommand.Screenshot)) {
      assertTrue(command.acceptsDocument(7, 7))
      assertFalse(command.acceptsDocument(7, 8))
    }
    assertTrue(WebCommand.Navigate("https://example.test/").acceptsDocument(7, 8))
    assertTrue(WebCommand.Click("button").acceptsDocument(7, 8))
  }

  @Test fun onlyTheOwningThreadHasAccess() {
    val tab = BrowserAccess("owner")
    assertTrue(tab.allows("owner", tab.version))
    assertFalse(tab.allows("other", tab.version))
  }

  @Test fun takeOverAndResumeRevokeQueuedActions() {
    val tab = BrowserAccess("owner")
    val queued = tab.version
    tab.takeOver()
    val paused = tab.version
    assertFalse(tab.allows("owner", paused))
    tab.resume()
    assertFalse(tab.allows("owner", queued))
    assertFalse(tab.allows("owner", paused))
    assertTrue(tab.allows("owner", tab.version))
  }

  @Test fun closeIsPermanent() {
    val tab = BrowserAccess("owner")
    val queued = tab.version
    tab.close()
    tab.resume()
    assertFalse(tab.allows("owner", queued))
    assertFalse(tab.allows("owner", tab.version))
  }

  @Test fun aTabThatStartsTakenOverWaitsForResume() {
    val tab = BrowserAccess("owner", takenOver = true)
    assertFalse(tab.allows("owner", tab.version))
    tab.resume()
    assertTrue(tab.allows("owner", tab.version))
  }

  @Test fun aTabOfTheAgentBeforeIsTheUsersUntilResume() {
    var now = 3
    val tab = BrowserAccess("owner", segment = 3) { now }
    val queued = tab.version
    assertTrue(tab.allows("owner", queued))
    // The user changed the agent: the tab is not the new one's, also in the moment before it was told.
    now = 4
    assertFalse(tab.allows("owner", tab.version))
    tab.takeOver()
    assertFalse(tab.allows("owner", tab.version))
    assertEquals(3, tab.segment)
    tab.resume()
    assertTrue(tab.allows("owner", tab.version))
    assertFalse(tab.allows("owner", queued))
    assertEquals(4, tab.segment)
  }

  @Test fun aTabGivenToTheNewAgentStaysGivenWhenTheChangeIsToldLate() {
    var now = 3
    val tab = BrowserAccess("owner", takenOver = true, segment = 3) { now }
    now = 4
    // The user presses Resume in the moment before the browser hears of the change.
    tab.resume()
    tab.agentGone()
    assertTrue(tab.allows("owner", tab.version))
    now = 5
    tab.agentGone()
    now = 4
    assertFalse(tab.allows("owner", tab.version))
  }

  @Test fun whatAPageOfTheAgentBeforeAskedForEndsWithTheChange() {
    var now = 3
    val tab = BrowserAccess("owner", segment = 3) { now }
    // A redirect, a download or a question about the camera that began under the agent, and one that began under the user.
    val (agents, users) = tab.began(agentDrives = true) to tab.began(agentDrives = false)
    assertTrue(tab.stands(agents) && tab.stands(users))
    // Take over alone ends nothing that is under way: the agent is the same.
    tab.takeOver()
    assertTrue(tab.stands(agents))
    now = 4
    assertFalse(tab.stands(agents))
    assertTrue(tab.stands(users))
    // The page of the agent before asks before the tab shows that it is the user's now.
    assertFalse(tab.stands(tab.began(agentDrives = true)))
    tab.resume()
    assertFalse(tab.stands(agents))
  }

  @Test fun anAddressThatAnAgentBroughtIntoTheUsersTabIsNoPreviewForTheNextAgent() {
    val users = Shown().goesTo(1, "http://localhost:3000/")
    assertTrue(users.isUsers(3) && users.isUsers(4))
    // The agent takes the tab to another port, and the page goes on there.
    val brought = users.actedBy(3).goesTo(2, "http://localhost:4000/")
    assertTrue(brought.isUsers(3))
    assertFalse(brought.isUsers(4))
    assertFalse(brought.goesTo(3, "http://localhost:4000/next").isUsers(4))
    // What the agent started can arrive late, when the tab is the user's already: it is still not the user's own act.
    assertFalse(brought.goesTo(3, "http://localhost:5000/").isUsers(4))
    // The user goes there by the address: from now on it is their preview.
    assertTrue(brought.byUser("http://localhost:5000/").goesTo(3, "http://localhost:5000/").isUsers(4))
    assertTrue(brought.byUser("http://localhost:4000/").isUsers(4))
    assertFalse(brought.byUser("http://localhost:5000/").isUsers(4))
    // A tab that opens again keeps who brought it there.
    assertFalse(Shown(agentIn = 3).goesTo(1, "http://localhost:4000/").isUsers(4))
  }

  @Test fun aTabThatIsMadeWhileTheAgentChangesStartsTakenOver() {
    // Made for the agent before (a call, or a popup of its page), and opened after the change.
    assertTrue(startsTakenOver(takenOver = false, segment = 3, now = 4))
    assertFalse(startsTakenOver(takenOver = false, segment = 4, now = 4))
    // One that the user had taken over stays theirs, with the same agent and with another.
    assertTrue(startsTakenOver(takenOver = true, segment = 4, now = 4))
    assertTrue(startsTakenOver(takenOver = true, segment = 3, now = 4))
  }

  @Test fun onlyAUserDrivenPageWithAGestureOpensAPopup() {
    // The user browses or took over: a known gesture is required, an unknown one is accepted.
    for (control in listOf(BrowserControl.NONE, BrowserControl.USER)) {
      assertTrue(popupAllowed(agentCreated = false, control = control, gesture = true))
      assertTrue(popupAllowed(agentCreated = false, control = control, gesture = null))
      assertFalse(popupAllowed(agentCreated = false, control = control, gesture = false))
    }
    // An agent click is a real gesture in Chromium, so a gesture proves nothing on a page the agent drives.
    for (gesture in listOf(true, false, null)) {
      assertFalse(popupAllowed(agentCreated = false, control = BrowserControl.AGENT, gesture = gesture))
      assertFalse(popupAllowed(agentCreated = true, control = BrowserControl.NONE, gesture = gesture))
      assertFalse(popupAllowed(agentCreated = true, control = BrowserControl.AGENT, gesture = gesture))
    }
    assertTrue(popupAllowed(agentCreated = true, control = BrowserControl.USER, gesture = null))
  }

  @Test fun eachThreadHasATabLimit() {
    assertTrue(agentTabRoom(AGENT_TABS_PER_THREAD - 1))
    assertFalse(agentTabRoom(AGENT_TABS_PER_THREAD))
    assertTrue(popupRoom(TABS_PER_THREAD - 1))
    assertFalse(popupRoom(TABS_PER_THREAD))
    assertEquals(8, AGENT_TABS_PER_THREAD)
    assertEquals(16, TABS_PER_THREAD)
  }
}
