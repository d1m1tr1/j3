package j3.settings

import j3.withTempHome
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files

class J3SettingsTest {
  @Test
  fun `without a file the settings are the defaults and nothing is written`() = withTempHome { home ->
    val settings = J3Settings().also { it.load() }
    assertEquals(NotifySettings(approval = true, finished = true, failed = true, limited = true, sound = false, whileActive = false), settings.notify.value)
    assertFalse(Files.exists(home.resolve("settings.json")))
  }

  @Test
  fun `a change is written and read back by the next start`() = withTempHome { home ->
    val changed = NotifySettings(approval = false, finished = true, failed = false, limited = true, sound = true, whileActive = true)
    J3Settings().also { it.load() }.update { changed }
    assertTrue(Files.exists(home.resolve("settings.json")))
    assertEquals(changed, J3Settings().also { it.load() }.notify.value)
    // Nothing is left beside it.
    assertEquals(listOf("settings.json"), Files.list(home).use { all -> all.map { it.fileName.toString() }.toList() })
  }

  @Test
  fun `settings this version does not know and settings that are missing do not make the file unreadable`() = withTempHome { home ->
    Files.writeString(home.resolve("settings.json"), """{"notify":{"finished":false,"later":1},"theme":"dark"}""")
    val settings = J3Settings().also { it.load() }
    assertEquals(NotifySettings(finished = false), settings.notify.value)
    assertFalse(Files.exists(home.resolve("settings.json.bad")))
  }

  @Test
  fun `an unreadable file gives the defaults and is kept beside the new one`() = withTempHome { home ->
    val file = home.resolve("settings.json")
    Files.writeString(file, "{ this is not json")
    val settings = J3Settings().also { it.load() }
    assertEquals(NotifySettings(), settings.notify.value)
    assertEquals("{ this is not json", Files.readString(home.resolve("settings.json.bad")))
    assertFalse(Files.exists(file))
    settings.update { it.copy(sound = true) }
    assertEquals(NotifySettings(sound = true), J3Settings().also { it.load() }.notify.value)
    assertEquals("{ this is not json", Files.readString(home.resolve("settings.json.bad")))
  }

  @Test
  fun `a second unreadable file does not replace the first one kept`() = withTempHome { home ->
    val file = home.resolve("settings.json")
    Files.writeString(home.resolve("settings.json.bad"), "first")
    Files.writeString(file, "second {")
    J3Settings().load()
    assertEquals("first", Files.readString(home.resolve("settings.json.bad")))
    assertEquals("second {", Files.readString(home.resolve("settings.json.bad.1")))
  }

  @Test
  fun `an unreadable file that cannot be moved aside is never written over`() = withTempHome { home ->
    val file = home.resolve("settings.json")
    // A folder where the file should be: it cannot be read as settings, and here it cannot be moved either.
    Files.createDirectories(file.resolve("inside"))
    val settings = J3Settings(file, keepAside = { _ -> throw java.io.IOException("no") }).also { it.load() }
    settings.update { it.copy(sound = true) }
    // In memory for this run, and the thing on disk is as it was.
    assertEquals(NotifySettings(sound = true), settings.notify.value)
    assertTrue(Files.isDirectory(file.resolve("inside")))
  }

  @Test
  fun `the settings are not used before the file was read`() = withTempHome { home ->
    Files.writeString(home.resolve("settings.json"), """{"notify":{"finished":false}}""")
    val gate = java.util.concurrent.CountDownLatch(1)
    val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob())
    try {
      val service = BackgroundSettings(scope, J3Settings(), beforeLoad = { gate.await() })
      val read = scope.async { service.loaded() }
      Thread.sleep(100)
      assertFalse(read.isCompleted, "asked for before the file was read")
      gate.countDown()
      assertEquals(NotifySettings(finished = false), kotlinx.coroutines.runBlocking { kotlinx.coroutines.withTimeout(10_000) { read.await() } })
    }
    finally {
      gate.countDown()
      scope.cancel()
    }
  }

  @Test
  fun `a change made before the file was read is kept`() = withTempHome { home ->
    Files.writeString(home.resolve("settings.json"), """{"notify":{"finished":false}}""")
    val settings = J3Settings()
    settings.set(NotifySettings(sound = true))
    settings.load()
    assertEquals(NotifySettings(sound = true), settings.notify.value)
  }
}
