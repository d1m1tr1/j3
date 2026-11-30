package j3.threads

import j3.withTempHome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** "Run this yourself": a command the user runs with one press and sends the result of with a second. */
class RunYourselfTest {
  private val offered = RunYourself.Offered("git push origin j3/fix-paste", "/w", "The agent may not push; it asks you to.")

  @Test
  fun `nothing runs without the press, and nothing is sent without the second`() {
    val running = next(offered, RunEvent.Run(1_000))
    assertEquals(RunYourself.Running(1_000), running)
    // A second press while it runs changes nothing: there is one run.
    assertEquals(running, next(running, RunEvent.Run(2_000)))
    val ended = next(running, RunEvent.Finished(0, "done"))
    assertEquals(RunYourself.Ended(0, "done"), ended)
    assertEquals(RunYourself.Sent, next(ended, RunEvent.Send))
    // Only a result is sent: not an offer, and not a run that has not ended.
    assertEquals(offered, next(offered, RunEvent.Send))
    assertEquals(running, next(running, RunEvent.Send))
    // An end that nobody ran is none.
    assertEquals(offered, next(offered, RunEvent.Finished(0, "x")))
  }

  @Test
  fun `Dismiss ends the card, a failed run can be run again, and what is sent or dismissed stays so`() {
    assertEquals(RunYourself.Dismissed, next(offered, RunEvent.Dismiss))
    val failed = RunYourself.Ended(128, "fatal")
    assertEquals(RunYourself.Dismissed, next(failed, RunEvent.Dismiss))
    assertEquals(RunYourself.Running(5), next(failed, RunEvent.Run(5)))
    // A run is not dismissed away: it is in a terminal, and its end is still to be shown.
    assertEquals(RunYourself.Running(1), next(RunYourself.Running(1), RunEvent.Dismiss))
    for (event in listOf(RunEvent.Run(1), RunEvent.Finished(0, ""), RunEvent.Send, RunEvent.Dismiss, RunEvent.Restarted, RunEvent.NotStarted)) {
      assertEquals(RunYourself.Sent, next(RunYourself.Sent, event))
      assertEquals(RunYourself.Dismissed, next(RunYourself.Dismissed, event))
    }
  }

  @Test
  fun `a run that was going when the app stopped has ended with an exit nobody knows, and a terminal that did not start leaves the offer`() {
    assertEquals(RunYourself.Ended(null, ""), next(RunYourself.Running(1), RunEvent.Restarted))
    assertEquals(offered, next(offered, RunEvent.Restarted))
    assertEquals(RunYourself.Ended(0, "t"), next(RunYourself.Ended(0, "t"), RunEvent.Restarted))
    assertEquals("exit unknown" to "exit 128", exitWords(null) to exitWords(128))
    // Not started: the folder was refused. The card is as it was before the press.
    assertEquals(RunYourself.Offered("c", "/w", "why"), next(RunYourself.Running(1), RunEvent.NotStarted, RunYourself.Offered("c", "/w", "why")))
    // A result that the thread did not take is a result still: it can be sent again.
    assertEquals(RunYourself.Ended(1, "t"), next(RunYourself.Sent, RunEvent.NotSent(1, "t")))
    assertEquals(RunYourself.Running(1), next(RunYourself.Running(1), RunEvent.NotSent(1, "t")))
  }

