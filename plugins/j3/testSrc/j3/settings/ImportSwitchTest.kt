package j3.settings

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** B.3: the platform's settings migration reads j3's marketplace switch from the top level of `settings.json` only. */
class ImportSwitchTest {
  private fun on(json: String): Boolean {
    val method = Class.forName("com.intellij.openapi.application.ConfigImportHelper").getDeclaredMethod("j3TopLevelTrue", String::class.java, String::class.java)
    method.isAccessible = true
    return method.invoke(null, json, "pluginMarketplace") as Boolean
  }

  @Test
  fun `only a top-level true turns the plugin host on`() {
    assertEquals(true, on("""{"a":1,"pluginMarketplace":true}"""))
    assertEquals(false, on("""{"pluginMarketplace":false,"extra":{"pluginMarketplace":true}}"""))
    assertEquals(false, on("""{"extra":[{"pluginMarketplace":true}]}"""))
    assertEquals(false, on("""{"pluginMarketplace":"true"}"""))
    assertEquals(false, on("""{}"""))
    assertEquals(false, on("""[true]"""))
    assertEquals(false, on("""{"pluginMarketplace":true"""))
    assertEquals(false, on("not json"))
    assertEquals(false, on(""))
    // Something after the object: not a settings file j3 wrote.
    assertEquals(false, on("""{"pluginMarketplace":true} garbage"""))
    assertEquals(false, on("""{"pluginMarketplace":true}{}"""))
  }
}
