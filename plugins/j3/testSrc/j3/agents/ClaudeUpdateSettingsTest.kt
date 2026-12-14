package j3.agents

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class ClaudeUpdateSettingsTest {
  private val user = "/Users/me/.claude/settings.json"
  private val managed = "/Library/Application Support/ClaudeCode/managed-settings.json"

  @Test
  fun `with none of the files the channel is latest, from nothing`() {
    val got = claudeUpdates(emptyList(), emptyMap())
    assertEquals(Channel.LATEST, got.channel)
    assertNull(got.channelFrom)
    assertNull(got.minimum)
    assertNull(got.updatesOff)
    assertNull(got.autoUpdaterOff)
    assertFalse(got.unknownSwitch)
    assertTrue(got.unreadable.isEmpty())
  }

  @Test
  fun `the user's stable channel`() {
    val got = claudeUpdates(listOf(user to """{"autoUpdatesChannel":"stable"}"""), emptyMap())
    assertEquals(Channel.STABLE, got.channel)
    assertEquals(Found.File(user), got.channelFrom)
  }

  @Test
  fun `a managed channel wins over the user's`() {
    val got = claudeUpdates(listOf(user to """{"autoUpdatesChannel":"stable"}""", managed to """{"autoUpdatesChannel":"latest"}"""), emptyMap())
    assertEquals(Channel.LATEST, got.channel)
    assertEquals(Found.File(managed), got.channelFrom)
  }

  @Test
  fun `a channel word that j3 does not know makes the channel not known`() {
    assertNull(claudeUpdates(listOf(user to """{"autoUpdatesChannel":"nightly"}"""), emptyMap()).channel)
    assertNull(claudeUpdates(listOf(user to """{"autoUpdatesChannel":5}"""), emptyMap()).channel)
  }

  @Test
  fun `the managed folder's files come after the managed file, in the order of their names`() {
    val mac = managedFiles("Mac OS X") { listOf("2-b.json", "10-a.json", "notes.txt") }
    assertEquals(listOf(
      "/Library/Application Support/ClaudeCode/managed-settings.json",
      "/Library/Application Support/ClaudeCode/managed-settings.d/10-a.json",
      "/Library/Application Support/ClaudeCode/managed-settings.d/2-b.json",
    ), mac)
    assertEquals("/etc/claude-code/managed-settings.json", managedFiles("Linux") { emptyList() }.single())
    assertEquals("C:\\Program Files\\ClaudeCode\\managed-settings.d\\a.json", managedFiles("Windows 11") { listOf("a.json") }.last())
    val d = "/Library/Application Support/ClaudeCode/managed-settings.d/"
    val got = claudeUpdates(listOf(user to "{}", "${d}10-a.json" to """{"autoUpdatesChannel":"stable"}""", "${d}2-b.json" to """{"autoUpdatesChannel":"latest"}"""), emptyMap())
    assertEquals(Channel.LATEST, got.channel)
    assertEquals(Found.File("${d}2-b.json"), got.channelFrom)
  }

  @Test
  fun `the minimum is kept only when it is a version`() {
    val got = claudeUpdates(listOf(managed to """{"minimumVersion":"2.1.340"}"""), emptyMap())
    assertEquals("2.1.340", got.minimum)
    assertEquals(Found.File(managed), got.minimumFrom)
    assertNull(claudeUpdates(listOf(managed to """{"minimumVersion":"soon"}"""), emptyMap()).minimum)
    assertNull(claudeUpdates(listOf(managed to """{"minimumVersion":2}"""), emptyMap()).minimum)
  }

  @Test
  fun `a file that is not JSON is unreadable, and then the channel is not known`() {
    val got = claudeUpdates(listOf(user to "{not json", managed to null), emptyMap())
    assertEquals(listOf(user, managed), got.unreadable)
    assertNull(got.channel)
    assertEquals(listOf(user), claudeUpdates(listOf(user to "[1,2]"), emptyMap()).unreadable)
  }

  @Test
  fun `the switches come from a file's env and from the environment, the environment last`() {
    val off = claudeUpdates(listOf(user to """{"env":{"DISABLE_UPDATES":"1"}}"""), emptyMap())
    assertEquals(Found.File(user), off.updatesOff)
    val back = claudeUpdates(listOf(user to """{"env":{"DISABLE_UPDATES":"1"}}"""), mapOf("DISABLE_UPDATES" to "0"))
    assertNull(back.updatesOff)
    assertFalse(back.unknownSwitch)
    val env = claudeUpdates(emptyList(), mapOf("DISABLE_AUTOUPDATER" to "TRUE"))
    assertEquals(Found.Environment, env.autoUpdaterOff)
    assertNull(env.updatesOff)
    assertEquals(Found.File(managed), claudeUpdates(listOf(user to """{"env":{"DISABLE_AUTOUPDATER":"no"}}""", managed to """{"env":{"DISABLE_AUTOUPDATER":"yes"}}"""), emptyMap()).autoUpdaterOff)
    assertEquals(Found.File(user), claudeUpdates(listOf(user to """{"env":{"DISABLE_UPDATES":1}}"""), emptyMap()).updatesOff)
    assertNull(claudeUpdates(emptyList(), mapOf("DISABLE_UPDATES" to "")).updatesOff)
  }

  @Test
  fun `a switch value that is neither on nor off is not known`() {
    val got = claudeUpdates(emptyList(), mapOf("DISABLE_UPDATES" to "maybe"))
    assertTrue(got.unknownSwitch)
    assertNull(got.updatesOff)
    assertTrue(claudeUpdates(listOf(user to """{"env":{"DISABLE_AUTOUPDATER":"2"}}"""), emptyMap()).unknownSwitch)
  }

  @Test
  fun `nothing else of the files is kept`() {
    val got = claudeUpdates(listOf(user to """{"apiKeyHelper":"/bin/echo sk-ant-secret-1","env":{"ANTHROPIC_API_KEY":"sk-ant-secret-2","DISABLE_UPDATES":"sk-ant-secret-3"},"autoUpdatesChannel":"stable"}"""), mapOf("TOKEN" to "sk-ant-secret-4"))
    val said = got.toString()
    assertFalse("sk-ant" in said, said)
    assertFalse("apiKeyHelper" in said, said)
    assertFalse("ANTHROPIC_API_KEY" in said, said)
  }

  @Test
  fun `the files are read only when they are regular and small, and a link is followed`(@TempDir dir: Path) {
    val home = dir.resolve("home")
    Files.createDirectories(home.resolve(".claude"))
    val real = Files.writeString(dir.resolve("dotfiles-settings.json"), """{"autoUpdatesChannel":"stable"}""")
    Files.createSymbolicLink(home.resolve(".claude/settings.json"), real)
    val linked = readClaudeUpdates(home.toString(), emptyMap(), "Linux", managedDir = dir.resolve("managed").toString())
    assertEquals(Channel.STABLE, linked.channel)
    assertEquals(Found.File(home.resolve(".claude/settings.json").toString()), linked.channelFrom)

    val managed = Files.createDirectories(dir.resolve("managed"))
    Files.writeString(managed.resolve("managed-settings.json"), " ".repeat(1024 * 1024) + """{"autoUpdatesChannel":"latest"}""")
    val big = readClaudeUpdates(home.toString(), emptyMap(), "Linux", managedDir = managed.toString())
    assertEquals(listOf(managed.resolve("managed-settings.json").toString()), big.unreadable)
    assertNull(big.channel)

    Files.delete(managed.resolve("managed-settings.json"))
    Files.createDirectories(managed.resolve("managed-settings.json"))
    val folder = readClaudeUpdates(home.toString(), emptyMap(), "Linux", managedDir = managed.toString())
    assertEquals(listOf(managed.resolve("managed-settings.json").toString()), folder.unreadable)

    val none = readClaudeUpdates(dir.resolve("nobody").toString(), emptyMap(), "Linux", managedDir = dir.resolve("none").toString())
    assertEquals(Channel.LATEST, none.channel)
    assertTrue(none.unreadable.isEmpty())
  }

  @Test
  fun `CLAUDE_CONFIG_DIR moves the user's file, not the managed ones`(@TempDir dir: Path) {
    val config = Files.createDirectories(dir.resolve("config"))
    Files.writeString(config.resolve("settings.json"), """{"autoUpdatesChannel":"stable"}""")
    val got = readClaudeUpdates(dir.resolve("home").toString(), mapOf("CLAUDE_CONFIG_DIR" to config.toString()), "Linux", managedDir = dir.resolve("none").toString())
    assertEquals(Found.File(config.resolve("settings.json").toString()), got.channelFrom)
  }

  @Test
  fun `a folder that cannot be entered or listed is not known, never missing`(@TempDir dir: Path) {
    val home = dir.resolve("home")
    val claudeDir = Files.createDirectories(home.resolve(".claude"))
    Files.writeString(claudeDir.resolve("settings.json"), """{"env":{"DISABLE_UPDATES":"1"}}""")
    val managed = Files.createDirectories(dir.resolve("managed"))
    val parts = Files.createDirectories(managed.resolve("managed-settings.d"))
    Files.writeString(parts.resolve("a.json"), """{"env":{"DISABLE_UPDATES":"1"}}""")
    val closed = java.nio.file.attribute.PosixFilePermissions.fromString("---------")
    val open = java.nio.file.attribute.PosixFilePermissions.fromString("rwx------")
    try {
      Files.setPosixFilePermissions(claudeDir, closed)
      Files.setPosixFilePermissions(parts, closed)
      val got = readClaudeUpdates(home.toString(), emptyMap(), "Linux", managedDir = managed.toString())
      assertNull(got.channel)
      assertEquals(listOf(claudeDir.resolve("settings.json").toString(), parts.toString()), got.unreadable)
    }
    finally {
      Files.setPosixFilePermissions(claudeDir, open)
      Files.setPosixFilePermissions(parts, open)
    }
  }

  @Test
  fun `CLAUDE_CONFIG_DIR is taken as it is given`(@TempDir dir: Path) {
    val config = Files.createDirectories(dir.resolve("config"))
    Files.writeString(config.resolve("settings.json"), """{"autoUpdatesChannel":"stable"}""")
    val spaced = readClaudeUpdates(dir.resolve("home").toString(), mapOf("CLAUDE_CONFIG_DIR" to "$config "), "Linux", managedDir = dir.resolve("none").toString())
    assertNull(spaced.channelFrom)
    val relative = readClaudeUpdates(dir.resolve("home").toString(), mapOf("CLAUDE_CONFIG_DIR" to "rel/dir"), "Linux", managedDir = dir.resolve("none").toString())
    assertNull(relative.channel)
    assertEquals(listOf("rel/dir/settings.json"), relative.unreadable)
  }
}
