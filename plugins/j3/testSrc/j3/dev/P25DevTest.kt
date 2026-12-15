package j3.dev

import j3.talk.Level
import j3.talk.TalkLevels
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class P25DevTest {
  @Test
  fun `the levels before the run are read from the file as it is, and an unreadable file gives none`() {
    assertNull(p25LevelsBefore(null, "/r"), "talk.json could not be read: the run changes nothing")
    // A project the file does not name: messaging Off, starting Ask each time, as the app reads it.
    assertEquals(Level.OFF to Level.ASK, p25LevelsBefore(TalkLevels(emptyMap(), emptyMap()), "/r"))
    assertEquals(Level.ALLOWED to Level.OFF, p25LevelsBefore(TalkLevels(mapOf("/r" to Level.ALLOWED), mapOf("/r" to Level.OFF)), "/r"))
  }

  @Test
  fun `the line says when the levels could not be put back`() {
    assertEquals("", p25RestoreWords(true))
    assertEquals(" RESTORE FAILED: the levels of the dev repository were not put back", p25RestoreWords(false))
  }

  @Test
  fun `a failed restore is logged at once when the run failed, and only by the run's line when it ended`() {
    assertEquals("j3 dev p25-start: the run failed; RESTORE FAILED: the levels of the dev repository were not put back", p25RestoreLog(restored = false, lineSaid = false))
    assertNull(p25RestoreLog(restored = false, lineSaid = true), "the run's own line says it")
    assertNull(p25RestoreLog(restored = true, lineSaid = false))
  }
}
