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
  fun `the settings page writes only on Apply and only what changed`() {
    var stored = NotifySettings()
    val written = ArrayList<NotifySettings>()
    val model = NotifySettingsModel(read = { stored }, write = { written += it; stored = it })
    assertEquals(NotifySettings(), model.edited)
    assertFalse(model.isModified)
    // Nothing to write.
    model.apply()
    assertEquals(emptyList<NotifySettings>(), written)
    model.edited = model.edited.copy(finished = false, sound = true)
    assertTrue(model.isModified)
    assertEquals(NotifySettings(), stored)
    model.apply()
    assertEquals(listOf(NotifySettings(finished = false, sound = true)), written)
    assertFalse(model.isModified)
    // Changed back by hand: nothing is modified, whatever the path there.
    model.edited = model.edited.copy(sound = false)
    model.edited = model.edited.copy(sound = true)
    assertFalse(model.isModified)
  }

  @Test
  fun `Reset on the settings page takes what is stored`() {
    var stored = NotifySettings()
    val model = NotifySettingsModel(read = { stored }, write = { stored = it })
    model.edited = model.edited.copy(approval = false)
    model.reset()
    assertEquals(NotifySettings(), model.edited)
    assertFalse(model.isModified)
    stored = NotifySettings(whileActive = true)
    model.reset()
    assertEquals(NotifySettings(whileActive = true), model.edited)
  }

  @Test
  fun `settings read from the file after the page opened are not written over with the defaults`() {
    // The page opens before the file was read: it shows the defaults.
    var stored = NotifySettings()
    val written = ArrayList<NotifySettings>()
    val model = NotifySettingsModel(read = { stored }, write = { written += it; stored = it })
    // The file is read.
    stored = NotifySettings(finished = false, sound = true)
    // Nothing was changed on the page, so there is nothing to apply.
    assertFalse(model.isModified)
    model.apply()
    assertEquals(emptyList<NotifySettings>(), written)
    assertEquals(NotifySettings(finished = false, sound = true), stored)
    // The page takes what was read, as long as the user changed nothing on it.
    assertTrue(model.follow())
    assertEquals(NotifySettings(finished = false, sound = true), model.edited)
    assertFalse(model.isModified)
    // After a change of the user's the page is theirs: it is not replaced under them.
    model.edited = model.edited.copy(failed = false)
    stored = NotifySettings()
    assertFalse(model.follow())
    assertEquals(NotifySettings(finished = false, sound = true, failed = false), model.edited)
    assertTrue(model.isModified)
  }

  @Test
  fun `a change in memory does not wait for the disk`() = withTempHome { home ->
    val file = home.resolve("settings.json")
    Files.writeString(file, "not json")
    val reading = java.util.concurrent.CountDownLatch(1)
    val release = java.util.concurrent.CountDownLatch(1)
    // The read is held in the middle of its work on the disk.
    val settings = J3Settings(file, keepAside = { reading.countDown(); release.await() })
    val loader = Thread { settings.load() }.also { it.start() }
    try {
      assertTrue(reading.await(10, java.util.concurrent.TimeUnit.SECONDS))
      val setter = Thread { settings.set(NotifySettings(sound = true)) }.also { it.start() }
      setter.join(5_000)
      assertFalse(setter.isAlive, "set() waited for the disk")
      assertEquals(NotifySettings(sound = true), settings.notify.value)
    }
    finally {
      release.countDown()
      loader.join(10_000)
    }
  }

  @Test
  fun `the settings page has the six choices, each on its own setting`() {
    assertEquals(
      listOf("Needs an approval or asks a question", "Finishes", "Fails", "Reaches a usage limit", "Play a sound", "Also for the thread in front while j3 is active"),
      NOTIFY_CHOICES.map { it.label },
    )
    val allOff = NotifySettings(false, false, false, false, false, false)
    val one = NOTIFY_CHOICES.map { it.set(allOff, true) }
    assertEquals(
      listOf(allOff.copy(approval = true), allOff.copy(finished = true), allOff.copy(failed = true), allOff.copy(limited = true), allOff.copy(sound = true), allOff.copy(whileActive = true)),
      one,
    )
    for ((choice, settings) in NOTIFY_CHOICES.zip(one)) {
      assertTrue(choice.get(settings))
      assertFalse(choice.get(allOff))
      assertEquals(allOff, choice.set(settings, false))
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

  private fun names(home: java.nio.file.Path) = Files.list(home).use { all -> all.map { it.fileName.toString() }.sorted().toList() }

  @Test
  fun `the file says which version wrote it`() = withTempHome { home ->
    J3Settings().also { it.load() }.update { it.copy(sound = true) }
    val written = kotlinx.serialization.json.Json.parseToJsonElement(Files.readString(home.resolve("settings.json"))) as kotlinx.serialization.json.JsonObject
    assertEquals("1", written["version"].toString())
  }

  @Test
  fun `a file of a newer version is not read and not written over - it is kept beside the new one`() = withTempHome { home ->
    val newer = """{"version":2,"notify":{"finished":false},"panels":{"right":"wide"}}"""
    Files.writeString(home.resolve("settings.json"), newer)
    val notices = ArrayList<String>()
    val settings = J3Settings(notice = { notices += it }).also { it.load() }
    assertEquals(NotifySettings(), settings.notify.value)
    assertEquals(1, notices.size, notices.toString())
    assertTrue(notices.single().contains("version 2"), notices.single())
    settings.update { it.copy(sound = true) }
    assertEquals(newer, Files.readString(home.resolve("settings.json.bad")))
    assertEquals(NotifySettings(sound = true), J3Settings().also { it.load() }.notify.value)
    // A version that is not a number is no version j3 knows.
    Files.writeString(home.resolve("settings.json"), """{"version":"next","notify":{"finished":false}}""")
    assertEquals(NotifySettings(), J3Settings().also { it.load() }.notify.value)
    assertEquals("""{"version":"next","notify":{"finished":false}}""", Files.readString(home.resolve("settings.json.bad.1")))
  }

  @Test
  fun `fields this version does not know are still in the file after a write`() = withTempHome { home ->
    Files.writeString(home.resolve("settings.json"), """{"version":1,"notify":{"finished":false,"later":1},"theme":"dark","more":{"a":[1,2]}}""")
    val settings = J3Settings().also { it.load() }
    settings.update { it.copy(sound = true) }
    val written = kotlinx.serialization.json.Json.parseToJsonElement(Files.readString(home.resolve("settings.json"))) as kotlinx.serialization.json.JsonObject
    assertEquals("\"dark\"", written["theme"].toString())
    assertEquals("""{"a":[1,2]}""", written["more"].toString())
    val notify = written["notify"] as kotlinx.serialization.json.JsonObject
    assertEquals("1", notify["later"].toString())
    assertEquals("true", notify["sound"].toString())
    assertEquals("false", notify["finished"].toString())
    assertEquals(NotifySettings(finished = false, sound = true), J3Settings().also { it.load() }.notify.value)
    // A file without a version is one of the first version.
    Files.writeString(home.resolve("settings.json"), """{"notify":{"failed":false},"old":true}""")
    J3Settings().also { it.load() }.update { it.copy(sound = true) }
    val again = kotlinx.serialization.json.Json.parseToJsonElement(Files.readString(home.resolve("settings.json"))) as kotlinx.serialization.json.JsonObject
    assertEquals(listOf("true", "1"), listOf(again["old"].toString(), again["version"].toString()))
    assertFalse(Files.exists(home.resolve("settings.json.bad")))
  }

  @Test
  fun `a write uses a temporary file of its own, so another writer's is left alone`() = withTempHome { home ->
    // What the fixed name of before would have been: someone else's file now.
    Files.writeString(home.resolve("settings.json.tmp"), "another writer's")
    J3Settings().also { it.load() }.update { it.copy(sound = true) }
    assertEquals("another writer's", Files.readString(home.resolve("settings.json.tmp")))
    assertEquals(listOf("settings.json", "settings.json.tmp"), names(home))
  }

  @Test
  fun `several writers at once leave one whole file and nothing beside it`() = withTempHome { home ->
    val writers = (1..8).map { n ->
      Thread {
        val settings = J3Settings(home.resolve("settings.json")).also { it.load() }
        repeat(25) { round -> settings.update { it.copy(sound = (n + round) % 2 == 0) } }
      }
    }
    writers.forEach { it.start() }
    writers.forEach { it.join() }
    assertEquals(listOf("settings.json"), names(home))
    val written = kotlinx.serialization.json.Json.parseToJsonElement(Files.readString(home.resolve("settings.json"))) as kotlinx.serialization.json.JsonObject
    assertEquals("1", written["version"].toString())
  }
}