  @Test
  fun `the last twenty lines are kept, without colour codes, 2000 characters at most, and with nothing that reads as a credential`() {
    val lines = (1..30).joinToString("\n") { "line $it" }
    assertEquals((11..30).joinToString("\n") { "line $it" }, runTail(lines))
    assertEquals("To github.com:example/j3.git\n * [new branch]      j3/fix-paste -> j3/fix-paste", runTail("\u001B[32mTo github.com:example/j3.git\u001B[0m\r\n * [new branch]      j3/fix-paste -> j3/fix-paste\n\n\n"))
    val long = runTail("x".repeat(5_000) + "\nlast")
    assertTrue(long.length <= 2_000 && long.endsWith("last"), "${long.length}")
    assertFalse("s3cr3t-value" in runTail("remote: https://user:s3cr3t-value@example.com/repo.git denied"))
    assertEquals("", runTail(""))
    assertEquals("a b", runTail("a\u001B]0;title\u0007 b"))
    // Colours written with colons are no text either.
    assertEquals("hello", runTail("\u001B[38:2:255:0:0mhello\u001B[m"))
    // A credential whose label is on the line before it, also a line that is not among the last twenty.
    assertFalse("s3cr3t-value" in runTail("password=\"first\ns3cr3t-value\""), runTail("password=\"first\ns3cr3t-value\""))
    assertFalse("s3cr3t-value" in runTail("password=\"first\n" + (1..25).joinToString("\n") { "part $it" } + "\ns3cr3t-value\" done"))
  }

  @Test
  fun `a credential in quotes is taken out up to its closing quote, whatever its name is written like and wherever it began`() {
    fun hidden(output: String, kept: String? = null) {
      val tail = runTail(output)
      assertFalse("s3cr3t-value" in tail, tail)
      if (kept != null) assertTrue(kept in tail, tail)
    }
    // The name of a field in quotes of its own, as JSON writes it, with a value that goes on over lines.
    hidden("{\"password\": \"first\ns3cr3t-value\", \"user\": \"me\"}", kept = "user")
    hidden("{'api_key' : 'first\ns3cr3t-value'}")
    // A quote with a backslash before it does not close the value: on the line of the name, and on a later one.
    hidden("password=\"ab\\\" s3cr3t-value\" and more", kept = "and more")
    hidden("token='x\ny\\' s3cr3t-value' done", kept = "done")
    // A value that began more lines before the end than any number j3 could pick.
    hidden("secret: \"begin\n" + (1..300).joinToString("\n") { "part $it" } + "\ns3cr3t-value\" over", kept = "over")
    // A value that is never closed is taken out with the lines that go on after it.
    assertEquals("out\npassword=\"…\n…\n…", runTail("out\npassword=\"begin\ns3cr3t-value\nmore"))
    // It ends before a line that reads as a new field, `name: value` or `name=value`: what comes from there on is shown.
    assertEquals("password=\"…\n…\nstatus: ok\nexit=1\ndone", runTail("password=\"begin\ns3cr3t-value\nstatus: ok\nexit=1\ndone"))
    // Only a value that nothing closes ends so. One whose quote closes further on is taken out up to that quote, also over a line that reads as a field.
    hidden("password=\"begin\nregion: s3cr3t-value\nend\" over", kept = "over")
    hidden("token: 'a\nkey=s3cr3t-value\nb' done", kept = "done")
    // A quote that nothing closed does not take the opening quote of a later credential for its end.
    hidden("token: \"was never closed\npassword=\"begin\ns3cr3t-value\nend\" over", kept = "over")
    // Inside a value nothing but its own closing quote ends it: not a credential that is named in it with quotes of the other kind.
    assertEquals("password=\"…\n…\n…\n…", runTail("password=\"begin\ntoken='inner'\ns3cr3t-value\nend\""))
    hidden("password=\"begin\ntoken='inner'\ns3cr3t-value\nend\" over", kept = "over")
    hidden("secret: 'begin\n\"api_key\": \"inner\",\ns3cr3t-value\nend' over", kept = "over")
    hidden("password=\"begin\ntoken:\n'inner'\ns3cr3t-value\nend\" over", kept = "over")
    // A credential named in it with a quote of its own kind ends it and begins the next, with nothing shown between them.
    assertEquals("password=\"…\n…\n…\n… over", runTail("password=\"begin\ntoken=\"inner\ns3cr3t-value\nend\" over"))
    hidden("password=\"begin\nx token=\"inner\" key=\"s3cr3t-value\nend\" over", kept = "over")
    // The same when the name of that credential ends a line and its quote begins the next.
    assertEquals("token: \"…\n…\n…\n…\n… over", runTail("token: \"was never closed\npassword=\n\"begin\ns3cr3t-value\nend\" over"))
    hidden("token: \"was never closed\nthe api_key :\n  \"begin\ns3cr3t-value\nend\" over", kept = "over")
    // With no closing quote of its kind anywhere after, a value still ends before a line that reads as a new field, also one that names a credential.
    assertEquals("password=\"…\n…\ntoken='…'\ndone", runTail("password=\"begin\ns3cr3t-value\ntoken='inner'\ndone"))
    // A quote that nothing closes, above the lines that are kept, does not blank them.
    val steps = (1..30).joinToString("\n") { "step$it: done" }
    assertEquals((11..30).joinToString("\n") { "step$it: done" }, runTail("the token: 'was never closed\n$steps"))
    // A line of a value that ends in `=`, as a key written in lines does, is no field: it stays out.
    hidden("secret: \"begin\nQUJD=\ns3cr3t-value==\nQUJDQUJD=\" over", kept = "over")
    // The value in quotes begins on the line after its name.
    hidden("{\"password\":\n  \"s3cr3t-value\", \"user\": \"me\"}", kept = "user")
    hidden("token =\n'first\ns3cr3t-value' done", kept = "done")
    // Every name that says credential where one line is looked at says so here, also with a dot in it.
    hidden("\"credential\": \"first\ns3cr3t-value\" done", kept = "done")
    hidden("session.cookie = 'first\ns3cr3t-value'")
    hidden("password.value: \"first\ns3cr3t-value\"")
    // What is no credential stays as it is, with its quotes.
    assertEquals("name=\"a b\" said 'so'", runTail("name=\"a b\" said 'so'"))
  }

