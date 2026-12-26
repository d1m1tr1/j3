package j3.ui.windows

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WindowKeysTest {
  @Test
  fun `the number keys follow the stripes - Threads, Files, then the right stripe, then the bottom one`() {
    assertEquals(
      listOf("1 Threads j3.ToggleThreads", "2 Files j3.ToggleFiles", "3 Changes j3.ToggleChanges", "4 Plan j3.TogglePlan", "5 Details j3.ToggleDetails",
             "6 Terminal j3.ToggleTerminal", "7 Git log j3.ToggleGitLog", "8 Usages j3.ToggleUsages"),
      WINDOW_KEYS.map { "${it.digit} ${it.window.title} ${it.action}" },
    )
    // Threads and Files had their keys before; the others are the ones that came with the numbers, and that Revert takes back.
    assertEquals(listOf(3, 4, 5, 6, 7, 8), WINDOW_KEYS.filter { it.added }.map { it.digit })
    // The order is the stripes' own: a window that changes its place on the boards changes its number.
    for (anchor in listOf(Anchor.RIGHT, Anchor.BOTTOM)) {
      val keyed = WINDOW_KEYS.filter { it.window.anchor == anchor }
      assertEquals(keyed.sortedBy { it.window.order }, keyed, "$anchor")
    }
  }

  @Test
  fun `a key as the keymap writes it and as a person reads it`() {
    val changes = WINDOW_KEYS.first { it.window == J3Window.CHANGES }
    assertEquals("meta 3", keyStroke(changes, mac = true))
    assertEquals("control 3", keyStroke(changes, mac = false))
    assertEquals("⌘3", keyShown(changes, mac = true))
    assertEquals("Ctrl+3", keyShown(changes, mac = false))
  }

  @Test
  fun `the declarations of the plugin give every window its number key in both keymaps`() {
    val plugin = javaClass.classLoader.getResources("META-INF/plugin.xml").asSequence().map { it.readText() }.first { "<id>j3</id>" in it }
    for (key in WINDOW_KEYS) {
      val action = Regex("""<action id="${Regex.escape(key.action)}".*?</action>""", RegexOption.DOT_MATCHES_ALL).find(plugin)?.value
      assertTrue(action != null, "${key.action} is declared")
      assertTrue("""keymap="Mac OS X 10.5+" first-keystroke="${keyStroke(key, mac = true)}"""" in action!!, "${key.action} on a Mac")
      assertTrue("""keymap="${'$'}default" first-keystroke="${keyStroke(key, mac = false)}"""" in action, "${key.action} elsewhere")
    }
    // A number is one window's.
    for (digit in 1..8) assertEquals(1, Regex("""first-keystroke="meta $digit"""").findAll(plugin).count(), "meta $digit")
    // The keys the windows had before stay: nothing that could be reached is lost.
    assertTrue("""first-keystroke="meta 0"""" in plugin && """first-keystroke="meta 9"""" in plugin && """first-keystroke="meta J"""" in plugin)
  }

  @Test
  fun `only a key that another action had is announced`() {
    val others = mapOf(3 to listOf("ActivateFindToolWindow"), 4 to listOf("j3.TogglePlan", "ActivatePlanToolWindow"), 6 to listOf("j3.ToggleTerminal", "Other"))
    val ours = setOf("ActivatePlanToolWindow")
    val replaced = replacedKeys(WINDOW_KEYS) { key -> others[key.digit].orEmpty().filter { !isJ3s(it, ours) } }
    assertEquals(listOf(3, 6), replaced.map { it.digit })
    // Threads and Files had their keys from the first version: they are never news.
    assertEquals(emptyList<Int>(), replacedKeys(WINDOW_KEYS) { key -> if (key.digit <= 2) listOf("ActivateProjectToolWindow") else emptyList() }.map { it.digit })
    assertTrue(isJ3s("j3.Palette", emptySet()))
    assertTrue(!isJ3s("ActivateFindToolWindow", ours))
  }

  @Test
  fun `the notice says which keys, and nothing when none was taken`() {
    fun keys(vararg digits: Int) = WINDOW_KEYS.filter { it.digit in digits }
    assertNull(windowKeysNotice(emptyList(), mac = true))
    assertEquals("⌘3 now shows Changes. The key did something else before.", windowKeysNotice(keys(3), mac = true))
    assertEquals("Ctrl+3 now shows Changes and Ctrl+6 Terminal. The keys did something else before.", windowKeysNotice(keys(3, 6), mac = false))
    assertEquals(
      "⌘3 now shows Changes, ⌘4 Plan, ⌘5 Details, ⌘6 Terminal, ⌘7 Git log and ⌘8 Usages. The keys did something else before.",
      windowKeysNotice(keys(3, 4, 5, 6, 7, 8), mac = true),
    )
    assertEquals("Revert", WINDOW_KEYS_REVERT)
    assertEquals("j3's number keys for windows are off. ⌘1 and ⌘2 stay.", windowKeysReverted(mac = true))
  }

  @Test
  fun `what is announced, and when`() {
    // Once: after it was said, never again; after Revert, the keys are off and there is nothing to say.
    assertEquals(KeysStep.ANNOUNCE, keysStep(on = true, said = false, replaced = 2))
    assertEquals(KeysStep.NOTHING, keysStep(on = true, said = true, replaced = 2))
    // Nothing was taken from anything: nothing is said, and it is not marked as said, so a later clash is news.
    assertEquals(KeysStep.NOTHING, keysStep(on = true, said = false, replaced = 0))
    // A new installation had no keys before: no word, now or at the next start.
    assertEquals(KeysStep.NOTHING_NEW, keysStep(on = true, said = false, replaced = 2, firstStart = true))
    assertEquals(KeysStep.NOTHING, keysStep(on = true, said = true, replaced = 2, firstStart = true))
    // Switched off: the added keys are taken out of the keymap at every start.
    assertEquals(KeysStep.TAKE_OFF, keysStep(on = false, said = true, replaced = 0))
    assertEquals(KeysStep.TAKE_OFF, keysStep(on = false, said = false, replaced = 3))
  }

  @Test
  fun `Revert says which keys a keymap of the user's own still has`() {
    fun keys(vararg digits: Int) = WINDOW_KEYS.filter { it.digit in digits }
    assertEquals("j3's number keys for windows are off. \u23181 and \u23182 stay.", windowKeysReverted(mac = true, still = emptyList()))
    assertEquals(
      "j3's number keys for windows are off, but \u23183 and \u23186 are set in your own keymap and stay: take them off in Settings, Keymap. \u23181 and \u23182 stay.",
      windowKeysReverted(mac = true, still = keys(3, 6)),
    )
    assertEquals(
      "j3's number keys for windows are off, but Ctrl+4 is set in your own keymap and stays: take it off in Settings, Keymap. Ctrl+1 and Ctrl+2 stay.",
      windowKeysReverted(mac = false, still = keys(4)),
    )
  }
}
