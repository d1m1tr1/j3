package j3.ui.web

import j3.browser.WebCommand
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
}
