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
  fun `a first start has neither settings nor threads`() = withTempHome { home ->
    assertTrue(J3Settings().also { it.load() }.firstStart)
    Files.createDirectories(home.resolve("threads"))
    assertTrue(J3Settings().also { it.load() }.firstStart)
    Files.createDirectories(home.resolve("threads/one"))
    assertFalse(J3Settings().also { it.load() }.firstStart)
    Files.delete(home.resolve("threads/one"))
    Files.writeString(home.resolve("settings.json"), "{}")
    assertFalse(J3Settings().also { it.load() }.firstStart)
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
  fun `the Notifications page takes no change before the settings were read`() {
    var loaded = false
    var stored = NotifySettings()
    val written = ArrayList<NotifySettings>()
    val model = NotifySettingsModel(read = { stored }, ready = { loaded }, write = { written += it; stored = it })
    // The page shows the defaults: a change to them would be written over what the file holds.
    model.edited = model.edited.copy(sound = true)
    assertFalse(model.isModified)
    model.apply()
    assertEquals(emptyList<NotifySettings>(), written)
    // The file is read, with what the user chose earlier: the page shows it, and a change keeps it.
    stored = NotifySettings(finished = false)
    loaded = true
    assertTrue(model.follow())
    model.edited = model.edited.copy(sound = true)
    model.apply()
    assertEquals(listOf(NotifySettings(finished = false, sound = true)), written)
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

  private val all = SettingsValues(
    notify = NotifySettings(sound = true),
    defaults = NewThreadDefaults(agentId = "codex", modelId = "gpt-5", effortId = "high", permissionMode = j3.permissions.PermissionMode.AUTO_ACCEPT_EDITS, worktree = true),
    worktrees = WorktreeSettings(root = "/Volumes/work/trees", cleanSettled = true, cleanDeleted = true),
    customAgents = listOf(CustomAgent("custom:gemini", "Gemini", listOf("/opt/bin/gemini", "--acp", "two words"))),
    welcomed = true,
  )

  @Test
  fun `every setting is written and read back by the next start`() = withTempHome { home ->
    assertEquals(SettingsValues(), J3Settings().also { it.load() }.values.value)
    assertEquals(
      SettingsValues(NotifySettings(), NewThreadDefaults(null, null, null, j3.permissions.PermissionMode.AUTO, null), WorktreeSettings(null, false, false), emptyList(), false),
      SettingsValues(),
    )
    J3Settings().also { it.load() }.updateAll { all }
    val next = J3Settings().also { it.load() }
    assertEquals(all, next.values.value)
    assertEquals(NotifySettings(sound = true), next.notify.value)
    assertEquals(listOf("settings.json"), names(home))
  }

  @Test
  fun `the choice about the windows' number keys is kept, and a file from before has them on and not yet said`() = withTempHome { home ->
    Files.writeString(home.resolve("settings.json"), """{"welcomed":true}""")
    val settings = J3Settings().also { it.load() }
    assertEquals(true to false, settings.values.value.let { it.windowKeys to it.windowKeysSaid })
    settings.updateAll { it.copy(windowKeys = false, windowKeysSaid = true) }
    val next = J3Settings().also { it.load() }.values.value
    assertEquals(false to true, next.windowKeys to next.windowKeysSaid)
    assertTrue(next.welcomed)
  }

  @Test
  fun `a change of one setting leaves the others as they are, in memory and in the file`() = withTempHome { home ->
    val settings = J3Settings().also { it.load() }
    settings.updateAll { all }
    settings.update { it.copy(finished = false) }
    assertEquals(all.copy(notify = all.notify.copy(finished = false)), settings.values.value)
    settings.updateAll { it.copy(welcomed = false) }
    assertEquals(all.copy(notify = all.notify.copy(finished = false), welcomed = false), J3Settings().also { it.load() }.values.value)
  }

  @Test
  fun `keys and values of a newer j3 are passed over, kept in the file, and do not make it unreadable`() = withTempHome { home ->
    Files.writeString(home.resolve("settings.json"), """{"version":1,
      "defaults":{"agentId":"codex","permissionMode":"A_MODE_OF_LATER","worktree":true,"sandbox":"strict"},
      "worktrees":{"root":"/trees","cleanSettled":true,"keepDays":7},
      "customAgents":[{"id":"custom:x","name":"X","command":["x","--acp"],"icon":"x.svg"}],
      "welcomed":true,"telemetry":{"on":false}}""")
    val notices = ArrayList<String>()
    val settings = J3Settings(notice = { notices += it }).also { it.load() }
    assertEquals(emptyList<String>(), notices)
    // The mode this version does not know gives the default for that one setting.
    // A mode of a later j3 is the default (P15D: Auto).
    assertEquals(NewThreadDefaults(agentId = "codex", permissionMode = j3.permissions.PermissionMode.AUTO, worktree = true), settings.values.value.defaults)
    assertEquals(WorktreeSettings(root = "/trees", cleanSettled = true), settings.values.value.worktrees)
    assertEquals(listOf(CustomAgent("custom:x", "X", listOf("x", "--acp"))), settings.values.value.customAgents)
    assertTrue(settings.values.value.welcomed)
    assertEquals(listOf("settings.json"), names(home))
    settings.updateAll { it.copy(worktrees = it.worktrees.copy(cleanDeleted = true)) }
    val written = kotlinx.serialization.json.Json.parseToJsonElement(Files.readString(home.resolve("settings.json"))) as kotlinx.serialization.json.JsonObject
    assertEquals("\"strict\"", (written["defaults"] as kotlinx.serialization.json.JsonObject)["sandbox"].toString())
    assertEquals("7", (written["worktrees"] as kotlinx.serialization.json.JsonObject)["keepDays"].toString())
    assertEquals("true", (written["worktrees"] as kotlinx.serialization.json.JsonObject)["cleanDeleted"].toString())
    assertEquals("""{"on":false}""", written["telemetry"].toString())
    // An agent keeps the fields of its own that this version does not know, while it is on the list.
    val agents = written["customAgents"] as kotlinx.serialization.json.JsonArray
    assertEquals("\"x.svg\"", (agents.single() as kotlinx.serialization.json.JsonObject)["icon"].toString())
    settings.updateAll { it.copy(customAgents = listOf(CustomAgent("custom:y", "Y", listOf("y")), CustomAgent("custom:x", "X2", listOf("x")))) }
    val later = (kotlinx.serialization.json.Json.parseToJsonElement(Files.readString(home.resolve("settings.json"))) as kotlinx.serialization.json.JsonObject)["customAgents"] as kotlinx.serialization.json.JsonArray
    assertEquals(listOf(null, "\"x.svg\""), later.map { (it as kotlinx.serialization.json.JsonObject)["icon"]?.toString() })
    assertEquals("\"X2\"", (later[1] as kotlinx.serialization.json.JsonObject)["name"].toString())
  }

  @Test
  fun `a file with a setting of the wrong kind gives the defaults for everything and is kept beside the new one`() = withTempHome { home ->
    val broken = """{"version":1,"notify":{"finished":false},"customAgents":[{"id":"custom:x","name":"X","command":"x --acp"}]}"""
    Files.writeString(home.resolve("settings.json"), broken)
    val notices = ArrayList<String>()
    val settings = J3Settings(notice = { notices += it }).also { it.load() }
    // All but the suggestions: the user may have refused them in that file.
    assertEquals(SettingsValues(suggestNextMessage = false, adapterFetch = false), settings.values.value)
    assertEquals(1, notices.size, notices.toString())
    assertEquals(broken, Files.readString(home.resolve("settings.json.bad")))
    assertFalse(Files.exists(home.resolve("settings.json")))
    settings.updateAll { it.copy(welcomed = true) }
    assertEquals(broken, Files.readString(home.resolve("settings.json.bad")))
    assertEquals(SettingsValues(welcomed = true, suggestNextMessage = false, adapterFetch = false), J3Settings().also { it.load() }.values.value)
  }

  @Test
  fun `changes made before the file was read are made to what the file holds`() = withTempHome { home ->
    Files.writeString(home.resolve("settings.json"), """{"notify":{"finished":false},"defaults":{"agentId":"codex"},"welcomed":true}""")
    val settings = J3Settings()
    settings.change { it.copy(worktrees = WorktreeSettings(root = "/trees")) }
    assertEquals(SettingsValues(worktrees = WorktreeSettings(root = "/trees")), settings.values.value)
    settings.load()
    assertEquals(SettingsValues(NotifySettings(finished = false), NewThreadDefaults(agentId = "codex"), WorktreeSettings(root = "/trees"), emptyList(), true), settings.values.value)
    settings.save()
    assertEquals(settings.values.value, J3Settings().also { it.load() }.values.value)
  }

  @Test
  fun `whoever listens is told what a write took in from the file, also when the write failed`() = withTempHome { home ->
    Files.writeString(home.resolve("settings.json"), """{"worktrees":{"root":"/trees"}}""")
    val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob())
    try {
      val told = java.util.concurrent.CopyOnWriteArrayList<String?>()
      val service = BackgroundSettings(scope, J3Settings(), onValues = { told += it.worktrees.root })
      kotlinx.coroutines.runBlocking { kotlinx.coroutines.withTimeout(10_000) { service.loadedValues() } }
      Files.writeString(home.resolve("settings.json"), """{"version":1,"worktrees":{"root":"/other"}}""")
      // Nothing can be written beside the file: the write fails after the file was read.
      assertTrue(home.toFile().setWritable(false))
      try {
        service.change { it.copy(welcomed = true) }
        kotlinx.coroutines.runBlocking { kotlinx.coroutines.withTimeout(10_000) { service.awaitWritten() } }
      }
      finally {
        home.toFile().setWritable(true)
      }
      assertEquals("""{"version":1,"worktrees":{"root":"/other"}}""", file(home), "the write must have failed, or this test proves nothing")
      assertEquals("/other", service.values.value.worktrees.root)
      assertEquals("/other", told.last())
    }
    finally {
      scope.cancel()
    }
  }

  @Test
  fun `whoever listens is told the settings once they are read and at every change, before the change is on the disk`() = withTempHome { home ->
    Files.writeString(home.resolve("settings.json"), """{"worktrees":{"root":"/trees"}}""")
    val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob())
    try {
      val told = java.util.concurrent.CopyOnWriteArrayList<String?>()
      val service = BackgroundSettings(scope, J3Settings(), onValues = { told += it.worktrees.root })
      kotlinx.coroutines.runBlocking { kotlinx.coroutines.withTimeout(10_000) { assertEquals(WorktreeSettings(root = "/trees"), service.loadedValues().worktrees) } }
      assertEquals(listOf<String?>("/trees"), ArrayList(told))
      service.change { it.copy(worktrees = WorktreeSettings(root = null)) }
      assertEquals(listOf("/trees", null), ArrayList(told))
      assertEquals(null, service.values.value.worktrees.root)
      // The write is over before the home goes.
      kotlinx.coroutines.runBlocking { kotlinx.coroutines.withTimeout(10_000) { service.awaitWritten() } }
      // A write that took nothing in from the file says nothing more.
      assertEquals(listOf("/trees", null), ArrayList(told))
      // One that did, says what it took in.
      Files.writeString(home.resolve("settings.json"), """{"version":1,"worktrees":{"root":"/other"}}""")
      service.change { it.copy(welcomed = true) }
      kotlinx.coroutines.runBlocking { kotlinx.coroutines.withTimeout(10_000) { service.awaitWritten() } }
      assertEquals("/other", told.last())
      assertEquals("/other", service.values.value.worktrees.root)
    }
    finally {
      scope.cancel()
    }
  }

  @Test
  fun `an agent whose command carries a key is not kept, in memory or in the file`() = withTempHome { home ->
    val notices = ArrayList<String>()
    val settings = J3Settings(notice = { notices += it }).also { it.load() }
    val fine = CustomAgent("custom:fine", "Fine", listOf("fine", "--acp"))
    settings.updateAll { it.copy(customAgents = listOf(fine, CustomAgent("custom:k", "Keyed", listOf("agent", "--api-key", "sk-123")))) }
    assertEquals(listOf(fine), settings.values.value.customAgents)
    assertFalse(Files.readString(home.resolve("settings.json")).contains("sk-123"))
    assertEquals(1, notices.size, notices.toString())
    assertFalse(notices.single().contains("sk-123"))
  }

  /** Stands for a key. It is no key of anything. */
  private val fake = "sk-FAKE-not-a-key-0000"

  private fun file(home: java.nio.file.Path) = Files.readString(home.resolve("settings.json"))

  private fun json(home: java.nio.file.Path) = kotlinx.serialization.json.Json.parseToJsonElement(file(home)) as kotlinx.serialization.json.JsonObject

  @Test
  fun `an agent that the file holds with a key leaves the file at the next write, and only a count is kept for the warning`() = withTempHome { home ->
    val fine = CustomAgent("custom:fine", "Fine", listOf("fine", "--acp"))
    Files.writeString(home.resolve("settings.json"), """{"version":1,"customAgents":[{"id":"custom:k","name":"Keyed","command":["env","OPENAI_API_KEY=$fake","agent"]},{"id":"custom:fine","name":"Fine","command":["fine","--acp"]}]}""")
    val notices = ArrayList<String>()
    val settings = J3Settings(notice = { notices += it }).also { it.load() }
    assertEquals(listOf(fine), settings.values.value.customAgents)
    assertEquals(1, settings.values.value.droppedAgentCount)
    // The key and the name are in nothing j3 holds or says.
    assertFalse(settings.values.value.toString().contains(fake) || settings.values.value.toString().contains("Keyed"))
    assertEquals(1, notices.size, notices.toString())
    assertFalse(notices.single().contains(fake) || notices.single().contains("Keyed"), notices.toString())
    // The next write, of whatever setting, takes the agent and its key out of the file. The count stays, and nothing of the agent.
    settings.updateAll { it.copy(welcomed = true) }
    assertFalse(file(home).contains(fake))
    assertFalse(file(home).contains("custom:k"))
    assertFalse(file(home).contains("OPENAI_API_KEY"))
    assertFalse(file(home).contains("Keyed"))
    assertEquals("1", json(home)["droppedAgentCount"].toString())
    assertEquals(listOf("\"custom:fine\""), agentsIn(home).map { it["id"].toString() })
    assertEquals(1, settings.values.value.droppedAgentCount)
    assertEquals(listOf(fine), settings.values.value.customAgents)
    // Said once, not at every write.
    assertEquals(1, notices.size, notices.toString())
    // The warning is there again after a restart: the count is in the file.
    assertEquals(1, J3Settings().also { it.load() }.values.value.droppedAgentCount)
    // Closed: the count goes back to nothing.
    settings.updateAll { it.copy(droppedAgentCount = 0) }
    assertEquals("0", json(home)["droppedAgentCount"].toString())
    assertEquals(0, settings.values.value.droppedAgentCount)
    val next = J3Settings().also { it.load() }
    assertEquals(listOf(fine), next.values.value.customAgents)
    assertEquals(0, next.values.value.droppedAgentCount)
    assertTrue(next.values.value.welcomed)
  }

  @Test
  fun `a warning that is closed before any write leaves nothing in the file, and the agent leaves it all the same`() = withTempHome { home ->
    Files.writeString(home.resolve("settings.json"), """{"version":1,"customAgents":[{"id":"custom:k","name":"Keyed","command":["agent","--api-key","$fake"]}]}""")
    val settings = J3Settings().also { it.load() }
    settings.updateAll { it.copy(droppedAgentCount = 0) }
    assertFalse(file(home).contains(fake))
    assertFalse(file(home).contains("Keyed"))
    assertEquals(0, J3Settings().also { it.load() }.values.value.droppedAgentCount)
  }

  @Test
  fun `an agent with a key that came into the file after it was read leaves it with the next write`() = withTempHome { home ->
    val settings = J3Settings().also { it.load() }
    settings.updateAll { it.copy(welcomed = true) }
    // Another program wrote the agent into the file.
    Files.writeString(home.resolve("settings.json"), """{"version":1,"welcomed":true,"customAgents":[{"id":"custom:k","name":"Keyed","command":["agent","--api-key","$fake"]}]}""")
    settings.updateAll { it.copy(notify = it.notify.copy(sound = true)) }
    assertFalse(file(home).contains(fake))
    assertFalse(file(home).contains("custom:k"))
    assertFalse(file(home).contains("Keyed"))
    assertEquals("1", json(home)["droppedAgentCount"].toString())
    assertEquals(1, settings.values.value.droppedAgentCount)
    assertEquals(emptyList<CustomAgent>(), settings.values.value.customAgents)
  }

  @Test
  fun `the key of an agent that was taken out is not held after the file was read`() = withTempHome { home ->
    Files.writeString(home.resolve("settings.json"), """{"version":1,"future":{"x":1},"customAgents":[{"id":"custom:k","name":"Keyed","command":["agent","--api-key","$fake"]},{"id":"custom:fine","name":"Fine","command":["fine","--acp"]}]}""")
    val settings = J3Settings().also { it.load() }
    // The file as j3 keeps it for the next write, with the fields it does not know.
    val kept = J3Settings::class.java.getDeclaredField("read").also { it.isAccessible = true }.get(settings).toString()
    assertTrue(kept.contains("future") && kept.contains("custom:fine"), kept)
    assertFalse(kept.contains(fake), kept)
  }

  @Test
  fun `nothing of the name of an agent that was taken out is kept or written`() = withTempHome { home ->
    // The name holds one value of a cookie: no rule about names finds every such value.
    Files.writeString(home.resolve("settings.json"), """{"version":1,"customAgents":[{"id":"custom:k","name":"my abc123 agent","command":["agent","-H","Cookie: session=abc123;other=def"]}]}""")
    val settings = J3Settings().also { it.load() }
    assertEquals(emptyList<CustomAgent>(), settings.values.value.customAgents)
    assertFalse(settings.values.value.toString().contains("abc123"), settings.values.value.toString())
    settings.updateAll { it.copy(welcomed = true) }
    assertFalse(file(home).contains("abc123"), file(home))
  }

  @Test
  fun `names that an earlier j3 wrote for the agents it took out become a count and leave the file`() = withTempHome { home ->
    Files.writeString(home.resolve("settings.json"), """{"version":1,"droppedAgents":["my abc123 agent","Other"],"customAgents":[{"id":"custom:k","name":"Keyed","command":["agent","--api-key","$fake"]}]}""")
    val settings = J3Settings().also { it.load() }
    assertEquals(3, settings.values.value.droppedAgentCount)
    val kept = J3Settings::class.java.getDeclaredField("read").also { it.isAccessible = true }.get(settings).toString()
    assertFalse(kept.contains("abc123") || kept.contains("Other"), kept)
    settings.updateAll { it.copy(welcomed = true) }
    assertFalse(file(home).contains("abc123") || file(home).contains("Other") || file(home).contains("\"droppedAgents\""), file(home))
    assertEquals("3", json(home)["droppedAgentCount"].toString())
    // Counted once: the next read adds nothing.
    assertEquals(3, J3Settings().also { it.load() }.values.value.droppedAgentCount)
  }

  @Test
  fun `a write does not take back what another j3 wrote meanwhile`() = withTempHome { home ->
    val one = J3Settings().also { it.load() }
    one.updateAll { it.copy(notify = it.notify.copy(sound = true)) }
    val two = J3Settings().also { it.load() }
    one.updateAll { it.copy(welcomed = true, worktrees = it.worktrees.copy(root = "/trees")) }
    // The second one still holds what it read. It changes one setting, and only that one.
    two.updateAll { it.copy(worktrees = it.worktrees.copy(cleanSettled = true)) }
    val expected = SettingsValues(notify = NotifySettings(sound = true), worktrees = WorktreeSettings(root = "/trees", cleanSettled = true), welcomed = true)
    assertEquals(expected, J3Settings().also { it.load() }.values.value)
    // What it holds is what the file holds now.
    assertEquals(expected, two.values.value)
    // And back: the first one writes over nothing of the second.
    one.updateAll { it.copy(notify = it.notify.copy(finished = false)) }
    assertEquals(expected.copy(notify = NotifySettings(sound = true, finished = false)), J3Settings().also { it.load() }.values.value)
  }

  @Test
  fun `agents added by two j3 at once are both kept, and one that either removed is gone`() = withTempHome { home ->
    val a = CustomAgent("custom:a", "A", listOf("a"))
    val b = CustomAgent("custom:b", "B", listOf("b"))
    val c = CustomAgent("custom:c", "C", listOf("c"))
    J3Settings().also { it.load() }.updateAll { it.copy(customAgents = listOf(a)) }
    val one = J3Settings().also { it.load() }
    val two = J3Settings().also { it.load() }
    one.updateAll { it.copy(customAgents = it.customAgents + b) }
    two.updateAll { it.copy(customAgents = it.customAgents + c) }
    assertEquals(setOf(a, b, c), J3Settings().also { it.load() }.values.value.customAgents.toSet())
    assertEquals(setOf(a, b, c), two.values.value.customAgents.toSet())
    // One takes an agent out. The other, which still lists it, changes something else.
    two.updateAll { it.copy(customAgents = it.customAgents.filterNot { agent -> agent.id == "custom:a" }) }
    one.updateAll { it.copy(welcomed = true) }
    assertEquals(setOf(b, c), J3Settings().also { it.load() }.values.value.customAgents.toSet())
    assertEquals(setOf(b, c), one.values.value.customAgents.toSet())
  }

  @Test
  fun `a located program is stored, changed and taken out again, and the file is left so each time`() = withTempHome { home ->
    val file = home.resolve("settings.json")
    val settings = J3Settings().also { it.load() }
    assertEquals(emptyList<AgentProgram>(), settings.values.value.agentPrograms)
    settings.updateAll { it.copy(agentPrograms = withProgramOf(it.agentPrograms, "claude", "/opt/bin/claude")) }
    assertEquals(listOf(AgentProgram("claude", "/opt/bin/claude")), J3Settings().also { it.load() }.values.value.agentPrograms)
    assertTrue("/opt/bin/claude" in Files.readString(file))
    settings.updateAll { it.copy(agentPrograms = withProgramOf(it.agentPrograms, "claude", "/usr/local/bin/claude")) }
    assertEquals(listOf(AgentProgram("claude", "/usr/local/bin/claude")), J3Settings().also { it.load() }.values.value.agentPrograms)
    assertFalse("/opt/bin/claude" in Files.readString(file))
    // Taken out here: it leaves the file, also for a j3 that reads the file next.
    settings.updateAll { it.copy(agentPrograms = withProgramOf(it.agentPrograms, "claude", null)) }
    assertEquals(emptyList<AgentProgram>(), J3Settings().also { it.load() }.values.value.agentPrograms)
    assertFalse("bin/claude" in Files.readString(file))
    // A file from before this setting has none.
    assertEquals(emptyList<AgentProgram>(), SettingsValues().agentPrograms)
  }

  @Test
  fun `agents that were taken out of the file from outside do not come back when another is added here`() = withTempHome { home ->
    val a = CustomAgent("custom:a", "A", listOf("a"))
    val b = CustomAgent("custom:b", "B", listOf("b"))
    val c = CustomAgent("custom:c", "C", listOf("c"))
    val settings = J3Settings().also { it.load() }
    settings.updateAll { it.copy(customAgents = listOf(a, b)) }
    // Someone takes the whole list out of the file.
    Files.writeString(home.resolve("settings.json"), """{"version":1}""")
    settings.updateAll { it.copy(customAgents = it.customAgents + c) }
    assertEquals(listOf("\"custom:c\""), agentsIn(home).map { it["id"].toString() })
    assertEquals(listOf(c), settings.values.value.customAgents)
    // Taken out again, and nothing about the agents is changed here: the file gets no list.
    Files.writeString(home.resolve("settings.json"), """{"version":1}""")
    settings.updateAll { it.copy(welcomed = true) }
    assertFalse("customAgents" in json(home), file(home))
    assertEquals(emptyList<CustomAgent>(), settings.values.value.customAgents)
    // One that was changed here is kept, with the change.
    settings.updateAll { it.copy(customAgents = listOf(a, b)) }
    Files.writeString(home.resolve("settings.json"), """{"version":1}""")
    settings.updateAll { it.copy(customAgents = listOf(a.copy(name = "A2"), b)) }
    assertEquals(listOf(a.copy(name = "A2")), J3Settings().also { it.load() }.values.value.customAgents)
  }

  @Test
  fun `what was written into the file from outside is kept by the next write`() = withTempHome { home ->
    val settings = J3Settings().also { it.load() }
    settings.updateAll { it.copy(welcomed = true) }
    // Someone edits the file: a setting this version knows, and one it does not.
    Files.writeString(home.resolve("settings.json"), """{"version":1,"notify":{"sound":true,"volume":3},"welcomed":true,"telemetry":{"on":false}}""")
    settings.updateAll { it.copy(worktrees = it.worktrees.copy(cleanDeleted = true)) }
    val written = json(home)
    assertEquals("""{"on":false}""", written["telemetry"].toString())
    assertEquals("3", (written["notify"] as kotlinx.serialization.json.JsonObject)["volume"].toString())
    assertTrue(settings.values.value.notify.sound)
    assertTrue(settings.values.value.worktrees.cleanDeleted)
    assertEquals(settings.values.value, J3Settings().also { it.load() }.values.value)
  }

  @Test
  fun `a file that became unreadable meanwhile is kept beside the new one and not written over`() = withTempHome { home ->
    val settings = J3Settings().also { it.load() }
    settings.updateAll { it.copy(welcomed = true) }
    Files.writeString(home.resolve("settings.json"), "{ not json")
    settings.updateAll { it.copy(worktrees = it.worktrees.copy(cleanDeleted = true)) }
    assertEquals("{ not json", Files.readString(home.resolve("settings.json.bad")))
    val next = J3Settings().also { it.load() }.values.value
    assertTrue(next.welcomed && next.worktrees.cleanDeleted)
  }

  private fun agentsIn(home: java.nio.file.Path) = (json(home)["customAgents"] as kotlinx.serialization.json.JsonArray).map { it as kotlinx.serialization.json.JsonObject }

  @Test
  fun `a setting that was taken out of the file from outside is not put back by a write of another setting`() = withTempHome { home ->
    Files.writeString(home.resolve("settings.json"), """{"version":1,"notify":{"sound":true},"welcomed":true}""")
    val settings = J3Settings().also { it.load() }
    assertTrue(settings.values.value.notify.sound)
    Files.writeString(home.resolve("settings.json"), """{"version":1,"notify":{}}""")
    settings.updateAll { it.copy(worktrees = it.worktrees.copy(cleanDeleted = true)) }
    assertFalse((json(home)["notify"] as kotlinx.serialization.json.JsonObject).containsKey("sound"))
    assertFalse(json(home).containsKey("welcomed"))
    // What is not in the file has its default, also in memory.
    assertFalse(settings.values.value.notify.sound)
    assertFalse(settings.values.value.welcomed)
    assertTrue(settings.values.value.worktrees.cleanDeleted)
  }

  @Test
  fun `two j3 that started without a file do not write over each other's first change`() = withTempHome { home ->
    val one = J3Settings().also { it.load() }
    val two = J3Settings().also { it.load() }
    one.updateAll { it.copy(notify = it.notify.copy(sound = true)) }
    two.updateAll { it.copy(welcomed = true) }
    val read = J3Settings().also { it.load() }.values.value
    assertTrue(read.notify.sound && read.welcomed, read.toString())
  }

  @Test
  fun `two changes of one agent, each to another field, are both kept`() = withTempHome { home ->
    J3Settings().also { it.load() }.updateAll { it.copy(customAgents = listOf(CustomAgent("custom:a", "A", listOf("a")))) }
    val one = J3Settings().also { it.load() }
    val two = J3Settings().also { it.load() }
    one.updateAll { it.copy(customAgents = it.customAgents.map { agent -> agent.copy(command = listOf("a", "--acp")) }) }
    two.updateAll { it.copy(customAgents = it.customAgents.map { agent -> agent.copy(name = "Alpha") }) }
    assertEquals(listOf(CustomAgent("custom:a", "Alpha", listOf("a", "--acp"))), J3Settings().also { it.load() }.values.value.customAgents)
    assertEquals(listOf(CustomAgent("custom:a", "Alpha", listOf("a", "--acp"))), two.values.value.customAgents)
  }

  @Test
  fun `the order of the agents in the file stays when a write changes something else`() = withTempHome { home ->
    val a = CustomAgent("custom:a", "A", listOf("a"))
    val b = CustomAgent("custom:b", "B", listOf("b"))
    val c = CustomAgent("custom:c", "C", listOf("c"))
    J3Settings().also { it.load() }.updateAll { it.copy(customAgents = listOf(a, b)) }
    val one = J3Settings().also { it.load() }
    val two = J3Settings().also { it.load() }
    one.updateAll { it.copy(customAgents = listOf(b, a)) }
    two.updateAll { it.copy(welcomed = true) }
    assertEquals(listOf(b, a), J3Settings().also { it.load() }.values.value.customAgents)
    // An agent added here comes after the ones of the file.
    two.updateAll { it.copy(customAgents = it.customAgents + c) }
    assertEquals(listOf(b, a, c), J3Settings().also { it.load() }.values.value.customAgents)
  }

  @Test
  fun `a warning that was closed stays closed when the write fails and is made again`() = withTempHome { home ->
    Files.writeString(home.resolve("settings.json"), """{"version":1,"customAgents":[{"id":"custom:k","name":"Keyed","command":["agent","--api-key","$fake"]}]}""")
    val settings = J3Settings().also { it.load() }
    settings.change { it.copy(droppedAgentCount = 0) }
    home.toFile().setWritable(false)
    try {
      assertTrue(runCatching { settings.save() }.isFailure)
    }
    finally {
      home.toFile().setWritable(true)
    }
    assertTrue(file(home).contains(fake))
    settings.save()
    assertFalse(file(home).contains(fake))
    assertEquals(0, settings.values.value.droppedAgentCount)
  }

  @Test
  fun `an agent whose command was changed to one with a key leaves the file, and the key never reaches it`() = withTempHome { home ->
    val safe = CustomAgent("custom:x", "X", listOf("x", "--acp"))
    J3Settings().also { it.load() }.updateAll { it.copy(customAgents = listOf(safe)) }
    val settings = J3Settings().also { it.load() }
    settings.updateAll { it.copy(customAgents = listOf(safe.copy(command = listOf("x", "--api-key", fake)))) }
    assertEquals(emptyList<CustomAgent>(), settings.values.value.customAgents)
    assertEquals(1, settings.values.value.droppedAgentCount)
    assertFalse(file(home).contains(fake))
    assertEquals(emptyList<String>(), agentsIn(home).map { it["id"].toString() })
    assertEquals("1", json(home)["droppedAgentCount"].toString())
    settings.updateAll { it.copy(droppedAgentCount = 0) }
    assertEquals("0", json(home)["droppedAgentCount"].toString())
  }

  @Test
  fun `a stored default mode Plan is read as Supervised that starts in Plan`() = withTempHome { home ->
    Files.writeString(home.resolve("settings.json"), """{"defaults":{"agentId":"claude","permissionMode":"PLAN"}}""")
    val settings = J3Settings().also { it.load() }
    assertEquals(NewThreadDefaults("claude", permissionMode = j3.permissions.PermissionMode.SUPERVISED, startInPlan = true), settings.values.value.defaults)
  }

  @Test
  fun `the choice for a reached limit is Pause and ask until Resume at reset is stored, and is read back`() = withTempHome { home ->
    assertEquals(OnLimit.PAUSE, J3Settings().also { it.load() }.values.value.onLimit)
    J3Settings().also { it.load() }.updateAll { it.copy(onLimit = OnLimit.RESUME_AT_RESET) }
    assertTrue(Files.readString(home.resolve("settings.json")).contains("RESUME_AT_RESET"))
    assertEquals(OnLimit.RESUME_AT_RESET, J3Settings().also { it.load() }.values.value.onLimit)
  }

  @Test
  fun `Codex on 5226c86704 - a migrated Plan default is written as migrated, and Normal mode chosen after it stays Normal`() = withTempHome { home ->
    val file = home.resolve("settings.json")
    Files.writeString(file, """{"defaults":{"agentId":"claude","permissionMode":"PLAN"}}""")
    // Another setting is changed: the defaults are written as they were read, migrated.
    J3Settings().also { it.load() }.update { it.copy(sound = true) }
    assertFalse(Files.readString(file).contains("\"PLAN\""), Files.readString(file))
    // The Supervised after the plan was the old default, never chosen: a new thread goes on in Auto (P15D).
    assertEquals(NewThreadDefaults("claude", permissionMode = j3.permissions.PermissionMode.SUPERVISED, startInPlan = true), J3Settings().also { it.load() }.values.value.defaults)
    // From the old file again: Normal mode chosen and applied stays Normal mode.
    Files.writeString(file, """{"defaults":{"agentId":"claude","permissionMode":"PLAN"}}""")
    J3Settings().also { it.load() }.updateAll { it.copy(defaults = it.defaults.copy(startInPlan = false)) }
    val again = J3Settings().also { it.load() }.values.value.defaults
    assertEquals(NewThreadDefaults("claude", permissionMode = j3.permissions.PermissionMode.SUPERVISED, startInPlan = false), again)
    assertEquals(j3.permissions.PermissionMode.AUTO, j3.ui.chat.newThreadDefaults(emptyList(), null, setOf("claude"), isScratch = { false }, chosen = again, modesOf = { j3.permissions.PermissionMode.entries }).permissionMode)
  }

  @Test
  fun `the branch prefix of thread branches is kept with the worktree settings, and a file without one has none`() = j3.withTempHome {
    assertEquals(null, WorktreeSettings().branchPrefix)
    J3Settings().also { it.load() }.updateAll { it.copy(worktrees = it.worktrees.copy(branchPrefix = "team/")) }
    assertEquals("team/", J3Settings().also { it.load() }.values.value.worktrees.branchPrefix)
  }

  @Test
  fun `a settings file that was set aside is said once`() = withTempHome { home ->
    Files.writeString(home.resolve("settings.json"), "{ this is not json")
    val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob())
    try {
      val service = BackgroundSettings(scope, J3Settings())
      kotlinx.coroutines.runBlocking { kotlinx.coroutines.withTimeout(10_000) { service.loadedValues() } }
      assertEquals("Your settings could not be read. j3 kept them as settings.json.bad and started with the defaults.", service.notice)
      assertFalse(service.lastSaveFailed)
    }
    finally {
      scope.cancel()
    }
  }

  @Test
  fun `a settings file that was read says nothing`() = withTempHome { home ->
    Files.writeString(home.resolve("settings.json"), """{"notify":{"finished":false}}""")
    val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob())
    try {
      val service = BackgroundSettings(scope, J3Settings())
      kotlinx.coroutines.runBlocking { kotlinx.coroutines.withTimeout(10_000) { service.loadedValues() } }
      assertEquals(null, service.notice)
    }
    finally {
      scope.cancel()
    }
  }

  @Test
  fun `a failed save is remembered until a save works`() = withTempHome { home ->
    val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob())
    try {
      val service = BackgroundSettings(scope, J3Settings())
      kotlinx.coroutines.runBlocking { kotlinx.coroutines.withTimeout(10_000) { service.loadedValues() } }
      assertTrue(home.toFile().setWritable(false))
      try {
        service.change { it.copy(welcomed = true) }
        kotlinx.coroutines.runBlocking { kotlinx.coroutines.withTimeout(10_000) { service.awaitWritten() } }
        assertTrue(service.lastSaveFailed)
        assertTrue(!service.lastSaveReason.isNullOrBlank())
      }
      finally {
        home.toFile().setWritable(true)
      }
      service.change { it.copy(welcomed = false) }
      kotlinx.coroutines.runBlocking { kotlinx.coroutines.withTimeout(10_000) { service.awaitWritten() } }
      assertFalse(service.lastSaveFailed)
      assertEquals(null, service.lastSaveReason)
    }
    finally {
      scope.cancel()
    }
  }

  @Test
  fun `the look for new versions of agents is on in an old file, and off stays off`() = withTempHome { home ->
    Files.writeString(home.resolve("settings.json"), """{"notify":{"finished":false}}""")
    assertTrue(J3Settings().also { it.load() }.values.value.agentVersionLook)
    Files.writeString(home.resolve("settings.json"), """{"agentVersionLook":false}""")
    assertFalse(J3Settings().also { it.load() }.values.value.agentVersionLook)
  }

  @Test
  fun `N111 - adapters come in the background with an old file, off stays off, and a no that cannot be read is one`() = withTempHome { home ->
    val file = home.resolve("settings.json")
    fun read() = J3Settings().also { it.load() }.values.value.adapterFetch
    assertTrue(read(), "no file")
    Files.writeString(file, """{"notify":{"finished":false}}""")
    assertTrue(read())
    J3Settings().also { it.load() }.updateAll { it.copy(adapterFetch = false) }
    assertFalse(read())
    J3Settings().also { it.load() }.updateAll { it.copy(adapterFetch = true) }
    assertTrue(read())
    for (value in listOf("null", "\"no\"", "0")) {
      Files.writeString(file, """{"adapterFetch":$value,"suggestNextMessage":true}""")
      assertEquals(false to true, J3Settings().also { it.load() }.values.value.let { it.adapterFetch to it.suggestNextMessage }, value)
    }
    Files.writeString(file, "{ this is not json")
    assertFalse(read())
    assertFalse(read(), "nor in the next run, when the file stands aside")
  }

  @Test
  fun `issue 18 - the look for new versions of j3 is on in an old file, and off stays off`() = withTempHome { home ->
    Files.writeString(home.resolve("settings.json"), """{"notify":{"finished":false}}""")
    assertTrue(J3Settings().also { it.load() }.values.value.j3VersionLook)
    Files.writeString(home.resolve("settings.json"), """{"j3VersionLook":false}""")
    assertFalse(J3Settings().also { it.load() }.values.value.j3VersionLook)
  }

  @Test
  fun `the Motion setting is saved and read back, and a settings file from before reads System`() = withTempHome { home ->
    Files.writeString(home.resolve("settings.json"), """{"welcomed":true}""")
    val settings = J3Settings().also { it.load() }
    assertEquals(j3.ui.kit.MotionSetting.SYSTEM, settings.values.value.motion)
    settings.updateAll { it.copy(motion = j3.ui.kit.MotionSetting.OFF) }
    assertEquals(j3.ui.kit.MotionSetting.OFF, J3Settings().also { it.load() }.values.value.motion)
    // A value this version does not know reads System.
    Files.writeString(home.resolve("settings.json"), """{"motion":"SOMETIMES"}""")
    assertEquals(j3.ui.kit.MotionSetting.SYSTEM, J3Settings().also { it.load() }.values.value.motion)
  }

  @Test
  fun `with a file that cannot be read, or of a newer j3, nothing is suggested in this run, as the user may have refused it`() = withTempHome { home ->
    for (text in listOf("{ this is not json", """{"version":99,"suggestNextMessage":false}""", """{"suggestNextMessage":"no way"}""")) for (moves in listOf(true, false)) {
      Files.writeString(home.resolve("settings.json"), text)
      val settings = J3Settings(keepAside = { if (moves) Files.delete(it) else throw java.io.IOException("no") }).also { it.load() }
      assertEquals(false, settings.values.value.suggestNextMessage, "$text moves=$moves")
      // All else is as in a first start, and a yes of the user's own is a yes.
      assertEquals(SettingsValues(suggestNextMessage = false, adapterFetch = "no way" in text), settings.values.value)
      settings.change { it.copy(suggestNextMessage = true) }
      assertEquals(true, settings.values.value.suggestNextMessage)
      Files.deleteIfExists(home.resolve("settings.json"))
    }
    // A first start has nothing that was refused, and a press before the file was read counts.
    assertEquals(true, J3Settings().also { it.load() }.values.value.suggestNextMessage)
    Files.writeString(home.resolve("settings.json"), "{ this is not json")
    assertEquals(true, J3Settings().also { it.change { now -> now.copy(suggestNextMessage = true, windowKeys = false) }; it.load() }.values.value.suggestNextMessage)
  }

  @Test
  fun `a no in a file that nobody could read holds in the next start too, also when nothing was saved in between`() = withTempHome { home ->
    Files.writeString(home.resolve("settings.json"), """{"version":99,"suggestNextMessage":false}""")
    assertEquals(false, J3Settings().also { it.load() }.values.value.suggestNextMessage)
    assertFalse(Files.exists(home.resolve("settings.json")))
    repeat(2) { assertEquals(false, J3Settings().also { it.load() }.values.value.suggestNextMessage) }
    // A yes on the page is kept: the file that is there says it.
    J3Settings().also { it.load() }.updateAll { it.copy(suggestNextMessage = true, welcomed = true) }
    assertEquals(true, J3Settings().also { it.load() }.values.value.suggestNextMessage)
  }

  @Test
  fun `a file that nobody can look at is no first start - nothing is suggested, and it is not written over`() = withTempHome { home ->
    val folder = Files.createDirectory(home.resolve("closed"))
    val file = folder.resolve("settings.json")
    val text = """{"version":1,"suggestNextMessage":false}"""
    Files.writeString(file, text)
    val open = Files.getPosixFilePermissions(folder)
    val settings = J3Settings(file)
    try {
      Files.setPosixFilePermissions(folder, emptySet())
      settings.load()
      assertEquals(false, settings.values.value.suggestNextMessage)
    }
    finally {
      Files.setPosixFilePermissions(folder, open)
    }
    settings.updateAll { it.copy(welcomed = true) }
    assertEquals(text, Files.readString(file))
  }

  @Test
  fun `a file that comes later and cannot be read is a no too, in this run and the next, but not to a yes given with it`() = withTempHome { home ->
    val file = home.resolve("settings.json")
    val newer = """{"version":99,"suggestNextMessage":false}"""
    for (moves in listOf(true, false)) for (yes in listOf(false, true)) {
      Files.writeString(file, if (yes) """{"version":1,"suggestNextMessage":false}""" else """{"version":1}""")
      val settings = J3Settings(keepAside = { if (moves) Files.delete(it) else throw java.io.IOException("no") }).also { it.load() }
      assertEquals(!yes, settings.values.value.suggestNextMessage)
      Files.writeString(file, newer)
      settings.updateAll { it.copy(welcomed = true, suggestNextMessage = true) }
      assertEquals(true to yes, settings.values.value.let { it.welcomed to it.suggestNextMessage }, "moves=$moves yes=$yes")
      if (moves) assertEquals(true to yes, J3Settings().also { it.load() }.values.value.let { it.welcomed to it.suggestNextMessage }, "next yes=$yes")
      else assertEquals(newer, Files.readString(file))
      Files.deleteIfExists(file)
    }
  }

  @Test
  fun `while nobody can look at the file nothing is written, and it is written again when it can be seen`() = withTempHome { home ->
    val folder = Files.createDirectory(home.resolve("closed"))
    val file = folder.resolve("settings.json")
    Files.writeString(file, """{"version":1,"suggestNextMessage":false,"other":1}""")
    val open = Files.getPosixFilePermissions(folder)
    val settings = J3Settings(file).also { it.load() }
    try {
      Files.setPosixFilePermissions(folder, emptySet())
      settings.change { it.copy(welcomed = true) }
      assertEquals(false, settings.save())
    }
    finally {
      Files.setPosixFilePermissions(folder, open)
    }
    settings.save()
    val text = Files.readString(file)
    assertTrue("\"other\"" in text, text)
    assertEquals(true to false, J3Settings(file).also { it.load() }.values.value.let { it.welcomed to it.suggestNextMessage })
  }

  @Test
  fun `a value of the suggestions that is there and is not true is a no, also when it comes into the file later`() = withTempHome { home ->
    val file = home.resolve("settings.json")
    for (value in listOf("null", "0", "\"true\"", "[]", "{}", "false")) {
      Files.writeString(file, """{"version":1,"welcomed":true,"suggestNextMessage":$value}""")
      val settings = J3Settings().also { it.load() }
      assertEquals(true to false, settings.values.value.let { it.welcomed to it.suggestNextMessage }, value)
      settings.updateAll { it.copy(suggestNextMessage = true) }
      assertEquals(true, J3Settings().also { it.load() }.values.value.suggestNextMessage, value)
      // Another j3, or the user, writes it while this one runs.
      Files.writeString(file, """{"version":1,"welcomed":true,"suggestNextMessage":$value}""")
      settings.updateAll { it.copy(windowKeys = !it.windowKeys) }
      assertEquals(false, settings.values.value.suggestNextMessage, "later $value")
    }
    Files.writeString(file, """{"version":1,"suggestNextMessage":true}""")
    assertEquals(true, J3Settings().also { it.load() }.values.value.suggestNextMessage)
    Files.writeString(file, """{"version":1}""")
    assertEquals(true, J3Settings().also { it.load() }.values.value.suggestNextMessage)
  }

  @Test
  fun `the one reviewer of an earlier j3 is not read and leaves the file at the next write`() = withTempHome { home ->
    val file = home.resolve("settings.json")
    Files.writeString(file, """{"version":1,"reviewerAgent":"codex","welcomed":true,"other":1}""")
    val settings = J3Settings().also { it.load() }
    assertEquals(SettingsValues(welcomed = true), settings.values.value)
    settings.updateAll { it.copy(windowKeys = !it.windowKeys) }
    val text = Files.readString(file)
    assertEquals(false to true, ("reviewerAgent" in text) to ("\"other\"" in text), text)
  }

  @Test
  fun `issue 108 - a failed save does not make a change of another j3 overwrite a newer one later`() = withTempHome { home ->
    val file = home.resolve("settings.json")
    val first = J3Settings(file).also { it.load() }
    val second = J3Settings(file).also { it.load() }
    // 1. The second j3 changes a setting, a nested setting and a custom agent, and writes them.
    val agentV1 = CustomAgent("custom:a", "Alpha", listOf("/bin/echo", "v1"))
    second.updateAll { it.copy(motion = j3.ui.kit.MotionSetting.OFF, notify = it.notify.copy(finished = false), customAgents = listOf(agentV1)) }
    // 2. The first j3 saves something of its own, and the write fails.
    first.change { it.copy(welcomed = true) }
    assertTrue(home.toFile().setWritable(false))
    try {
      var failed = false
      try { first.save() } catch (_: java.io.IOException) { failed = true }
      assertTrue(failed, "the write in a read-only folder must fail")
    }
    finally {
      home.toFile().setWritable(true)
    }
    // 3. The second j3 changes the same settings again.
    val agentV2 = agentV1.copy(name = "Beta", command = listOf("/bin/echo", "v2"))
    second.updateAll { it.copy(motion = j3.ui.kit.MotionSetting.ON, notify = it.notify.copy(finished = true), customAgents = listOf(agentV2)) }
    // 4. The first j3 saves once more: the newer values stay, and its own change is saved too.
    first.save()
    val saved = J3Settings(file).also { it.load() }.values.value
    assertEquals(j3.ui.kit.MotionSetting.ON to true, saved.motion to saved.welcomed)
    assertEquals(true, saved.notify.finished)
    assertEquals(listOf(agentV2), saved.customAgents)
    assertEquals(saved, first.values.value)
  }
}
