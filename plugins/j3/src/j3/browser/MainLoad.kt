package j3.browser

/**
 * The load of the main page, as the engine tells of it. The engine tries a page that did not load again by itself, after one
 * second and later: until such a try brings a page, the tab stays where the failure left it. Any thread.
 */
class MainLoad {
  private var going: String? = null
  private var failed: String? = null

  /** j3 goes somewhere, for the user or for an agent. */
  @Synchronized fun asked() {
    failed = null
  }

  /** The main page goes to [url]. False when that is only the engine that tries a failed page again. */
  @Synchronized fun begins(url: String): Boolean {
    going = url
    if (url == failed) return false
    failed = null
    return true
  }

  /** The page is there. */
  @Synchronized fun commits() {
    going = null
    failed = null
  }

  @Synchronized fun failed(url: String) {
    failed = url
  }

  /** What the tab shows of the engine's word that it loads [now]. */
  @Synchronized fun runs(now: Boolean): Boolean = now && failed == null

  /** Whether [url] is the main page that is on its way, and not a part of a page. */
  @Synchronized fun isMain(url: String): Boolean = url == going
}
