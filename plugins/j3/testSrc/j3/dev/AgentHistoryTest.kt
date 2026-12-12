package j3.dev

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions

class AgentHistoryTest {
  @Test
  fun `a file that appears deep in a tree, or grows, is history that the session left`(@TempDir dir: Path) {
    val tree = dir.resolve("projects")
    Files.createDirectories(tree.resolve("a/b"))
    Files.writeString(tree.resolve("a/b/old.jsonl"), "one\n")
    val places = listOf(HistoryPlace.Tree(tree))
    val before = lookAt(places, emptyList())
    Files.writeString(tree.resolve("a/b/new.jsonl"), "x")
    Files.writeString(tree.resolve("a/b/old.jsonl"), "one\ntwo\n")
    val verdict = historyLeft(before, lookAt(places, emptyList()))
    assertFalse(verdict.clean)
    assertEquals(listOf("added ${tree.resolve("a/b/new.jsonl")}", "changed ${tree.resolve("a/b/old.jsonl")}"), verdict.left)
  }

  @Test
  fun `a folder that cannot be read fails the check and is not taken as empty`(@TempDir dir: Path) {
    val tree = dir.resolve("sessions")
    Files.createDirectories(tree.resolve("inner"))
    Files.writeString(tree.resolve("inner/f"), "x")
    Files.setPosixFilePermissions(tree.resolve("inner"), PosixFilePermissions.fromString("---------"))
    try {
      val places = listOf(HistoryPlace.Tree(tree))
      val look = lookAt(places, emptyList())
      assertEquals(listOf(tree.resolve("inner").toString()), look.unread)
      val verdict = historyLeft(look, look)
      assertFalse(verdict.clean)
      assertTrue(verdict.left.isEmpty())
    }
    finally {
      Files.setPosixFilePermissions(tree.resolve("inner"), PosixFilePermissions.fromString("rwx------"))
    }
  }

