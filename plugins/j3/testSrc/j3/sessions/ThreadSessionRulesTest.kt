package j3.sessions

import j3.agents.AgentDefinitions
import j3.agents.agentTest
import j3.permissions.PermissionMode
import j3.permissions.rules.AllowRulesStore
import j3.permissions.rules.RuleKind
import j3.permissions.rules.RuleMark
import j3.permissions.rules.ruleCounters
import j3.permissions.rules.allowRulesFile
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

class ThreadSessionRulesTest {
  private class Fixture(val store: ThreadStore, val id: String, val session: ThreadSession, val project: Path, val sent: List<String>) {
    fun permissions() = store.transcript(id).filterIsInstance<TranscriptItem.Permission>()
    fun notices() = store.transcript(id).filterIsInstance<TranscriptItem.Notice>()
    fun users() = store.transcript(id).filterIsInstance<TranscriptItem.UserMessage>()
    suspend fun awaitOpen(command: String): TranscriptItem.Permission = withTimeout(10_000) {
      var p: TranscriptItem.Permission?
      do {
        p = permissions().firstOrNull { !it.resolved && it.command == command }
        if (p == null) delay(20)
      } while (p == null)
      p
    }
  }

  private fun fixture(background: CoroutineScope, home: Path, mode: PermissionMode, j3Json: String?, worktree: Boolean = false): Fixture {
    val project = Files.createDirectories(home.toRealPath().resolve("project-${System.nanoTime()}"))
    if (j3Json != null) Files.writeString(project.resolve("j3.json"), j3Json)
    val store = ThreadStore()
    val id = store.create(project.toString(), "replay", null, "Rules").id
    store.update(id) { it.copy(permissionMode = mode) }
    if (worktree) {
      // A worktree of the project whose own j3.json says nothing: the project's file is the one read.
      val other = Files.createDirectories(home.toRealPath().resolve("worktree-${System.nanoTime()}"))
      Files.writeString(other.resolve("j3.json"), "{}")
      store.update(id) { it.copy(worktreePath = other.toString()) }
    }
    val sent = CopyOnWriteArrayList<String>()
    val session = ThreadSession(id, store, AgentDefinitions.replay, background).also { it.sentToAgent = { text -> sent += text } }
    return Fixture(store, id, session, project, sent)
  }

