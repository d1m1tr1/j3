package j3.ui.web

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BrowserAccessTest {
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