  @Test
  fun `a place under a folder that cannot be searched fails the check and is not taken as absent`(@TempDir dir: Path) {
    val locked = dir.resolve("locked")
    Files.createDirectories(locked.resolve("projects"))
    Files.createDirectories(locked.resolve("named"))
    Files.writeString(locked.resolve("history.jsonl"), "x")
    val places = listOf(HistoryPlace.Tree(locked.resolve("projects")), HistoryPlace.Shared(locked.resolve("history.jsonl")), HistoryPlace.Named(locked.resolve("named")))
    Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("---------"))
    try {
      val look = lookAt(places, listOf("abc-session"))
      assertEquals(places.map { (it as? HistoryPlace.Tree)?.path ?: (it as? HistoryPlace.Shared)?.path ?: (it as HistoryPlace.Named).path }.map { it.toString() }, look.unread)
      assertFalse(historyLeft(look, look).clean)
    }
    finally {
      Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("rwx------"))
    }
  }

  @Test
  fun `a place that is not there is no file, and its coming is history`(@TempDir dir: Path) {
    val tree = dir.resolve("absent")
    val places = listOf(HistoryPlace.Tree(tree), HistoryPlace.Shared(dir.resolve("history.jsonl")))
    val before = lookAt(places, listOf("/the/folder"))
    assertTrue(before.unread.isEmpty())
    assertTrue(historyLeft(before, lookAt(places, listOf("/the/folder"))).clean)
    Files.createDirectories(tree)
    Files.writeString(tree.resolve("s.jsonl"), "x")
    assertEquals(listOf("added ${tree.resolve("s.jsonl")}"), historyLeft(before, lookAt(places, listOf("/the/folder"))).left)
  }

  @Test
  fun `a shared file that others write is history only when it names the session or the folder more often`(@TempDir dir: Path) {
    val shared = dir.resolve("history.jsonl")
    Files.writeString(shared, "{\"cwd\":\"/the/folder\"}\n")
    val places = listOf(HistoryPlace.Shared(shared))
    val before = lookAt(places, listOf("/the/folder"))
    assertEquals(1, before.counts["$shared /the/folder"])
    // Another session of the user writes to it: not this session's history.
    Files.writeString(shared, "{\"cwd\":\"/the/folder\"}\n{\"cwd\":\"/elsewhere\"}\n")
    assertTrue(historyLeft(before, lookAt(places, listOf("/the/folder", "0a1b-session"))).clean)
    Files.writeString(shared, "{\"cwd\":\"/the/folder\"}\n{\"cwd\":\"/elsewhere\"}\n{\"session\":\"0a1b-session\"}\n")
    assertEquals(listOf("$shared names 0a1b-session 1 times, before 0"), historyLeft(before, lookAt(places, listOf("/the/folder", "0a1b-session"))).left)
  }

  @Test
  fun `a marker is found across the edge of two chunks, and each time it stands there`(@TempDir dir: Path) {
    val file = dir.resolve("big.sqlite")
    val marker = "0193-abcd-session"
    val text = "y".repeat(HISTORY_CHUNK - 5) + marker + "z".repeat(HISTORY_CHUNK) + marker + marker
    Files.writeString(file, text)
    assertEquals(3, countIn(file, marker.toByteArray()))
  }

  @Test
  fun `a command that lists the agent's conversations is history when its list changes, and fails when it fails`(@TempDir dir: Path) {
    val listed = dir.resolve("list.txt")
    Files.writeString(listed, "Saved conversations: 2\nid-1\nid-2\n")
    val place = HistoryPlace.Command("conversations", listOf("cat", listed.toString()), dir)
    val before = lookAt(listOf(place), emptyList())
    assertTrue(before.unread.isEmpty())
    Files.writeString(listed, "Saved conversations: 3\nid-1\nid-2\nnew-session\n")
    assertEquals(listOf("changed conversations", "conversations names new-session 1 times, before 0"), historyLeft(before, lookAt(listOf(place), listOf("new-session"))).left)
    val failing = HistoryPlace.Command("conversations", listOf("cat", dir.resolve("none").toString()), dir)
    assertEquals(listOf("conversations"), lookAt(listOf(failing), emptyList()).unread)
  }

  @Test
  fun `a folder that other sessions fill is history only when an entry is named after the session`(@TempDir dir: Path) {
    val folder = dir.resolve("session-env")
    Files.createDirectories(folder.resolve("other-1"))
    val place = HistoryPlace.Named(folder)
    val before = lookAt(listOf(place), emptyList())
    Files.createDirectories(folder.resolve("other-2"))
    assertTrue(historyLeft(before, lookAt(listOf(place), listOf("abc-session"))).clean)
    Files.writeString(folder.resolve("rollout-2026-abc-session.jsonl"), "x")
    assertEquals(listOf("$folder names abc-session 1 times, before 0"), historyLeft(before, lookAt(listOf(place), listOf("abc-session"))).left)
    Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("---------"))
    try {
      assertEquals(listOf(folder.toString()), lookAt(listOf(place), listOf("abc-session")).unread)
    }
    finally {
      Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwx------"))
    }
  }

  @Test
  fun `a database of Codex that the session makes is among the places looked at after it`(@TempDir dir: Path) {
    val codex = Files.createDirectories(dir.resolve(".codex"))
    Files.writeString(codex.resolve("state_5.sqlite"), "x")
    val before = historyPlaces("codex", "/the/folder", dir, emptyMap())
    Files.writeString(codex.resolve("state_6.sqlite-wal"), "abc-session")
    val after = historyPlaces("codex", "/the/folder", dir, emptyMap())
    val places = (before + after).distinct()
    assertTrue(HistoryPlace.Shared(codex.resolve("state_6.sqlite-wal")) in places)
    val verdict = historyLeft(lookAt(before, listOf("abc-session")), lookAt(places, listOf("abc-session")))
    assertEquals(listOf("${codex.resolve("state_6.sqlite-wal")} names abc-session 1 times, before 0"), verdict.left)
  }
}
