package j3.web

import com.intellij.ide.ApplicationInitializedListener
import com.intellij.openapi.diagnostic.logger
import com.intellij.ui.jcef.JBCefApp
import j3.ui.web.prepareBrowserData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class BrowserDataStartup : ApplicationInitializedListener {
  override suspend fun execute() {
    if (!withContext(Dispatchers.IO) { prepareBrowserData { JBCefApp.isStarted() } }) {
      logger<BrowserDataStartup>().warn("j3 could not clear the browser profile. The browser will check again before opening.")
    }
  }
}
