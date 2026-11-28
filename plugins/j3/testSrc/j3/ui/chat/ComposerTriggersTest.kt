package j3.ui.chat

import j3.agents.AgentCommand
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ComposerTriggersTest {
  private fun command(name: String) = AgentCommand(name, "does $name")

  @Test
  fun `a slash at the start of the message is a command trigger while the caret is in the first word`() {
    assertEquals(Trigger(TriggerKind.COMMAND, "", 0, 1), composerTrigger("/", 1))
    assertEquals(Trigger(TriggerKind.COMMAND, "co", 0, 3), composerTrigger("/co", 3))
    // The caret in the middle of the word: what is before it is the query.
    assertEquals(Trigger(TriggerKind.COMMAND, "co", 0, 3), composerTrigger("/compact", 3))
    assertEquals(Trigger(TriggerKind.COMMAND, "compact", 0, 8), composerTrigger("/compact now", 8))
  }

  @Test
  fun `a slash anywhere else is ordinary text`() {
    assertNull(composerTrigger("a/b", 3))
    assertNull(composerTrigger("see src/main", 12))
    assertNull(composerTrigger(" /co", 4))
    assertNull(composerTrigger("first line\n/co", 14))
    // Past the first word the command is written; what follows is its input.
    assertNull(composerTrigger("/compact now", 12))
    assertNull(composerTrigger("/compact ", 9))
    assertNull(composerTrigger("/compact\n", 9))
    // The caret in front of the slash.
    assertNull(composerTrigger("/co", 0))
  }

  @Test
  fun `an at sign at the start of a word is a file trigger up to the caret`() {
    assertEquals(Trigger(TriggerKind.FILE, "", 0, 1), composerTrigger("@", 1))
    assertEquals(Trigger(TriggerKind.FILE, "Sha", 4, 8), composerTrigger("fix @Sha", 8))
    assertEquals(Trigger(TriggerKind.FILE, "Sh", 4, 7), composerTrigger("fix @Share now", 7))
    assertEquals(Trigger(TriggerKind.FILE, "src/a", 7, 13), composerTrigger("fix\nin @src/a", 13))
    assertEquals(Trigger(TriggerKind.FILE, "b", 5, 7), composerTrigger("/cmd @b", 7))
    assertEquals(Trigger(TriggerKind.FILE, "", 3, 4), composerTrigger("a\t\n@", 4))
  }

  @Test
  fun `an at sign inside a word or followed by a space is ordinary text`() {
    assertNull(composerTrigger("user@example.com", 16))
    assertNull(composerTrigger("mail user@exa", 13))
    assertNull(composerTrigger("@ ", 2))
    assertNull(composerTrigger("@Share now", 10))
    assertNull(composerTrigger("fix @Sha", 4))
  }

  @Test
  fun `no trigger in empty text, at caret 0, or with a caret outside the text`() {
    assertNull(composerTrigger("", 0))
    assertNull(composerTrigger("@Sha", 0))
    assertNull(composerTrigger("@Sha", -1))
    assertEquals(Trigger(TriggerKind.FILE, "Sha", 0, 4), composerTrigger("@Sha", 99))
  }

  @Test
  fun `commands that start with the query come before those that only contain it, each group by name`() {
    val commands = listOf("usage", "recompact", "clear", "compact", "Cost").map(::command)
    assertEquals(listOf("clear", "compact", "Cost", "recompact"), matchCommands(commands, "c").map { it.name })
    assertEquals(listOf("compact", "recompact"), matchCommands(commands, "COMP").map { it.name })
    assertEquals(listOf("clear", "compact", "Cost", "recompact", "usage"), matchCommands(commands, "").map { it.name })
    assertEquals(emptyList<String>(), matchCommands(commands, "zz").map { it.name })
    assertEquals(emptyList<String>(), matchCommands(emptyList(), "").map { it.name })
  }

  @Test
  fun `at most eight commands are offered unless asked otherwise`() {
    val commands = (1..20).map { command("c%02d".format(it)) }
    assertEquals((1..8).map { "c%02d".format(it) }, matchCommands(commands, "c").map { it.name })
    assertEquals(listOf("c01", "c02"), matchCommands(commands, "", limit = 2).map { it.name })
  }

  @Test
  fun `a command an agent names with its slash is matched without it`() {
    assertEquals(listOf("/compact"), matchCommands(listOf(command("/compact"), command("clear")), "comp").map { it.name })
    assertEquals("/compact", commandText(command("/compact")))
    assertEquals("/compact", commandText(command("compact")))
  }

  @Test
  fun `picking replaces the trigger with the pick and one space, and puts the caret after it`() {
    assertEquals("/compact " to 9, applyPick("/co", composerTrigger("/co", 3)!!, "/compact"))
    assertEquals("fix @src/share/ShareLink.kt " to 28, applyPick("fix @Sha", composerTrigger("fix @Sha", 8)!!, "@src/share/ShareLink.kt"))
    // What stands after the caret stays where it was.
    assertEquals("fix @a.kt  now" to 10, applyPick("fix @x now", composerTrigger("fix @x now", 6)!!, "@a.kt"))
  }

  @Test
  fun `a menu is open while there is a trigger with something to offer, until it is dismissed`() {
    val trigger = Trigger(TriggerKind.COMMAND, "c", 0, 2)
    assertTrue(menuOpen(trigger, itemCount = 2, dismissed = null))
    assertFalse(menuOpen(null, itemCount = 2, dismissed = null))
    // An agent without commands gets no menu, not an empty one.
    assertFalse(menuOpen(trigger, itemCount = 0, dismissed = null))
    assertFalse(menuOpen(trigger, itemCount = 2, dismissed = trigger))
    // The trigger text changed after Esc: the menu is back.
    assertTrue(menuOpen(trigger.copy(query = "co", end = 3), itemCount = 2, dismissed = trigger))
  }

  @Test
  fun `the selection moves round and round and stays inside the list`() {
    assertEquals(1, menuMove(0, 3, up = false))
    assertEquals(0, menuMove(2, 3, up = false))
    assertEquals(2, menuMove(0, 3, up = true))
    assertEquals(0, menuMove(5, 3, up = false))
    assertEquals(0, menuMove(0, 0, up = false))
  }

  @Test
  fun `a dismissal lasts only as long as the trigger it was made for`() {
    val c = Trigger(TriggerKind.COMMAND, "c", 0, 2)
    val co = Trigger(TriggerKind.COMMAND, "co", 0, 3)
    assertEquals(c, keptDismissal(c, c))
    // Typed on: forgotten, so coming back to `/c` opens the menu again.
    assertNull(keptDismissal(co, c))
    assertNull(keptDismissal(null, c))
    assertNull(keptDismissal(c, null))
  }

  @Test
  fun `a key that a menu took is swallowed until it is let go, however long it is held`() {
    val held = HeldKey<String>()
    assertFalse(held.swallows("Enter", released = false))
    held.take("Enter")
    // The key repeats while it is held: none of the repeats may reach the box, where Enter sends.
    assertTrue(held.swallows("Enter", released = false))
    assertTrue(held.swallows("Enter", released = false))
    assertFalse(held.swallows("a", released = false))
    assertTrue(held.swallows("Enter", released = true))
    // Let go and pressed again: an ordinary key.
    assertFalse(held.swallows("Enter", released = false))
  }

  @Test
  fun `a key that was taken is let go when the focus leaves, so a later press of it is a press again`() {
    val held = HeldKey<String>()
    held.take("Tab")
    assertEquals(true, held.swallows("Tab", released = false))
    held.letGo()
    assertEquals(false, held.swallows("Tab", released = false))
  }
}
