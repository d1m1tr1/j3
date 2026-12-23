package j3.browser

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The load of the main page in the order in which the engine tells of it, as it was seen with JCEF 150 on pages of a trial. */
class MainLoadTest {
  private val dead = "http://127.0.0.1:9/z"
  private val bad = "https://localhost:9443/x"

  @Test
  fun `a page that failed stays failed while the engine tries it again by itself`() {
    val load = MainLoad()
    load.asked()
    assertTrue(load.runs(true))
    assertTrue(load.begins(dead))
    load.failed(dead)
    assertFalse(load.runs(false))
    // One second later, without anybody having asked.
    assertFalse(load.runs(true))
    assertFalse(load.begins(dead))
    assertFalse(load.runs(false))
    // It answers now: the page is there.
    assertFalse(load.runs(true))
    assertFalse(load.begins(dead))
    load.commits()
    assertTrue(load.runs(true))
  }

  @Test
  fun `a new try that j3 asked for, or another address, is a load`() {
    val load = MainLoad()
    load.begins(dead)
    load.failed(dead)
    load.asked()
    assertTrue(load.runs(true))
    assertTrue(load.begins(dead))
    load.failed(dead)
    assertTrue(load.begins("http://127.0.0.1:9/other"))
    assertTrue(load.runs(true))
  }

  @Test
  fun `a certificate is a problem of the page only for the address that it goes to`() {
    val load = MainLoad()
    load.begins("http://127.0.0.1:1/pic")
    assertFalse(load.isMain(bad), "a picture of the page")
    load.begins(bad)
    assertTrue(load.isMain(bad))
    load.commits()
    assertFalse(load.isMain(bad), "the page is there: this is a part of it")
    assertEquals(false, MainLoad().isMain(bad))
  }
}