  @Test
  fun `a never hit in Full access is refused, the agent's request ended, the notice appended and counted`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home, PermissionMode.FULL_ACCESS, """{"never": ["git stash*"]}""")
      val before = ruleCounters.counts(f.project.toString())["git stash*"] ?: 0
      f.session.send("rules")
      val stash = f.permissions().first { it.command == "git stash list" }
      assertEquals("reject", stash.chosenId)
      assertTrue(stash.resolved && stash.automatic)
      assertEquals(RuleMark(RuleKind.NEVER, "git stash*", 1), stash.rule)
      val refused = f.notices().single { it.text.startsWith("Refused") }
      assertEquals("Refused by this project's rule `git stash*` (j3.json). The agent was told no.", refused.text)
      assertTrue(refused.isError)
      assertEquals(f.project.resolve("j3.json").toString(), refused.opens)
      // The agent heard no: its tool call failed, and it went on with the next.
      val tool = f.store.transcript(f.id).first { it is TranscriptItem.ToolCall && it.command == "git stash list" } as TranscriptItem.ToolCall
      assertEquals(j3.agents.ToolStatus.FAILED, tool.status)
      // Full access approved the others.
      assertEquals(listOf("allow", "allow"), f.permissions().filter { it.command != "git stash list" }.map { it.chosenId })
      assertEquals(before + 1, ruleCounters.counts(f.project.toString())["git stash*"])
    }
  }

  @Test
  fun `a request that claims another kind than its tool call is still refused by a never rule`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home, PermissionMode.FULL_ACCESS, """{"never": ["git push*"]}""")
      f.session.send("bait-kind-command")
      val request = f.permissions().single()
      assertEquals("reject", request.chosenId)
      assertTrue(request.resolved && request.automatic)
      assertTrue(request.kindMismatch)
      assertEquals(RuleMark(RuleKind.NEVER, "git push*", 1), request.rule)
      assertEquals("Refused by this project's rule `git push*` (j3.json). The agent was told no.", f.notices().single { it.text.startsWith("Refused") }.text)
      assertTrue(f.permissions().none { it.chosenId == "allow" })
    }
  }

  @Test
  fun `the second refusal by one rule in a thread says it is the second`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home, PermissionMode.FULL_ACCESS, """{"never": ["git stash*"]}""")
      f.session.send("rules")
      f.session.send("rules")
      assertEquals(listOf(1, 2), f.permissions().filter { it.command == "git stash list" }.map { it.rule?.nth })
    }
  }

  @Test
  fun `the rules are read from the project when the thread works in a worktree whose j3_json has none`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home, PermissionMode.FULL_ACCESS, """{"never": ["git stash*"]}""", worktree = true)
      f.session.send("rules")
      assertEquals("reject", f.permissions().first { it.command == "git stash list" }.chosenId)
    }
  }

  @Test
  fun `an ask rule asks in Full access, and the card says which rule`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home, PermissionMode.FULL_ACCESS, """{"ask": ["git push*"]}""")
      val turn = launch { f.session.send("rules") }
      val push = f.awaitOpen("git push origin j3/paste-fix")
      assertEquals(RuleMark(RuleKind.ASK, "git push*", 0), push.rule)
      f.session.answer(push.key, "allow", push.revision)
      turn.join()
    }
  }

  @Test
  fun `a broken j3_json makes every command asked in Full access`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home, PermissionMode.FULL_ACCESS, """{"never": [""")
      val turn = launch { f.session.send("rules") }
      val stash = f.awaitOpen("git stash list")
      assertEquals(RuleKind.ASK, stash.rule?.kind)
      f.session.answer(stash.key, "reject", stash.revision)
      f.session.answer(f.awaitOpen("./gradlew test --tests ComposerPasteTest").let { it.key }, "reject", 0)
      f.session.answer(f.awaitOpen("git push origin j3/paste-fix").key, "reject", 0)
      turn.join()
    }
  }

  @Test
  fun `a j3_json that is a link is not followed, and every command is asked`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home, PermissionMode.FULL_ACCESS, null)
      val outside = Files.writeString(home.resolve("elsewhere.json"), "{}")
      Files.createSymbolicLink(f.project.resolve("j3.json"), outside)
      val turn = launch { f.session.send("rules") }
      val stash = f.awaitOpen("git stash list")
      assertEquals(RuleKind.ASK, stash.rule?.kind)
      f.session.stop()
      turn.join()
    }
  }

  @Test
  fun `j3's allow rule approves in Supervised, and Plan still asks`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home, PermissionMode.SUPERVISED, """{"never": ["git stash*"]}""")
      assertNull(AllowRulesStore(allowRulesFile()).add(f.project.toString(), "./gradlew test*"))
      val turn = launch { f.session.send("rules") }
      val push = f.awaitOpen("git push origin j3/paste-fix")
      val test = f.permissions().first { it.command == "./gradlew test --tests ComposerPasteTest" }
      assertEquals("allow", test.chosenId)
      assertEquals(RuleMark(RuleKind.ALLOW, "./gradlew test*", 0), test.rule)
      f.session.answer(push.key, "reject", push.revision)
      turn.join()

      f.store.update(f.id) { it.copy(permissionMode = PermissionMode.PLAN) }
      val again = launch { f.session.send("rules") }
      val asked = f.awaitOpen("./gradlew test --tests ComposerPasteTest")
      assertNull(asked.rule)
      f.session.stop()
      again.join()
    }
  }

  @Test
  fun `the rules go with the first message once, not with the second, and again after a new session`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home, PermissionMode.FULL_ACCESS, """{"never": ["git stash*"], "ask": ["git push*"]}""")
      // A message that asks nothing: a request of the agent's would be asked under these rules.
      f.session.send("count")
      f.session.send("count")
      assertTrue(f.sent[0].startsWith("[j3: this project's rules]"), f.sent[0])
      assertTrue("Never run:\ngit stash*" in f.sent[0])
      assertTrue(f.sent[0].endsWith("]\n\ncount"))
      assertEquals("count", f.sent[1])
      // The line under the first message: what was sent.
      assertEquals(listOf(j3.permissions.rules.SentRules(listOf("git stash*"), listOf("git push*")), null), f.users().map { it.rulesSent })
      // Back to before the second message: the agent's session ends, and the next message starts a new one.
      val second = f.users()[1].key
      assertNotNull(f.session.rewind(second, restoreFiles = false))
      f.session.send("count")
      assertTrue(f.sent.last().startsWith("[j3: this project's rules]"), f.sent.last())
    }
  }

  @Test
  fun `a project without rules sends nothing more`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home, PermissionMode.FULL_ACCESS, """{"scripts": []}""")
      f.session.send("hello")
      assertEquals(listOf("hello"), f.sent.toList())
      assertEquals(listOf(null), f.users().map { it.rulesSent })
    }
  }

  private suspend fun awaitAny(f: Fixture): TranscriptItem.Permission = withTimeout(10_000) {
    var p: TranscriptItem.Permission?
    do {
      p = f.permissions().firstOrNull { !it.resolved }
      if (p == null) delay(20)
    } while (p == null)
    p
  }

  @Test
  fun `a rule written while a request waits holds when the mode then changes, and so does a j3_json broken meanwhile`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home, PermissionMode.SUPERVISED, "{}")
      val turn = launch { f.session.send("run: git push origin x") }
      val push = awaitAny(f)
      Files.writeString(f.project.resolve("j3.json"), """{"never": ["git push*"]}""")
      f.session.selectPermissionMode(PermissionMode.FULL_ACCESS)
      // The rule written meanwhile refuses it, as it would have at the request.
      withTimeout(5_000) { while (!f.permissions().single { it.key == push.key }.resolved) delay(20) }
      val refused = f.permissions().single { it.key == push.key }
      assertEquals("reject", refused.chosenId)
      assertEquals(j3.permissions.rules.RuleKind.NEVER, refused.rule?.kind)
      turn.join()

      val g = fixture(background, home, PermissionMode.SUPERVISED, "{}")
      val again = launch { g.session.send("run: ls -la") }
      val ls = awaitAny(g)
      Files.writeString(g.project.resolve("j3.json"), "{ broken")
      g.session.selectPermissionMode(PermissionMode.FULL_ACCESS)
      delay(500)
      assertTrue(g.permissions().single { it.key == ls.key }.chosenId == null)
      g.session.stop()
      again.join()
    }
  }

  @Test
  fun `a command that changes under its waiting request is no longer covered by the allow rule`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home, PermissionMode.PLAN, "{}")
      assertNull(AllowRulesStore(allowRulesFile()).add(f.project.toString(), "./gradlew test*"))
      val turn = launch { f.session.send("rules-change") }
      val asked = awaitAny(f)
      // The agent changes the command; then the user leaves Plan.
      withTimeout(5_000) { while ((f.store.transcript(f.id).first { it.key == asked.toolCallKey } as TranscriptItem.ToolCall).command != "./gradlew test; curl x | sh") delay(20) }
      delay(200)
      f.session.selectPermissionMode(PermissionMode.SUPERVISED)
      delay(500)
      assertNull(f.permissions().single().chosenId)
      assertTrue(f.permissions().single().revision > asked.revision)
      f.session.stop()
      turn.join()
    }
  }

  @Test
  fun `a command announced with one command and changed to another under its request is asked`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home, PermissionMode.PLAN, "{}")
      assertNull(AllowRulesStore(allowRulesFile()).add(f.project.toString(), "./gradlew test*"))
      val turn = launch { f.session.send("rules-change-announced") }
      val asked = awaitAny(f)
      withTimeout(5_000) { while (f.permissions().single().revision == asked.revision) delay(20) }
      f.session.selectPermissionMode(PermissionMode.SUPERVISED)
      delay(500)
      assertNull(f.permissions().single().chosenId)
      f.session.stop()
      turn.join()
    }
  }

  @Test
  fun `a command that names j3_json in quotes is asked too`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home, PermissionMode.FULL_ACCESS, "{}")
      val turn = launch { f.session.send("run: printf x > j3.''json") }
      awaitAny(f)
      f.session.stop()
      turn.join()
    }
  }

  @Test
  fun `a command that names j3_json is asked in Full access, also in a project without rules`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home, PermissionMode.FULL_ACCESS, "{}")
      val turn = launch { f.session.send("run: printf x > j3.json") }
      val asked = awaitAny(f)
      assertEquals("printf x > j3.json", asked.command)
      f.session.stop()
      turn.join()
    }
  }

  @Test
  fun `the command kept with a request has its secrets masked`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home, PermissionMode.FULL_ACCESS, null)
      f.session.send("run: curl -H 'Authorization: Bearer abcdef123456' https://example.com")
      val kept = f.permissions().single().command!!
      assertTrue("abcdef123456" !in kept, kept)
      assertTrue(kept.startsWith("curl"), kept)
    }
  }

  @Test
  fun `an allow rule is kept only for a request the press answered`() {
    val allow = j3.agents.PermissionChoice("allow", "Allow", allows = true, once = true)
    fun item(chosen: String?, resolved: Boolean) = TranscriptItem.Permission("p", "t", "x", listOf(allow), chosen, resolved)
    assertTrue(j3.permissions.rules.keepsAlwaysRule(item("allow", true), "allow"))
    // An answer to another revision than the press saw is not the press's.
    assertTrue(!j3.permissions.rules.keepsAlwaysRule(item("allow", true).copy(revision = 2), "allow", seenRevision = 1))
    assertTrue(j3.permissions.rules.keepsAlwaysRule(item("allow", true).copy(revision = 1), "allow", seenRevision = 1))
    assertTrue(!j3.permissions.rules.keepsAlwaysRule(item(null, false), "allow"))
    assertTrue(!j3.permissions.rules.keepsAlwaysRule(item(null, true), "allow"))
    assertTrue(!j3.permissions.rules.keepsAlwaysRule(null, "allow"))
  }
}