  @Test
  fun `a run whose terminal was closed stops, with nothing to press, until its process is gone`() = withTempHome {
    // The terminal is closed while the command runs: the card stops. No press starts a second run or sends anything.
    val stopping = next(RunYourself.Running(1_000), RunEvent.Closing)
    assertEquals(RunYourself.Stopping(1_000), stopping)
    for (press in listOf(RunEvent.Run(2_000), RunEvent.Send, RunEvent.Dismiss, RunEvent.Closing, RunEvent.NotStarted)) assertEquals(stopping, next(stopping, press))
    assertFalse(j3.ui.chat.runAgainOffered(stopping))
    assertEquals("Stopping…", j3.ui.chat.RUN_STOPPING)
    // The process is gone: the card has ended, and `Run again` is there.
    assertEquals(RunYourself.Ended(143, "out"), next(stopping, RunEvent.Finished(143, "out")))
    assertTrue(j3.ui.chat.runAgainOffered(next(stopping, RunEvent.Finished(null, ""))))
    // A terminal closed at any other moment changes nothing.
    for (state in listOf(RunYourself.Offered("c", "/f", "w"), RunYourself.Ended(0, ""), RunYourself.Sent, RunYourself.Dismissed)) assertEquals(state, next(state, RunEvent.Closing))
    // Kept in the log of the thread, with the time the run began; an app that is started again finds no process of its own.
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "T").id
    val cards = RunYourselfCards(store)
    val key = cards.offer(id, "sleep 30", "/repo", "why")!!
    fun item(of: ThreadStore = store) = of.transcript(id).filterIsInstance<TranscriptItem.RunYourself>().single { it.key == key }
    cards.apply(id, key, RunEvent.Run(1_000))
    assertTrue(cards.apply(id, key, RunEvent.Closing))
    assertEquals(RunYourself.Stopping(1_000) to 1, runState(item()) to item().run)
    assertNull(cards.takeForSend(id, key, 1))
    cards.settleStale(id)
    assertEquals(RunYourself.Stopping(1_000), runState(item()))
    store.flushAll()
    val later = ThreadStore()
    RunYourselfCards(later).settleStale(id)
    assertEquals(RunYourself.Ended(null, ""), runState(item(later)))
    assertTrue(cards.apply(id, key, RunEvent.Finished(143, ""), now = 4_000))
    assertEquals(RunYourself.Ended(143, "") to 3L, runState(item()) to item().seconds)
  }

  @Test
  fun `the message says the command, the folder, the exit code and the last lines`() {
    assertEquals(
      "I ran this myself in /w:\n\ngit push origin j3/fix-paste\n\nExit code: 0\nLast lines of the output:\n\nTo github.com:example/j3.git",
      runResultMessage("git push origin j3/fix-paste", "/w", 0, "To github.com:example/j3.git"),
    )
    assertEquals("I ran this myself in /w:\n\nmake\n\nExit code: unknown\nIt printed nothing that j3 kept.", runResultMessage("make", "/w", null, ""))
  }

  @Test
  fun `a card is offered for a step the agent may never take, and not for one the user or a rule declined`() {
    assertTrue(offersRunYourself(Refusal.NEVER_RULE))
    assertFalse(offersRunYourself(Refusal.DECLINED_BY_USER))
    assertFalse(offersRunYourself(Refusal.DECLINED_BY_RULE))
    // A command is one that can be shown and run as it is.
    assertEquals("git push", runnableCommand("  git push \n"))
    assertNull(runnableCommand(" "))
    assertNull(runnableCommand("a\u0000b"))
    assertNull(runnableCommand("x".repeat(5_000)))
    assertNull(runnableCommand("echo a\u202Eb"))
  }

  @Test
  fun `the card and its state are kept in the thread's own log, and a run of an app that stopped is ended there`() = withTempHome {
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "T").id
    val cards = RunYourselfCards(store)
    val key = cards.offer(id, "echo j3", "/repo", "The agent asks you to.")!!
    assertNull(cards.offer(id, " ", "/repo", "why"))
    fun item() = store.transcript(id).filterIsInstance<TranscriptItem.RunYourself>().single { it.key == key }
    assertEquals(RunYourself.Offered("echo j3", "/repo", "The agent asks you to."), runState(item()))
    assertTrue(cards.apply(id, key, RunEvent.Run(1_000)))
    // While it runs a second press is no run.
    assertFalse(cards.apply(id, key, RunEvent.Run(2_000)))
    assertEquals(RunYourself.Running(1_000), runState(item()))
    // Read again by another run of the app: the run is not this app's, and has ended with an exit nobody knows.
    store.flushAll()
    val later = ThreadStore()
    val laterCards = RunYourselfCards(later)
    laterCards.settleStale(id)
    val kept = later.transcript(id).filterIsInstance<TranscriptItem.RunYourself>().single()
    assertEquals(RunYourself.Ended(null, ""), runState(kept))
    assertEquals("echo j3" to "/repo", kept.command to kept.folder)
    // In the app that runs it, it is not stale.
    cards.settleStale(id)
    assertEquals(RunYourself.Running(1_000), runState(item()))
    assertTrue(cards.apply(id, key, RunEvent.Finished(0, "j3"), now = 8_000))
    assertEquals(RunYourself.Ended(0, "j3") to 7L, runState(item()) to item().seconds)
    assertTrue(cards.apply(id, key, RunEvent.Send))
    assertEquals(RunYourself.Sent, runState(item()))
    assertFalse(cards.apply(id, key, RunEvent.Run(9_000)))
    assertFalse(cards.apply(id, "no-such-card", RunEvent.Dismiss))
  }

  @Test
  fun `Send result sends the run it saw, marked as sent in the same step, and no other`() = withTempHome {
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "T").id
    val cards = RunYourselfCards(store)
    val key = cards.offer(id, "echo j3", "/repo", "why")!!
    fun item() = store.transcript(id).filterIsInstance<TranscriptItem.RunYourself>().single { it.key == key }
    assertEquals(0, item().run)
    // Nothing ran: nothing is sent.
    assertNull(cards.takeForSend(id, key, 0))
    cards.apply(id, key, RunEvent.Run(1_000))
    assertEquals(1, item().run)
    assertNull(cards.takeForSend(id, key, 1))
    cards.apply(id, key, RunEvent.Finished(1, "first"))
    // The user looks at run 1. `Run again` is pressed, and that run ends, before the press of `Send result` arrives.
    cards.apply(id, key, RunEvent.Run(2_000))
    cards.apply(id, key, RunEvent.Finished(0, "second"))
    assertEquals(2, item().run)
    assertNull(cards.takeForSend(id, key, 1))
    // Nothing was sent, and the card shows the new result.
    assertEquals(RunYourself.Ended(0, "second"), runState(item()))
    // The press on what is shown takes that result and no other, once.
    assertEquals(RunResult("echo j3", "/repo", 0, "second", 2), cards.takeForSend(id, key, 2))
    assertEquals(RunYourself.Sent, runState(item()))
    assertNull(cards.takeForSend(id, key, 2))
    // The thread did not take the message: the same result is there again, under the same number.
    assertTrue(cards.apply(id, key, RunEvent.NotSent(0, "second")))
    assertEquals(RunYourself.Ended(0, "second") to 2, runState(item()) to item().run)
    assertNull(cards.takeForSend(id, "no-such-card", 2))
    // The result is taken again and waits in the queue behind a turn. The message that carries it leaves the queue
    // by the user's hand: the card has its result again, whichever tab the queue was shown in. Once.
    assertEquals(2, cards.takeForSend(id, key, 2)?.run)
    assertFalse(cards.leftQueue(id, "no-such-card", 2))
    assertFalse(cards.leftQueue("no-such-thread", key, 2))
    // A message that carried the result of an earlier run of the card is not the one that waits.
    assertFalse(cards.leftQueue(id, key, 1))
    assertEquals(RunYourself.Sent, runState(item()))
    assertTrue(cards.leftQueue(id, key, 2))
    assertEquals(RunYourself.Ended(0, "second"), runState(item()))
    assertFalse(cards.leftQueue(id, key, 2))
    // Two cards with the same command and the same result, both taken. The message of the first leaves the queue:
    // that card has its result again, and the other, whose message reads the same, stays as sent.
    val one = cards.offer(id, "echo same", "/repo", "why")!!
    val two = cards.offer(id, "echo same", "/repo", "why")!!
    for (card in listOf(one, two)) {
      cards.apply(id, card, RunEvent.Run(1))
      cards.apply(id, card, RunEvent.Finished(0, "same"))
      assertEquals(1, cards.takeForSend(id, card, 1)?.run)
    }
    assertTrue(cards.leftQueue(id, one, 1))
    fun stateOf(card: String) = runState(store.transcript(id).filterIsInstance<TranscriptItem.RunYourself>().last { it.key == card })
    assertEquals(RunYourself.Ended(0, "same") to RunYourself.Sent, stateOf(one) to stateOf(two))
    // A card that is not marked as sent has nothing to get back.
    assertFalse(cards.leftQueue(id, one, 1))
  }

  @Test
  fun `the tab of a command is named after its first word`() {
    assertEquals("▶ git", j3.ui.panel.runTabName("git push origin j3/fix"))
    assertEquals("▶ dev-app.sh", j3.ui.panel.runTabName("tools/dev-app.sh frame"))
    // What the card says.
    assertEquals("· 0:07", j3.ui.chat.runTime(7))
    assertNull(j3.ui.chat.runTime(null))
    assertTrue(j3.ui.chat.runAgainOffered(RunYourself.Ended(128, "")) && j3.ui.chat.runAgainOffered(RunYourself.Ended(null, "")))
    assertFalse(j3.ui.chat.runAgainOffered(RunYourself.Ended(0, "")) || j3.ui.chat.runAgainOffered(offered))
    assertEquals("Result sent · exit 0 · ", j3.ui.chat.sentLine(0))
    // A run that failed has its buttons in its head, as the board draws it: one that ended well has them under its lines.
    assertTrue(j3.ui.chat.runButtonsInHead(RunYourself.Ended(128, "fatal")) && j3.ui.chat.runButtonsInHead(RunYourself.Ended(null, "")))
    assertFalse(j3.ui.chat.runButtonsInHead(RunYourself.Ended(0, "ok")) || j3.ui.chat.runButtonsInHead(offered))
  }

  @Test
  fun `a result that still waited in the queue when the app stopped is a result again at the next start, and one the agent got stays sent`() = withTempHome {
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "T").id
    val cards = RunYourselfCards(store)
    fun item(key: String) = store.transcript(id).filterIsInstance<TranscriptItem.RunYourself>().last { it.key == key }
    val waiting = cards.offer(id, "echo one", "/repo", "why")!!
    val handed = cards.offer(id, "echo two", "/repo", "why")!!
    for (card in listOf(waiting, handed)) {
      cards.apply(id, card, RunEvent.Run(1_000))
      cards.apply(id, card, RunEvent.Finished(3, "tail of $card"), now = 5_000)
      assertEquals(1, cards.takeForSend(id, card, 1)?.run)
      // Shown as sent from the press on, as before.
      assertEquals(RunYourself.Sent, runState(item(card)))
    }
    // The message of the second reached the agent. The first still waits behind a turn: the queue is kept in memory only.
    assertTrue(cards.handedToAgent(id, handed, 1))
    // Written down at once, not with the next line of the conversation: an app that stops right after does not offer the result again.
    ThreadStore().let { fromDisk ->
      RunYourselfCards(fromDisk).settleStale(id)
      assertEquals(RunYourself.Sent, runState(fromDisk.transcript(id).filterIsInstance<TranscriptItem.RunYourself>().last { it.key == handed }))
    }
    assertFalse(cards.handedToAgent(id, handed, 1))
    assertFalse(cards.handedToAgent(id, handed, 7))
    // While this run of the app holds the message, the card stays as it is.
    cards.settleStale(id)
    assertEquals(RunYourself.Sent to RunYourself.Sent, runState(item(waiting)) to runState(item(handed)))
    // The app stops and starts: the message that waited is gone, and its card has its result again, to send or dismiss.
    RunYourselfCards(store).settleStale(id)
    assertEquals(RunYourself.Ended(3, "tail of $waiting"), runState(item(waiting)))
    assertEquals(1 to 4L, item(waiting).run to item(waiting).seconds)
    assertEquals(RunYourself.Sent, runState(item(handed)))
    // It can be sent again, once.
    assertEquals(RunResult("echo one", "/repo", 3, "tail of $waiting", 1), RunYourselfCards(store).takeForSend(id, waiting, 1))
    // A message that left the queue by the user's hand gives the result back as before, and nothing is settled twice.
    val third = cards.offer(id, "echo three", "/repo", "why")!!
    cards.apply(id, third, RunEvent.Run(1))
    cards.apply(id, third, RunEvent.Finished(0, "t"))
    cards.takeForSend(id, third, 1)
    assertTrue(cards.leftQueue(id, third, 1))
    assertFalse(cards.handedToAgent(id, third, 1))
    assertEquals(RunYourself.Ended(0, "t"), runState(item(third)))
  }

  @Test
  fun `the session marks the card as sent when the message with its result is handed to the agent`() = withTempHome {
    j3.agents.agentTest { background ->
      val store = ThreadStore()
      val id = store.create("/tmp", j3.agents.AgentDefinitions.replay.id, null, "T").id
      val cards = RunYourselfCards.of(store)
      val key = cards.offer(id, "echo one", "/tmp", "why")!!
      cards.apply(id, key, RunEvent.Run(1))
      cards.apply(id, key, RunEvent.Finished(0, "t"))
      val result = cards.takeForSend(id, key, 1)!!
      val session = j3.sessions.ThreadSession(id, store, j3.agents.AgentDefinitions.replay, background)
      val accepted = kotlinx.coroutines.CompletableDeferred<Unit>()
      session.submit(j3.agents.Message(runResultMessage(result.command, result.folder, result.exit, result.tail), runCard = RunRef(key, 1)), onAccepted = { accepted.complete(Unit) })
      kotlinx.coroutines.withTimeout(10_000) { accepted.await() }
      session.stop()
      // Another run of the app finds the card sent for good.
      RunYourselfCards(store).settleStale(id)
      assertEquals(RunYourself.Sent, runState(store.transcript(id).filterIsInstance<TranscriptItem.RunYourself>().last { it.key == key }))
    }
  }
}
