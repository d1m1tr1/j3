package j3.talk

import j3.withTempHome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions

class TalkStoreTest {
  @Test
  fun `the level is kept per project in j3's home, off unless set, the file the user's alone`() = withTempHome { home ->
    val store = TalkStore()
    assertEquals(home.resolve("talk.json"), talkFile())
    assertEquals(Level.OFF, store.level("/p"))
    assertTrue(store.setLevel("/p", Level.ALLOWED))
    assertTrue(store.setLevel("/q", Level.ASK))
    assertEquals(Level.ALLOWED, TalkStore().level("/p"))
    assertEquals(Level.ASK, store.level("/q"))
    assertEquals(Level.OFF, store.level("/r"))
    assertEquals(PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(talkFile()))
    assertTrue(store.setLevel("/p", Level.OFF))
    assertEquals(Level.OFF, store.level("/p"))
    assertEquals(Level.ASK, store.level("/q"), "another project's level is untouched")
  }

  @Test
  fun `a file that cannot be read is every project off, and is not written over`() = withTempHome {
    Files.writeString(talkFile(), "{broken")
    val store = TalkStore()
    assertEquals(Level.OFF, store.level("/p"))
    assertFalse(store.readable())
    assertFalse(store.setLevel("/p", Level.ALLOWED))
    assertEquals("{broken", Files.readString(talkFile()))
  }

  @Test
  fun `an unknown word is off, and a project that is no path is not kept`() = withTempHome {
    Files.writeString(talkFile(), """{"levels":{"/p":"EVERYTHING","/q":"ALLOWED"}}""")
    val store = TalkStore()
    assertEquals(Level.OFF, store.level("/p"))
    assertEquals(Level.ALLOWED, store.level("/q"))
    assertFalse(store.setLevel("", Level.ALLOWED))
    assertFalse(store.setLevel("/a\nb", Level.ALLOWED))
  }

  @Test
  fun `a level that would make the file too big to read is not kept, and the file stays readable`() = withTempHome {
    val store = TalkStore()
    var refused = false
    for (i in 0 until 200) {
      if (!store.setLevel("/" + "\u20ac".repeat(4_000) + i, Level.ALLOWED)) { refused = true; break }
    }
    assertTrue(refused)
    assertTrue(store.readable())
    assertTrue(Files.size(talkFile()) <= 1 shl 20)
  }

  @Test
  fun `an old file with only levels reads Ask each time for starting, and setting it keeps both maps`() = withTempHome {
    Files.writeString(talkFile(), """{"levels":{"/p":"ALLOWED"}}""")
    val store = TalkStore()
    assertEquals(Level.ASK, store.startLevel("/p"))
    assertEquals(Level.ASK, store.startLevel("/other"))
    assertTrue(store.setStartLevel("/p", Level.OFF))
    assertEquals(Level.OFF, TalkStore().startLevel("/p"))
    assertEquals(Level.ASK, store.startLevel("/q"))
    assertEquals(Level.ALLOWED, store.level("/p"))
    assertTrue(store.setStartLevel("/q", Level.ALLOWED))
    assertTrue(store.setLevel("/p", Level.ASK))
    assertEquals(Level.OFF, store.startLevel("/p"), "setLevel keeps starts")
    assertEquals(Level.ALLOWED, store.startLevel("/q"))
    assertTrue(store.setStartLevel("/p", Level.ASK))
    assertEquals(Level.ASK, store.startLevel("/p"))
    assertEquals(Level.ASK, store.level("/p"))
  }

  @Test
  fun `a file that is not JSON starts nothing, and is not written over`() = withTempHome {
    Files.writeString(talkFile(), "not json")
    val store = TalkStore()
    assertEquals(Level.OFF, store.startLevel("/p"))
    assertEquals(Level.OFF, store.level("/p"))
    assertFalse(store.setStartLevel("/p", Level.ALLOWED))
    assertEquals("not json", Files.readString(talkFile()))
    Files.writeString(talkFile(), """{"levels":{},"starts":[1]}""")
    assertEquals(Level.OFF, TalkStore().startLevel("/p"))
  }

  @Test
  fun `a missing file reads Ask each time for starting, and a project that is no path is not kept`() = withTempHome {
    val store = TalkStore()
    assertEquals(Level.ASK, store.startLevel("/p"))
    assertFalse(store.setStartLevel("", Level.OFF))
    assertFalse(store.setStartLevel("/a\nb", Level.OFF))
  }

  @Test
  fun `a starting entry that is no level word makes the file unreadable, and it is not lost`() = withTempHome {
    for (bad in listOf("""{"levels":{},"starts":{"/p":null}}""", """{"levels":{},"starts":{"/p":"EVERYTHING"}}""", """{"levels":{},"starts":{"/p":3}}""")) {
      Files.writeString(talkFile(), bad)
      val store = TalkStore()
      assertEquals(Level.OFF, store.startLevel("/p"), bad)
      assertEquals(Level.OFF, store.level("/p"), bad)
      assertFalse(store.readable(), bad)
      assertFalse(store.setLevel("/q", Level.ALLOWED), bad)
      assertFalse(store.setStartLevel("/q", Level.ALLOWED), bad)
      assertEquals(bad, Files.readString(talkFile()))
    }
  }

  @Test
  fun `a file that cannot be reached is not a missing file`() = withTempHome { home ->
    val store = TalkStore()
    assertTrue(store.setStartLevel("/p", Level.ALLOWED))
    val dir = java.nio.file.Files.createDirectory(home.resolve("sub"))
    val inner = TalkStore(dir.resolve("talk.json"))
    assertTrue(inner.setStartLevel("/p", Level.ALLOWED))
    try {
      Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("---------"))
      assertEquals(Level.OFF, inner.startLevel("/p"))
      assertEquals(Level.OFF, inner.level("/p"))
      assertFalse(inner.readable())
      assertFalse(inner.setStartLevel("/p", Level.ASK))
      assertFalse(inner.setLevel("/q", Level.ALLOWED))
    }
    finally {
      Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("rwx------"))
    }
    assertEquals(Level.ALLOWED, inner.startLevel("/p"))
  }

  @Test
  fun `Codex on the whole - each turn of a project's start level to Off is counted, in every store of the file`() = withTempHome {
    val store = TalkStore()
    assertEquals(0L, store.startOffs("/p"))
    assertTrue(store.setStartLevel("/p", Level.ALLOWED))
    assertEquals(0L, store.startOffs("/p"))
    assertTrue(store.setStartLevel("/p", Level.OFF))
    assertTrue(store.setStartLevel("/p", Level.OFF))
    assertEquals(1L, TalkStore().startOffs("/p"), "counted once: the second Off changed nothing")
    assertTrue(store.setStartLevel("/p", Level.ASK))
    assertTrue(store.setStartLevel("/p", Level.OFF))
    assertEquals(2L, store.startOffs("/p"))
    assertEquals(0L, store.startOffs("/q"))
  }
}
