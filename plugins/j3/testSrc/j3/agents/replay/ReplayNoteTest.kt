package j3.agents.replay

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ReplayNoteTest {
  private val note = j3.talk.wrapNote("Started thread \"T\" (id t-1) ended its first turn: finished.")

  @Test
  fun `a prompt that is j3's note is a note, also after the project's rules`() {
    assertTrue(ReplayTalk.isNote(note))
    assertTrue(ReplayTalk.isNote(j3.permissions.rules.RULES_PREFACE_FIRST + "\nrule\n" + j3.permissions.rules.RULES_PREFACE_LAST + "\n\n" + note))
  }

  @Test
  fun `a message that only holds the note's head is no note`() {
    assertFalse(ReplayTalk.isNote("please look at this:\n$note"))
    assertFalse(ReplayTalk.isNote("$note\nand then do the work"))
    assertFalse(ReplayTalk.isNote(note.lines().first()))
    assertFalse(ReplayTalk.isNote(j3.permissions.rules.RULES_PREFACE_FIRST + "\n" + note.lines().first() + "\n" + j3.permissions.rules.RULES_PREFACE_LAST + "\n\ncount"))
  }
}
