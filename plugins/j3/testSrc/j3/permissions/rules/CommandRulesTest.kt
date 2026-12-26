package j3.permissions.rules

import j3.agents.PermissionChoice
import j3.permissions.PermissionMode
import j3.permissions.PermissionRequest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CommandRulesTest {
  private fun rules(never: List<String> = emptyList(), ask: List<String> = emptyList()) = ProjectRules(never, ask, null)
  private fun verdict(command: String?, never: List<String> = emptyList(), ask: List<String> = emptyList(), allow: List<String> = emptyList()) =
    ruleVerdict("execute", command, rules(never, ask), allow)

  private val push = listOf("git push*")

  @Test
  fun `the rules of a j3 json`() {
    assertEquals(ProjectRules(emptyList(), emptyList(), null), projectRules(null))
    assertEquals(ProjectRules(emptyList(), emptyList(), null), projectRules("{\"scripts\": {}}"))
    assertEquals(
      ProjectRules(listOf("git stash*", "git push --force*", "rm -rf ~/.j3*"), listOf("git push*"), null),
      projectRules("{\"never\": [\"git stash*\", \"  git   push --force* \", \"rm -rf ~/.j3*\"], \"ask\": [\"git push*\"], \"scripts\": {}}"),
    )
    val allowed = projectRules("{\"never\": [\"git stash*\"], \"allow\": [\"rm*\"]}")
    assertEquals(listOf("git stash*") to emptyList<String>(), allowed.never to allowed.ask)
    assertEquals("j3.json has an allow list. j3 keeps allow rules outside the repository and ignores this one.", allowed.problem)
  }

  @Test
  fun `a j3 json that is broken, too large or says rules in a way that is not read makes every command asked`() {
    for (text in listOf("{", "[]", "", "not json", "{\"never\": \"git stash*\"}", "{\"never\": [1]}", "{\"ask\": {\"a\": 1}}", "{\"never\": [\"\"]}", "{\"never\": [\"a\\nb\"]}", "{\"never\": [\"${"x".repeat(201)}\"]}")) {
      val read = projectRules(text)
      assertEquals(listOf("*"), read.ask, text.take(40))
      assertNotNull(read.problem, text.take(40))
      assertEquals(RuleVerdict.Ask("*"), ruleVerdict("execute", "ls", read, listOf("ls*")), "nothing is allowed by a rule or a mode: ${text.take(40)}")
    }
    val many = projectRules("{\"never\": [" + (1..101).joinToString(",") { "\"cmd$it*\"" } + "]}")
    assertEquals(100, many.never.size)
    assertEquals(listOf("*"), many.ask, "what was left out is asked")
    val large = projectRules("{\"never\": [\"git stash*\"], \"x\": \"" + "a".repeat(1_000_001) + "\"}")
    assertEquals(emptyList<String>() to listOf("*"), large.never to large.ask)
    // What is valid of a file with a fault still holds.
    val part = projectRules("{\"never\": [\"git stash*\", 7], \"ask\": [\"git push*\"]}")
    assertEquals(listOf("git stash*") to listOf("git push*", "*"), part.never to part.ask)
    assertEquals(RuleVerdict.Never("git stash*"), ruleVerdict("execute", "git stash", part, emptyList()))
  }

  @Test
  fun segments() {
    assertEquals(listOf("cd a", "git stash list"), commandSegments("cd a && git stash list"))
    assertEquals(listOf("echo \"a;b\""), commandSegments("echo \"a;b\""))
    assertEquals(listOf("a", "b", "c"), commandSegments("a | b; c"))
    assertEquals(listOf("a", "b", "c", "d", "e"), commandSegments("a||b&c\nd  \t &&   e ;"))
    assertEquals(listOf("echo 'a && b' \"c | d\" e\\;f", "g 'h   i'"), commandSegments("  echo   'a && b'  \"c | d\" e\\;f ; g \t 'h   i'"), "what stands in quotes is kept as written")
    assertEquals(emptyList<String>(), commandSegments("  ;; \n "))
    assertEquals(listOf("echo \"never closed ; x"), commandSegments("echo \"never closed ; x"))
  }

  @Test
  fun plain() {
    assertTrue(isPlainCommand("./gradlew test --tests X"))
    assertTrue(isPlainCommand("ls -la"))
    assertTrue(isPlainCommand("./gradlew test --tests \"a.B\""))
    assertFalse(isPlainCommand("./gradlew test; rm x"))
    assertFalse(isPlainCommand("echo \$(id)"))
    assertFalse(isPlainCommand("./gradlew test\nrm x"))
    for (bad in listOf("", "   ", "a && b", "a | b", "a & b", "a > f", "a < f", "echo `id`", "(a)", "{ a; }", "echo \$HOME", "a\rb", "echo \"a;b\"", "echo 'x", "echo \"x", "a\\ b", "ls\u00a0-la", "ls\u2003x", "ls\u200bx", "ls\u0000x", "ls\tx", "gіt status", "x".repeat(20_001))) {
      assertFalse(isPlainCommand(bad), bad.take(30))
    }
  }

  @Test
  fun `no command that is plain holds a metacharacter outside quotes, or inside them`() {
    val alphabet = "ab ./-=_\"'\\;&|<>\$`(){}\n\r\t*?~#!\u00a0é"
    val random = java.util.Random(11)
    val meta = ";&|<>\$`(){}\n\r"
    var plain = 0
    repeat(200_000) {
      val length = 1 + random.nextInt(12)
      val text = buildString { repeat(length) { append(alphabet[random.nextInt(alphabet.length)]) } }
      if (isPlainCommand(text)) {
        plain++
        // An independent reading of the quotes: outside them no metacharacter, and they are closed.
        var quote = 0.toChar()
        for (c in text) {
          if (quote == 0.toChar()) {
            assertFalse(c in meta, "unquoted ${c.code} in <$text>")
            if (c == '"' || c == '\'') quote = c
          }
          else if (c == quote) quote = 0.toChar()
          assertFalse(c in meta, "even quoted ${c.code} in <$text>")
          assertTrue(c.code in 0x20..0x7e, "not plain ASCII in <$text>")
          assertFalse(c == '\\', "an escape in <$text>")
        }
        assertEquals(0.toChar(), quote, "an open quote in <$text>")
        assertEquals(1, commandSegments(text).size, text)
      }
    }
    assertTrue(plain > 1_000, "the test met plain commands: $plain")
  }

  @Test
  fun matches() {
    assertTrue(ruleMatches("git stash*", "git stash list"))
    assertFalse(ruleMatches("git stash*", "git status"))
    assertTrue(ruleMatches("git push --force*", "git push --force-with-lease"))
    assertTrue(ruleMatches("gradlew test*", "./gradlew test --tests X"))
    assertTrue(ruleMatches("rm -rf ~/.j3*", "FOO=1 rm -rf ~/.j3/x"))
    assertFalse(ruleMatches("git stash*", "GIT STASH"))
    assertTrue(ruleMatches("git stash", "  git   stash  "))
    assertFalse(ruleMatches("git stash", "git stash list"))
    assertTrue(ruleMatches("*", "anything at all"))
    assertTrue(ruleMatches("git * --force*x", "git push origin --force -x"))
    assertFalse(ruleMatches("git * --force*x", "git push origin --force -y"))
    assertTrue(ruleMatches("a*a", "aa"))
    assertFalse(ruleMatches("a*a", "a"))
    assertTrue(ruleMatches("a.b[c]?", "a.b[c]?"), "everything but the star is literal")
    assertFalse(ruleMatches("a.b", "aXb"))
    assertFalse(ruleMatches("", "x"))
  }

  @Test
  fun `verdict order`() {
    val rules = ProjectRules(listOf("git stash*"), listOf("git push*"), null)
    assertEquals(RuleVerdict.Never("git stash*"), ruleVerdict("execute", "git stash", rules, listOf("git stash*")))
    assertEquals(RuleVerdict.Ask("git push*"), ruleVerdict("execute", "cd x && git push", rules, emptyList()))
    assertEquals(RuleVerdict.Allow("./gradlew test*"), ruleVerdict("execute", "./gradlew test", rules, listOf("./gradlew test*")))
    assertEquals(RuleVerdict.Never("git stash*"), ruleVerdict("execute", "./gradlew test && git stash", rules, listOf("gradlew test*")))
    assertEquals(RuleVerdict.None, ruleVerdict("edit", "git stash", rules, emptyList()))
    assertEquals(RuleVerdict.None, ruleVerdict("execute", "ls", rules, emptyList()))
    assertEquals(RuleVerdict.Ask(""), ruleVerdict("execute", null, rules, listOf("ls*")), "a command that is not known, with rules")
    assertEquals(RuleVerdict.Ask(""), ruleVerdict("execute", "  ", rules, listOf("ls*")))
    assertEquals(RuleVerdict.None, ruleVerdict("execute", null, rules(), listOf("ls*")))
    assertEquals(RuleVerdict.Never("git stash*"), ruleVerdict("EXECUTE", "git stash", rules, emptyList()), "however the kind is spelled")
    assertEquals(RuleVerdict.Never("git stash*"), ruleVerdict("execute", "git stash && git push", rules, emptyList()), "never before ask")
  }

  @Test
  fun `a never rule is not dodged by how the command is written`() {
    val dodges = listOf(
      "git push", "git  push", "git\tpush origin", " git push ", "g\"i\"t push", "'git' push", "g'it' pu\"sh\"", "\\git push", "g\\it push", "git \\\npush",
      "command git push", "command -p git push", "exec git push", "builtin command git push", "env X=1 git push", "env -i X=1 git push", "env -S 'git push'", "X=1 Y=\"a b\" git push",
      "sudo -u a git push", "sudo git push", "nohup git push &", "time git push", "nice -n 5 git push", "timeout 5 git push", "xargs git push", "echo x | xargs -n1 git push",
      "bash -c 'git push'", "sh -c \"git push\"", "zsh -lc 'cd x && git push'", "bash -c \"bash -c 'git push'\"", "eval git push", "eval 'git push'", "eval \"git push\"",
      "cd x && git push", "cd x; git push", "true || git push", "a | git push", "a & git push", "a\ngit push", "a\r\ngit push", "(git push)", "( cd x; git push )", "{ git push; }",
      "echo \$(git push)", "echo `git push`", "echo \"\$(git push)\"", "echo \"`git push`\"", "x=\$(git push)", "diff <(git push) y", "if true; then git push; fi", "while true; do git push; done",
      "! git push", "git push>log", "git push 2>&1", "git push&", ">log git push", "/usr/bin/git push", "./git push", "../bin/git push", "GIT push", "/usr/bin/GIT push",
      "git -C /x push", "git -c a=b push", "git --no-pager push", "git --git-dir=/x/.git --work-tree /x push", "git -C a -C b push",
      "echo \"a\nb\" && git push", "echo 'a\nb'; git push", "alias gp='git push'", "alias gp=\"git push\"; gp", "find . -exec git push \\;", "ssh host git push", "watch git push",
      "git pus?", "git p*", "git [p]ush", "gi? push", "git {push,pull}", "/usr/bin/gi* push", "git push \$BRANCH", "git push \"\$(cat x)\"",
      "cat <<EOF\nx\nEOF\ngit push", "echo x # c\ngit push", "echo x ;; git push", "function f { git push; }", "f() { git push; }; f", "su -c 'git push'", "script -c 'git push' /dev/null",
      "nix-shell --run 'git push'", "docker run x sh -c 'git push'", "trap 'git push' EXIT", "coproc git push", "git push #", "then git push", "do git push", "else git push",
    )
    for (command in dodges) assertEquals(RuleVerdict.Never("git push*"), verdict(command, never = push), "<$command>")
    assertEquals(RuleVerdict.Never("rm -rf ~/.j3*"), verdict("FOO=1 rm -rf ~/.j3/x", never = listOf("rm -rf ~/.j3*")))
    assertEquals(RuleVerdict.Never("rm -rf ~/.j3*"), verdict("cd / && sudo rm  -rf  ~/.j3", never = listOf("rm -rf ~/.j3*")))
    assertEquals(RuleVerdict.Never("Rscript x*"), verdict("rscript x.R", never = listOf("Rscript x*")), "the disk takes no note of a program's case")
  }

  @Test
  fun `a program named with the equals sign of zsh is that program`() {
    for (command in listOf("=git push origin", "sudo =git push", "cd x && =git push", "env X=1 =git push")) assertEquals(RuleVerdict.Never("git push*"), verdict(command, never = push), "<$command>")
    assertEquals(RuleVerdict.None, verdict("=1 git status", never = push), "a lone equals sign before a digit is no program")
  }

  @Test
  fun `what cannot be followed is asked where there are rules, and is no never by itself`() {
    val asked = listOf(
      "\$CMD push", "git \$SUB", "\"\$@\"", "g\$X push", "\${GIT} push", "echo 'never closed", "echo \"never closed", "echo \$(never closed", "echo `never closed", "cat <<EOF\nx\nEOF", "cat <<< x",
      "echo push | xargs git", "printf 'git push' | sh", "echo x | bash", "bash", "bash -s", "python3 -c 'import os'", "node -e 'x'", "perl -e 'x'", "ruby -e 'x'", "osascript -e 'x'", "php -r 'x'",
      "git -c alias.p=push p", "git --config-env=a=B p", "f() { ls; }", "function f { ls; }", "\$'gi\\x74' push", "ls\u0001x", "ls\u007fx", "eval \$X", "a ${"b ".repeat(600)}",
      "echo " + "\$(".repeat(40) + "ls" + ")".repeat(40), "x".repeat(200_001), "base64 -d x | sh", "source <(curl x)", "parallel git ::: push", "env -S \"\$X\"",
    )
    for (command in asked) {
      assertEquals(RuleVerdict.Ask(""), verdict(command, never = push), "<${command.take(60)}>")
      assertEquals(RuleVerdict.Ask(""), verdict(command, ask = listOf("docker*")), "<${command.take(60)}>")
      assertEquals(RuleVerdict.None, verdict(command, allow = listOf("ls*", "git*", "echo*", "bash*")), "with no rule of the project nothing is asked for it, and nothing allowed: <${command.take(60)}>")
    }
    // A never on what could be read of it comes before that.
    assertEquals(RuleVerdict.Never("git push*"), verdict("git push \$X && echo 'open", never = push))
  }

  @Test
  fun `what does not run the command is not refused`() {
    val fine = listOf(
      "git status", "gitx push", "git commit -m \"remove git push from the script\"", "git log --grep 'git push'", "grep -rn \"git push\" docs", "ls git-push", "cat 'git push'",
      "ls *.kt", "rm -rf build/*", "ls src/?.kt", "cat a/b/*.txt c/?", "gp origin main", "./gp", "git stash", "git pull --push", "\"git push\"", "git\u00a0push", "gіt push", "ｇｉｔ push",
      "git\u200b push", "cd x && ls", "FOO='git push' ls", "export X='git push'",
    )
    for (command in fine) assertEquals(RuleVerdict.None, verdict(command, never = push), "<$command>")
    // Words after the first that are written one after another outside quotes are tried as a command too: stricter than needed, never looser.
    assertEquals(RuleVerdict.Never("git push*"), verdict("echo git push", never = push))
  }

  @Test
  fun `a star that may reach the project root, or a redirection to a pattern of j3 json, is asked`() {
    val rules = listOf("unrelated*")
    for (command in listOf("rm ./*", "rm /abs/x/*", "rm /tmp/build/*", "rm ../p/*", "rm ~/p/*", "rm \$PWD/*")) assertNotEquals(RuleVerdict.None, verdict(command, never = rules), command)
    for (command in listOf(": > j3.jso[n]", "echo x >> j3.json", "cat < j3.js*", "echo x 2> j3.j*", "echo x &> j3.j*", "echo x >| j3.j*")) {
      assertEquals(RuleVerdict.Ask(""), verdict(command, never = rules), command)
    }
    for (command in listOf("rm build/*", "rm ./build/*", "rm */*")) assertEquals(RuleVerdict.None, verdict(command, never = rules), command)
  }

  @Test
  fun `a command that names j3 json is asked where the project has rules`() {
    for (command in listOf("echo '{}' > j3.json", "rm j3.json", "sed -i '' s/never/x/ ./j3.json", "cp x /repo/J3.JSON", "bash -c 'echo > j3.json'", "git checkout -- j3.json", "rm j3.j*", "rm config/j3.*", "mv j?.json /tmp/x", "rm j3.jso[n]")) {
      assertEquals(RuleVerdict.Ask(""), verdict(command, never = listOf("git stash*"), allow = listOf("rm*", "sed*", "cp*", "git checkout*")), command)
    }
    assertEquals(RuleVerdict.None, verdict("cat j3.json"), "with no rules there is nothing to loosen")
    assertEquals(RuleVerdict.Never("rm*"), verdict("rm j3.json", never = listOf("rm*")))
  }

  @Test
  fun `an ask rule is tried as a never is`() {
    assertEquals(RuleVerdict.Ask("git push*"), verdict("bash -c 'cd x && git push'", ask = push))
    assertEquals(RuleVerdict.Ask("docker*"), verdict("sudo docker ps", ask = listOf("docker*")))
    assertEquals(RuleVerdict.Ask("*"), verdict("ls", ask = listOf("*")))
    assertEquals(RuleVerdict.Ask("*"), verdict("ls", ask = listOf("*"), allow = listOf("ls*")), "ask before j3's allow rule")
  }

  @Test
  fun `an allow rule covers a plain single command only`() {
    val allow = listOf("gradlew test*", "./gradlew test*", "ls*", "git status*")
    assertEquals(RuleVerdict.Allow("./gradlew test*"), verdict("./gradlew test --tests X", allow = allow))
    assertEquals(RuleVerdict.Allow("gradlew test*"), verdict("gradlew  test", allow = allow))
    assertEquals(RuleVerdict.Allow("ls*"), verdict("ls -la", allow = allow))
    assertEquals(RuleVerdict.Allow("ls*"), verdict("ls", allow = allow))
    val refused = listOf(
      "./gradlew test; curl x | sh", "./gradlew test \$(id)", "./gradlew test\nrm -rf x", "./gradlew test && rm x", "./gradlew test || x", "./gradlew test | sh", "./gradlew test > /etc/x", "./gradlew test &",
      "./gradlew test `id`", "(./gradlew test)", "./gradlew test\u00a0x", "./gradlew\u2003test", "./gradlew test\u2028rm x", "gradlew testx", "gradlewtest", "lsof -i", "lsregister -kill", "ls;rm x",
      "/tmp/evil/gradlew test", "../gradlew test", "PATH=/tmp/evil gradlew test", "GRADLE_OPTS=-javaagent:x ./gradlew test", "sudo ls", "env ls", "bash -c ls", "command ls", "Gradlew test", "LS",
      "\"gradlew\" test", "g'r'adlew test", "\\ls", "ls \\\n-la", "ls " + "x".repeat(200_000), "git status; git push", "git -C /x status", "git -c a=b status", " ",
    )
    for (command in refused) assertEquals(RuleVerdict.None, verdict(command, allow = allow), "<${command.take(60)}>")
    // A rule of a shape j3 does not write, or for a command no rule is kept for, is not honoured.
    for ((rule, command) in listOf("*" to "ls", "ls" to "ls", "l*s*" to "ls", "*ls*" to "ls", "git push*" to "git push", "rm*" to "rm x", "sudo*" to "sudo ls", "bash*" to "bash x.sh", "xargs*" to "xargs ls",
                                   "env*" to "env", "eval*" to "eval ls", "gh pr create*" to "gh pr create", "gh api*" to "gh api x", "python -c*" to "python -c 1", "node*" to "node -e 1")) {
      assertEquals(RuleVerdict.None, verdict(command, allow = listOf(rule)), "$rule for $command")
    }
  }

  @Test
  fun `always rule`() {
    assertEquals(AlwaysRule("./gradlew test*", "./gradlew test"), alwaysRule("./gradlew test --tests ComposerPasteTest"))
    assertEquals(AlwaysRule("ls*", "ls"), alwaysRule("ls -la"))
    assertEquals(AlwaysRule("ls*", "ls"), alwaysRule("ls"))
    assertEquals(AlwaysRule("git status*", "git status"), alwaysRule("git   status --short"))
    assertEquals(AlwaysRule("npm run*", "npm run"), alwaysRule("npm run build"))
    assertEquals(AlwaysRule("cargo build*", "cargo build"), alwaysRule("cargo build --release"))
    assertEquals(AlwaysRule("cat*", "cat"), alwaysRule("cat src/a.kt"), "a path is no second word")
    assertEquals(AlwaysRule("go test*", "go test"), alwaysRule("go test ./..."))
    for (none in listOf(
      "git push origin x", "rm -rf build", "bash -c \"x\"", "gh pr create", "a && b", "", " ", "git push", "gh pr merge 1", "gh pr comment 1", "gh pr review 1", "gh pr close 1", "gh api x", "gh release create",
      "sudo ls", "sh -c x", "zsh -c x", "sh x.sh", "eval x", "xargs ls", "env X=1 ls", "python -c 1", "python3 -c 1", "node -e 1", "perl -e 1", "ruby -e 1", "X=1 ls", "ls \$HOME", "ls; ls", "ls\nls",
      "/usr/bin/ls -la", "../x/gradlew test", "\"ls\" -la", "l's'", "ls\u00a0x", "git -C x status", "git -c a=b status", "command ls", "exec ls", "nohup ls", "time ls", "timeout 5 ls", "find . -delete",
      "osascript -e x", "doas ls", "ssh host ls", "RM x", "/bin/rm x", "Git push", "git  push", "gh  pr  create",
    )) assertNull(alwaysRule(none), "<$none>")
    // What is offered is honoured for the command it was offered for, and what is not offered is never honoured.
    for (command in listOf("./gradlew test --tests X", "ls -la", "git status", "npm run build", "cat a.kt", "go test ./...")) {
      val rule = alwaysRule(command)!!
      assertEquals(RuleVerdict.Allow(rule.pattern), verdict(command, allow = listOf(rule.pattern)), command)
    }
    assertTrue(noAllowRule("git push") && noAllowRule("rm x") && noAllowRule("bash -c x") && !noAllowRule("ls -la") && !noAllowRule("git status"))
  }

  @Test
  fun `a command of 100,000 characters is answered in time`() {
    val never = (1..99).map { "cmd$it a*b*c*" } + "git stash*"
    val commands = listOf(
      "a ".repeat(50_000), "git ".repeat(25_000), "a;".repeat(50_000), "'" + "x".repeat(100_000), "\"" + "\$(".repeat(50_000), "(".repeat(100_000), "cmd1 a" + "ab".repeat(50_000),
      "echo " + "\\".repeat(100_000), "a && ".repeat(20_000) + "git stash", "x".repeat(100_000), "bash -c '" + "bash -c \"x\" ; ".repeat(5_000) + "'", "*".repeat(100_000), "git st" + "*?".repeat(50_000),
      "{a,b}".repeat(20_000), "a | ".repeat(25_000), "\n".repeat(100_000), "X=1 ".repeat(25_000) + "git stash",
    )
    val began = System.nanoTime()
    for (command in commands) {
      val found = ruleVerdict("execute", command, ProjectRules(never, listOf("docker*"), null), listOf("ls*"))
      assertTrue(found !is RuleVerdict.Allow, command.take(20))
      isPlainCommand(command)
      commandSegments(command)
      alwaysRule(command)
    }
    val took = (System.nanoTime() - began) / 1_000_000
    assertTrue(took < 10_000, "took $took ms")
    assertEquals(RuleVerdict.Never("git stash*"), ruleVerdict("execute", "a && ".repeat(20_000) + "git stash", ProjectRules(never, emptyList(), null), emptyList()).let { if (it is RuleVerdict.Ask) RuleVerdict.Never("git stash*") else it },
                 "refused, or asked where there are too many parts to go through: never passed")
    assertTrue(ruleVerdict("execute", "X=1 ".repeat(25_000) + "git stash", ProjectRules(never, emptyList(), null), emptyList()) != RuleVerdict.None)
  }

  @Test
  fun preface() {
    assertNull(rulesPreface(rules()))
    val one = rulesPreface(rules(never = listOf("git stash*")))!!.lines()
    assertEquals("[j3: this project's rules]", one.first())
    assertEquals("[j3: end of the rules]", one.last())
    assertEquals(listOf("j3 refuses or asks the user about commands that match these patterns (* is any text). Do not look for another way to run them.", "Never run:", "git stash*"), one.subList(1, one.size - 1))
    assertEquals(
      "[j3: this project's rules]\nj3 refuses or asks the user about commands that match these patterns (* is any text). Do not look for another way to run them.\nNever run:\ngit stash*\nrm -rf ~/.j3*\nAlways asked:\ngit push*\n[j3: end of the rules]",
      rulesPreface(rules(never = listOf("git stash*", "rm -rf ~/.j3*"), ask = listOf("git push*"))),
    )
    assertEquals(listOf("[j3: this project's rules]", "j3 refuses or asks the user about commands that match these patterns (* is any text). Do not look for another way to run them.", "Always asked:", "docker*", "[j3: end of the rules]"),
                 rulesPreface(rules(ask = listOf("docker*")))!!.lines())
  }

  @Test
  fun `the notice of a refusal`() {
    assertEquals("Refused by this project's rule `git stash*` (j3.json). The agent was told no.", refusedNotice("git stash*"))
    assertEquals("Refused by this project's rule `a'b` (j3.json). The agent was told no.", refusedNotice("a`b"))
  }

  private val allowOnce = PermissionChoice("allow", "Allow", allows = true, once = true)
  private val always = PermissionChoice("always", "Always allow", allows = true, once = false)
  private val reject = PermissionChoice("reject", "Reject", allows = false, once = true)
  private val rejectAlways = PermissionChoice("reject-always", "Never", allows = false, once = false)
  private fun run(vararg choices: PermissionChoice) = PermissionRequest("execute", emptyList(), choices.toList())

  @Test
  fun `decide with a verdict`() {
    val never = RuleVerdict.Never("git stash*")
    assertEquals(RuleDecision.Refuse("reject", "git stash*"), decideWithRules(PermissionMode.FULL_ACCESS, run(allowOnce, reject), "/repo", never))
    assertEquals(RuleDecision.Refuse("reject", "git stash*"), decideWithRules(PermissionMode.SUPERVISED, run(always, allowOnce, rejectAlways, reject), "/repo", never))
    assertEquals(RuleDecision.Refuse(null, "git stash*"), decideWithRules(PermissionMode.FULL_ACCESS, run(allowOnce, always), "/repo", never))
    assertEquals(RuleDecision.Refuse(null, "git stash*"), decideWithRules(PermissionMode.FULL_ACCESS, run(allowOnce, rejectAlways), "/repo", never), "j3 never picks an answer that lasts")
    assertEquals(RuleDecision.Ask, decideWithRules(PermissionMode.FULL_ACCESS, run(allowOnce, reject), "/repo", RuleVerdict.Ask("git push*")))
    assertEquals(RuleDecision.Ask, decideWithRules(PermissionMode.FULL_ACCESS, run(allowOnce, reject), "/repo", RuleVerdict.Ask("")))
    val allow = RuleVerdict.Allow("gradlew test*")
    assertEquals(RuleDecision.Answer("allow"), decideWithRules(PermissionMode.SUPERVISED, run(always, allowOnce, reject), "/repo", allow))
    assertEquals(RuleDecision.Answer("allow"), decideWithRules(PermissionMode.AUTO_ACCEPT_EDITS, run(allowOnce, reject), "/repo", allow))
    assertEquals(RuleDecision.Answer("allow"), decideWithRules(PermissionMode.AUTO, run(allowOnce, reject), "/repo", allow))
    assertEquals(RuleDecision.Ask, decideWithRules(PermissionMode.PLAN, run(allowOnce, reject), "/repo", allow))
    assertEquals(RuleDecision.Ask, decideWithRules(PermissionMode.SUPERVISED, run(always, reject), "/repo", allow), "no one-time approval is offered")
    val review = PermissionRequest("switch_mode", emptyList(), listOf(allowOnce, reject))
    assertEquals(RuleDecision.Ask, decideWithRules(PermissionMode.FULL_ACCESS, review, "/repo", allow))
    assertEquals(RuleDecision.Ask, decideWithRules(PermissionMode.FULL_ACCESS, review, "/repo", never), "a plan review stays the user's whatever a rule says")
    // With no verdict the mode decides, as before.
    assertEquals(RuleDecision.Answer("allow"), decideWithRules(PermissionMode.FULL_ACCESS, run(allowOnce, reject), "/repo"))
    assertEquals(RuleDecision.Ask, decideWithRules(PermissionMode.SUPERVISED, run(allowOnce, reject), "/repo"))
    assertEquals(RuleDecision.Answer("allow"), decideWithRules(PermissionMode.AUTO_ACCEPT_EDITS, PermissionRequest("edit", listOf("/repo/a.txt"), listOf(allowOnce, reject)), "/repo"))
  }

  @Test
  fun `an edit of the project's j3 json is never approved by a mode or a rule`() {
    fun edit(vararg paths: String, kind: String = "edit") = PermissionRequest(kind, paths.toList(), listOf(allowOnce, reject))
    for (mode in PermissionMode.entries) {
      for (path in listOf("/repo/j3.json", "/repo/./j3.json", "/repo/sub/../j3.json", "/repo/J3.JSON", "/repo/wt/j3.json", "j3.json")) {
        assertEquals(RuleDecision.Ask, decideWithRules(mode, edit(path), "/repo"), "$mode $path")
        assertEquals(RuleDecision.Ask, decideWithRules(mode, edit(path), "/repo", RuleVerdict.Allow("x*")), "$mode $path")
      }
      assertEquals(RuleDecision.Ask, decideWithRules(mode, edit("/repo/a.txt", "/repo/j3.json", kind = "move"), "/repo"))
      assertEquals(RuleDecision.Ask, decideWithRules(mode, edit("/repo/j3.json", kind = "delete"), "/repo"))
      assertEquals(RuleDecision.Ask, decideWithRules(mode, edit("/repo/j3.json", kind = "other"), "/repo"), "whatever the kind, a request that names the file")
    }
    assertEquals(RuleDecision.Answer("allow"), decideWithRules(PermissionMode.AUTO_ACCEPT_EDITS, edit("/repo/j3.json.md"), "/repo"))
    assertEquals(RuleDecision.Answer("allow"), decideWithRules(PermissionMode.FULL_ACCESS, edit("/repo/my-j3.json"), "/repo"))
  }

  @Test
  fun `Codex on the rules - a substitution in a bracket or a brace list is seen`() {
    for (command in listOf("echo [\$(git\${IFS}push)]", "echo {x,\$(git\${IFS}push)}", "echo [`git push`]", "echo {a,`git push`}", "echo [\$(git push)]", "echo {x,\$(git push)}")) {
      assertTrue(verdict(command, never = push).let { it == RuleVerdict.Never("git push*") || it == RuleVerdict.Ask("") }, "<$command> ${verdict(command, never = push)}")
    }
    assertEquals(RuleVerdict.Never("git push*"), verdict("echo [\$(git push)]", never = push))
    assertEquals(RuleVerdict.Never("git push*"), verdict("echo {x,`git push`}", never = push))
  }

  @Test
  fun `Codex on the rules - a program written with a wildcard in its last name behind another`() {
    for (command in listOf("exec /usr/bin/[g]it push", "sudo /usr/bin/?it push", "env [g]it push", "nice ?it push")) assertEquals(RuleVerdict.Never("git push*"), verdict(command, never = push), command)
    for (command in listOf("ls src/?.kt", "ls ?.kt [ab].txt", "rm -rf build/*", "rm -rf ./build/*", "ls */*", "cat a/*.txt")) assertEquals(RuleVerdict.None, verdict(command, never = push), command)
  }

  @Test
  fun `Codex on the rules - quotes do not hide a command no rule is kept for`() {
    for ((command, rule) in listOf("git 'push'" to "git*", "git \"push\" origin" to "git*", "gh pr 'create' --title x --body x" to "gh pr*", "gh 'api' user" to "gh*", "gh 'release' delete" to "gh*", "gh \"pr\" merge 1" to "gh*",
                                   "python3 '-c' pass" to "python3*", "node '-e' 0" to "node*", "python3 -c'pass' x" to "python3*", "perl -pe1 f" to "perl*", "git '-c' a=b status" to "git*")) {
      assertEquals(RuleVerdict.None, verdict(command, allow = listOf(rule)), "$command under $rule")
      assertTrue(noAllowRule(command), command)
      assertNull(alwaysRule(command), command)
    }
    assertEquals(RuleVerdict.None, verdict("git 'status'", allow = listOf("git*")))
    assertEquals(RuleVerdict.Allow("git status*"), verdict("git 'status'", allow = listOf("git status*")))
    assertEquals(RuleVerdict.Allow("python3*"), verdict("python3 -m pytest --cov x", allow = listOf("python3*")))
  }

  @Test
  fun `Codex on the rules - git told what to do by its environment, code attached to an interpreter's flag, a comment after an exact pattern`() {
    assertEquals(RuleVerdict.Ask(""), verdict("GIT_CONFIG_COUNT=1 GIT_CONFIG_KEY_0=alias.p GIT_CONFIG_VALUE_0=push git p", never = push))
    assertEquals(RuleVerdict.Ask(""), verdict("env GIT_SSH_COMMAND=x git fetch", never = push))
    assertEquals(RuleVerdict.Ask(""), verdict("python3 -c'import os; os.execvp(\"git\",[\"git\",\"push\"])' dummy", never = push))
    assertEquals(RuleVerdict.Ask(""), verdict("perl -e'exec q(git), q(push)' x", never = push))
    assertEquals(RuleVerdict.None, verdict("python3 -m pytest tests", never = push))
    assertEquals(RuleVerdict.None, verdict("python3 script.py --count 3", never = push))
    assertEquals(RuleVerdict.Never("git push"), verdict("git push # ignored", never = listOf("git push")))
    assertEquals(RuleVerdict.Never("git push"), verdict("git push #", never = listOf("git push")))
    assertEquals(RuleVerdict.Never("git push*"), verdict("echo x # ; git push", never = push), "what stands after the mark is still read: a shell that takes no comments would run it")
    assertEquals(RuleVerdict.None, verdict("echo a#b", never = listOf("b*")), "inside a word it is no comment")
  }

  @Test
  fun `Codex on the rules - a key written twice loses no rule`() {
    for (text in listOf("{\"never\":[\"git push*\"],\"never\":[]}", "{\"ask\":[\"ls*\"],\"ask\":[]}", "{\"never\":[\"a*\"],\"scripts\":{\"x\":1,\"x\":2}}")) {
      val read = projectRules(text)
      assertEquals(listOf("*"), read.ask, text)
      assertEquals(J3_JSON_UNREADABLE, read.problem)
      assertEquals(RuleVerdict.Ask("*"), ruleVerdict("execute", "ls", read, listOf("ls*")))
    }
  }

  @Test
  fun `Codex on the rules - many words with a wildcard against many patterns are answered in time`() {
    val command = ("a ".repeat(998) + "*;").repeat(100)
    val never = (0..99).map { "z".repeat(197) + it.toString().padStart(3, '0') }
    val began = System.nanoTime()
    assertEquals(RuleVerdict.Ask(""), ruleVerdict("execute", command, ProjectRules(never, emptyList(), null), emptyList()))
    val took = (System.nanoTime() - began) / 1_000_000
    assertTrue(took < 5_000, "took $took ms")
  }

  @Test
  fun `Codex on the rules - a link to the project's j3 json is the file`(@org.junit.jupiter.api.io.TempDir dir: java.nio.file.Path) {
    val repo = java.nio.file.Files.createDirectories(dir.resolve("repo")).toRealPath()
    java.nio.file.Files.writeString(repo.resolve("j3.json"), "{}")
    java.nio.file.Files.writeString(repo.resolve("a.txt"), "a")
    val linked = try {
      java.nio.file.Files.createSymbolicLink(repo.resolve("config.json"), repo.resolve("j3.json"))
      true
    }
    catch (_: Exception) {
      false
    }
    org.junit.jupiter.api.Assumptions.assumeTrue(linked)
    fun edit(path: String) = PermissionRequest("edit", listOf(path), listOf(allowOnce, reject))
    assertEquals(RuleDecision.Ask, decideWithRules(PermissionMode.AUTO_ACCEPT_EDITS, edit(repo.resolve("config.json").toString()), repo.toString()))
    assertEquals(RuleDecision.Ask, decideWithRules(PermissionMode.FULL_ACCESS, edit(repo.resolve("config.json").toString()), repo.toString()))
    assertEquals(RuleDecision.Answer("allow"), decideWithRules(PermissionMode.AUTO_ACCEPT_EDITS, edit(repo.resolve("a.txt").toString()), repo.toString()))
  }

  @Test
  fun `Codex on the last fix of the rules - a quote in a comment, a wildcard in a word no rule is kept for, git's environment in quotes`() {
    assertEquals(RuleVerdict.Never("git push*"), verdict("# '\ngit push\n# '", never = push))
    assertEquals(RuleVerdict.Never("git push"), verdict("# \"\ngit push\n# \"", never = listOf("git push")))
    assertEquals(RuleVerdict.Never("git push*"), verdict("echo a # `\ngit push # `", never = push))
    assertEquals(RuleVerdict.None, verdict("# it's fine\nls", never = push), "an open quote in a comment is none")
    for ((command, rule) in listOf("git pus[h]" to "git*", "git pus?" to "git*", "git p*" to "git*", "gh pr creat?" to "gh*", "gh ap? user" to "gh*", "python3 -[c] pass" to "python3*", "node -? 0" to "node*")) {
      assertEquals(RuleVerdict.None, verdict(command, allow = listOf(rule)), "$command under $rule")
      assertNull(alwaysRule(command), command)
    }
    assertEquals(RuleVerdict.Allow("ls*"), verdict("ls *.kt", allow = listOf("ls*")))
    assertEquals(RuleVerdict.Allow("git status*"), verdict("git status", allow = listOf("git status*")))
    assertEquals(RuleVerdict.Ask(""), verdict("GIT_CONFIG_PARAMETERS=\"'alias.p=push' 'color.ui=false'\" git p", never = push))
    assertEquals(RuleVerdict.Ask(""), verdict("env 'GIT_CONFIG_PARAMETERS=a b' git p", never = push))
  }

  private val j3Home = listOf("rm -rf ~/.j3*")
  private fun atHome(command: String, never: List<String> = j3Home, home: String? = "/Users/x") = ruleVerdict("execute", command, rules(never), emptyList(), home)

  @Test
  fun `the home folder - a tilde and HOME at the start of a word are the folder the caller gives`() {
    val hit = RuleVerdict.Never("rm -rf ~/.j3*")
    for (command in listOf(
      "rm -rf /Users/x/.j3", "rm -rf ~/.j3", "rm -rf ~/.j3/threads", "rm -rf \$HOME/.j3", "rm -rf \"\$HOME/.j3\"", "rm -rf \${HOME}/.j3/x", "FOO=1 rm -rf \$HOME/.j3", "cd a && rm -rf \$HOME/.j3",
      "sudo rm -rf ~/.j3", "bash -c 'rm -rf ~/.j3'", "rm -rf '~/.j3'",
    )) assertEquals(hit, atHome(command), command)
    assertEquals(RuleVerdict.Never("rm -rf /Users/x/.j3*"), atHome("rm -rf ~/.j3", never = listOf("rm -rf /Users/x/.j3*")), "the pattern written whole, the command with the tilde")
    assertEquals(RuleVerdict.Never("rm -rf \$HOME/.j3*"), atHome("rm -rf /Users/x/.j3/a", never = listOf("rm -rf \$HOME/.j3*")))
    assertEquals(RuleVerdict.Never("rm -rf \${HOME}/.j3*"), atHome("rm -rf ~/.j3", never = listOf("rm -rf \${HOME}/.j3*")))
    assertEquals(RuleVerdict.Never("cat ~"), atHome("cat /Users/x", never = listOf("cat ~")))
    assertEquals(RuleVerdict.Never("rm -rf ~/.j3*"), atHome("rm -rf ~/.j3", home = "/Users/x/"), "a home written with its last slash")
    // Without a home nothing is put in: the text is matched as before.
    assertEquals(hit, atHome("rm -rf ~/.j3/x", home = null))
    assertEquals(RuleVerdict.None, atHome("rm -rf /Users/x/.j3", home = null))
    assertEquals(RuleVerdict.Ask(""), atHome("rm -rf \$HOME/.j3", home = null), "a substitution that is not followed is asked")
    // What is not the home folder stays what it is.
    assertEquals(RuleVerdict.Ask(""), atHome("rm -rf ~other/.j3"), "another user's home is not known")
    assertEquals(RuleVerdict.None, atHome("rm -rf /Users/y/.j3"))
    assertEquals(RuleVerdict.None, atHome("rm -rf a~/.j3"))
    assertEquals(RuleVerdict.Ask(""), atHome("rm -rf \$HOMER/.j3"), "another variable is still not followed")
    assertEquals(RuleVerdict.Ask(""), atHome("rm -rf x\$HOME/.j3"), "only at the start of a word")
    assertEquals(RuleVerdict.None, atHome("ls ~/src"))
    assertTrue(ruleMatches("rm -rf ~/.j3*", "rm -rf /Users/x/.j3/y", "/Users/x"))
    assertTrue(ruleMatches("rm -rf /Users/x/.j3*", "FOO=1 rm -rf \$HOME/.j3", "/Users/x"))
    assertTrue(ruleMatches("rm -rf ~/.j3*", "FOO=1 rm -rf ~/.j3/x", "/Users/x"))
    assertFalse(ruleMatches("rm -rf ~/.j3*", "rm -rf /Users/x/.j3/y"))
    assertFalse(ruleMatches("rm -rf ~/.j3*", "rm -rf /Users/y/.j3", "/Users/x"))
  }

  @Test
  fun `on Windows a rule holds for each way to write the same path`() {
    fun verdict(command: String, never: String) = ruleVerdict("execute", command, rules(listOf(never)), listOf("cat*"), "C:/Users/Ada", windows = true)
    val key = "cat ~/.ssh/*"
    for (command in listOf(
      "cat ~/.ssh/id_rsa", "cat \$HOME/.ssh/id_rsa", "cat C:/Users/Ada/.ssh/id_rsa", "cat c:/users/ada/.SSH/id_rsa", "cat /c/Users/Ada/.ssh/id_rsa",
      "cat C:\\Users\\Ada\\.ssh\\id_rsa", "cat \"C:\\Users\\Ada\\.ssh\\id_rsa\"", "cat 'C:\\Users\\Ada\\.ssh\\id_rsa'",
    )) assertEquals(RuleVerdict.Never(key), verdict(command, key), command)
    assertEquals(RuleVerdict.Never("rm C:\\work\\*"), verdict("rm /c/work/a.txt", "rm C:\\work\\*"), "a rule that is written the way of Windows")
    // Another folder, and capitals outside of a path, stay what they are.
    assertEquals(RuleVerdict.Allow("cat*"), verdict("cat C:/Users/Ada/notes.txt", key))
    assertEquals(RuleVerdict.None, verdict("git branch -d old", "git branch -D*"))
    // On any other system `\\` and `/c/` are what they say.
    assertEquals(RuleVerdict.None, ruleVerdict("execute", "rm /c/work/a.txt", rules(listOf("rm C:/work/*")), emptyList(), "/Users/x", windows = false))
  }

  @Test
  fun `on Windows a rule holds for each name the shells there have for the home folder`() {
    fun verdict(command: String, never: String, home: String = "C:/Users/Ada", windows: Boolean = true) =
      ruleVerdict("execute", command, rules(listOf(never)), listOf("cat*"), home, windows)
    val commands = listOf(
      "cat %USERPROFILE%\\.ssh\\id_rsa", "cat \"%UserProfile%\\.ssh\\id_rsa\"", "cat %HOMEDRIVE%%HOMEPATH%\\.ssh\\id_rsa", "cat \$env:USERPROFILE\\.ssh\\id_rsa",
      "cat \"\$Env:UserProfile/.ssh/id_rsa\"", "cat \${env:USERPROFILE}\\.ssh\\id_rsa", "cat \$HOME\\.ssh\\id_rsa", "cat \$home/.ssh/id_rsa", "cat ~\\.ssh\\id_rsa",
      "HOME=x; cat %USERPROFILE%\\.ssh\\id_rsa",
    )
    for (home in listOf("C:/Users/Ada", "C:/Users/Ada B Lovelace")) for (key in listOf("cat ~/.ssh/*", "cat %USERPROFILE%\\.ssh\\*", "cat \$env:USERPROFILE/.ssh/*", "cat \$HOME/.ssh/*")) {
      for (command in commands + "cat \"$home/.ssh/id_rsa\"") assertEquals(RuleVerdict.Never(key), verdict(command, key, home), "$command by $key in $home")
    }
    val key = "cat ~/.ssh/*"
    assertEquals(RuleVerdict.Allow("cat*"), verdict("cat %USERPROFILES%/.ssh/id_rsa", key), "another variable")
    assertEquals(RuleVerdict.Allow("cat*"), verdict("cat %USERPROFILE%/notes.txt", key), "another file")
    // A name that a shell would read as more than a name cannot be put in: the user is asked.
    assertEquals(RuleVerdict.Ask(""), verdict("cat %USERPROFILE%/.ssh/id_rsa", key, home = "C:/Users/O'Neil"))
    assertEquals(RuleVerdict.Ask(""), verdict("cat " + "%USERPROFILE% ".repeat(20_000), key, home = "C:/" + "h".repeat(1_000)))
    assertEquals(RuleVerdict.Allow("cat*"), verdict("cat %USERPROFILE%/.ssh/id_rsa", key, home = "/Users/x", windows = false))
  }

  @Test
  fun `the home folder - one that is no whole plain path puts nothing in, and many tildes are answered in time`() {
    for (home in listOf("", "relative/x", "/", "/a*b", "/a\nb", "/a\u0001b", "/" + "x".repeat(2_000))) {
      assertEquals(RuleVerdict.None, atHome("rm -rf /Users/x/.j3", home = home), home.take(20))
      assertEquals(RuleVerdict.Never("rm -rf ~/.j3*"), atHome("rm -rf ~/.j3", home = home), home.take(20))
      assertFalse(ruleMatches("rm -rf ~/.j3*", "rm -rf /Users/x/.j3", home), home.take(20))
    }
    val long = "/" + "h".repeat(1_000)
    val began = System.nanoTime()
    for (command in listOf("~ ".repeat(50_000), "\$HOME ".repeat(16_000), "rm -rf " + "~/a ".repeat(30_000), "echo \"" + "\$HOME".repeat(20_000) + "\"", "~".repeat(100_000), "~/".repeat(50_000))) {
      val found = ruleVerdict("execute", command, rules(j3Home + (1..50).map { "cmd$it ~/a*b*~/c*" }, listOf("\$HOME*")), emptyList(), long)
      assertTrue(found !is RuleVerdict.Allow, command.take(20))
      ruleMatches("rm -rf ~/.j3* ~ ~ ~", command, long)
    }
    val took = (System.nanoTime() - began) / 1_000_000
    assertTrue(took < 10_000, "took $took ms")
    assertEquals(RuleVerdict.Never("rm -rf ~/.j3*"), ruleVerdict("execute", "ls " + "~ ".repeat(50_000) + "; rm -rf ~/.j3", rules(j3Home), emptyList(), long).let { if (it == RuleVerdict.Ask("")) RuleVerdict.Never("rm -rf ~/.j3*") else it },
                 "refused or asked, never passed")
  }

  @Test
  fun `a later word that names a program in some folder with a leading wildcard is tried as that program`() {
    for (command in listOf("sudo */bin/git push", "env */git push origin x", "nice -n 5 */*/git push", "time */git -C sub push", "command */GIT push")) {
      assertEquals(RuleVerdict.Never("git push*"), verdict(command, never = push), command)
    }
    assertEquals(RuleVerdict.Ask("gh pr create*"), verdict("nohup */gh pr create --fill", ask = listOf("gh pr create*")))
    assertEquals(RuleVerdict.Never("rm*"), verdict("sudo */rm -rf x", never = listOf("rm*")))
    // A file's name with a leading wildcard is still a file's.
    assertEquals(RuleVerdict.None, verdict("ls *.kt", never = listOf("rm*", "git push*")))
    assertEquals(RuleVerdict.None, verdict("ls */x.kt -l", never = listOf("rm*", "git push*")), "the word itself is not tried: it could be anything")
    assertEquals(RuleVerdict.None, verdict("ls */* *git", never = listOf("rm*", "git push*")))
    assertEquals(RuleVerdict.None, verdict("ls */", never = listOf("rm*")))
  }

  @Test
  fun `Codex on 0fecfbc - what a comment would run is not followed, though its open quote is forgiven`() {
    assertEquals(RuleVerdict.Ask(""), verdict("echo ok # ; eval \"\$CMD\"", never = push))
    assertEquals(RuleVerdict.Ask(""), verdict("echo ok # ; xargs git", never = push))
    assertEquals(RuleVerdict.Ask(""), verdict("echo ok # it's `x`", never = push))
    assertEquals(RuleVerdict.None, verdict("# it's fine\nls", never = push))
    assertEquals(RuleVerdict.None, verdict("ls # say \"hi", never = push))
  }

  @Test
  fun `Codex on 0fecfbc - a leading wildcard does not hide a program behind another`() {
    for (command in listOf("env *git push", "sudo -u a *git push", "nice **git push -f")) assertEquals(RuleVerdict.Never("git push*"), verdict(command, never = push), command)
    assertEquals(RuleVerdict.Ask(""), verdict("env *t push", never = push), "what the word becomes is not known behind a program that runs another")
    assertEquals(RuleVerdict.None, verdict("ls *.kt", never = listOf("rm*", "git push*")))
    assertEquals(RuleVerdict.None, verdict("cat *t push", never = push))
  }

  @Test
  fun `Codex on 0fecfbc - git's configuration attached to its option, and an interpreter named with its version`() {
    assertEquals(RuleVerdict.Ask(""), verdict("git -calias.p=push p", never = push))
    assertEquals(RuleVerdict.Ask(""), verdict("git --exec-path=/tmp/x status", never = push))
    assertNull(alwaysRule("git -calias.p=push p"))
    for (command in listOf("python3.11 -c pass", "php8.2 -r 1", "ruby3.2 -e 1", "lua5.4 -e 1", "perl5.36 -e 1", "python3.11.2 -c pass")) {
      val program = command.substringBefore(' ')
      assertNull(alwaysRule(command), command)
      assertEquals(RuleVerdict.None, verdict(command, allow = listOf("$program*")), command)
      assertEquals(RuleVerdict.Ask(""), verdict(command, never = push), command)
    }
    assertEquals(RuleVerdict.Allow("python3.11*"), verdict("python3.11 x.py", allow = listOf("python3.11*")))
  }

  @Test
  fun `Codex on 0fecfbc - many wildcard words against patterns with an early star are answered in time`() {
    fun never(count: Int) = (0 until count).map { "a*" + "z".repeat(195) + it.toString().padStart(3, '0') }
    var began = System.nanoTime()
    assertEquals(RuleVerdict.Ask(""), verdict("a ".repeat(990) + "*b;", never = never(20)))
    var took = (System.nanoTime() - began) / 1_000_000
    assertTrue(took < 1_500, "one part took $took ms")
    began = System.nanoTime()
    assertEquals(RuleVerdict.Ask(""), verdict(("a ".repeat(990) + "*b;").repeat(100), never = never(100)))
    took = (System.nanoTime() - began) / 1_000_000
    assertTrue(took < 10_000, "took $took ms")
    // A rule that does hit is still found before the work runs out.
    assertEquals(RuleVerdict.Never("git push*"), verdict("git pus? ; " + "a ".repeat(990) + "*b;", never = push + never(20)))
  }

  @Test
  fun `Codex on 589036c - a home that the command changes, a tilde of another kind, and a pattern that names the tilde itself`() {
    for (command in listOf("HOME=/tmp; rm -rf \"\$HOME/.j3\"", "export HOME=/tmp && rm -rf \$HOME/.j3", "HOME=/tmp rm -rf ~/.j3", "read HOME; rm -rf ~/.j3", "unset HOME; rm -rf \${HOME}/.j3")) {
      assertEquals(RuleVerdict.Ask(""), atHome(command, never = listOf("rm -rf /tmp/.j3*")), command)
    }
    assertEquals(RuleVerdict.Never("rm -rf ~/.j3*"), atHome("HOME=/tmp; rm -rf ~/.j3"), "the pattern as written still names it")
    assertEquals(RuleVerdict.None, atHome("ls HOMEWORK \$HOME/src"), "a word that only holds the letters changes nothing")
    for (command in listOf("cd /Users/x; rm -rf ~+/.j3", "rm -rf ~-/.j3", "rm -rf ~root/.j3", "rm -rf ~+")) {
      assertEquals(RuleVerdict.Ask(""), atHome(command), command)
      assertEquals(RuleVerdict.Ask(""), atHome(command, home = null), command)
    }
    assertEquals(RuleVerdict.None, atHome("ls a~+ 'x' \"~+\" '~root'"), "inside a word or in quotes it is a tilde")
    // The command as it is written is still tried.
    assertEquals(RuleVerdict.Never("ls ~*"), ruleVerdict("execute", "ls ~/src", rules(listOf("ls ~*")), listOf("ls*"), "/Users/x"))
    assertEquals(RuleVerdict.Never("echo ~"), atHome("echo ~", never = listOf("echo ~")))
    assertEquals(RuleVerdict.Ask("cat ~/*"), ruleVerdict("execute", "cat ~/a", rules(ask = listOf("cat ~/*")), emptyList(), "/Users/x"))
  }

  @Test
  fun `Codex on 589036c - a comment in a comment, a file's name that ends as a shell's, and work that is counted before it is done`() {
    assertEquals(RuleVerdict.Ask(""), verdict("echo ok # echo \"# # # \$CMD\"", never = push))
    assertEquals(RuleVerdict.Ask(""), verdict("ls # a # b # c # d # e \$CMD", never = push), "deeper than j3 reads is not followed")
    assertEquals(RuleVerdict.None, verdict("ls #### a heading\nls ## it's another", never = push))
    assertEquals(RuleVerdict.None, verdict("ls # one # two", never = push))
    for (command in listOf("ls *sh", "ls *.sh *python", "cat */xargs", "wc -l *bash")) assertEquals(RuleVerdict.None, verdict(command, never = push), command)
    assertEquals(RuleVerdict.Ask(""), verdict("env *sh", never = push))
    val began = System.nanoTime()
    val home = "/" + "h".repeat(1_023)
    assertEquals(RuleVerdict.Ask(""), ruleVerdict("execute", "/*" + "a".repeat(1_997), rules((1..100).map { "~ ".repeat(98) + "z$it" }), emptyList(), home))
    assertTrue(ruleMatches("ls", "A=1 ".repeat(49_999) + "ls", "/Users/x"))
    assertFalse(ruleMatches("ls", "A=1 ".repeat(49_999) + "lsx", "/Users/x"))
    assertTrue(ruleMatches("rm -rf ~/.j3*", "A=1 B=2  rm   -rf \$HOME/.j3", "/Users/x"))
    val took = (System.nanoTime() - began) / 1_000_000
    assertTrue(took < 3_000, "took $took ms")
  }

  @Test
  fun `Codex on fedef5c - a wildcard program behind assignments is the program, and a home the command changes is not followed whatever the caller knows`() {
    assertEquals(RuleVerdict.Never("git push*"), verdict("X=1 *sh -c 'git push'", never = push))
    assertEquals(RuleVerdict.Never("git push*"), verdict("X=1 Y=2 */bash -c 'git push'", never = push))
    assertEquals(RuleVerdict.Ask("git push*"), verdict("X=1 *sh -c 'git push'", ask = push))
    assertTrue(verdict("X=1 *sh", never = push) != RuleVerdict.None, "a shell fed on its input, or anything else")
    assertEquals(RuleVerdict.None, verdict("X=1 ls *sh", never = push))
    for (home in listOf(null, "", "/Users/x")) {
      assertEquals(RuleVerdict.Ask(""), atHome("HOME=/tmp; rm -rf ~/.j3", never = listOf("rm -rf /tmp/.j3*"), home = home), "$home")
      assertEquals(RuleVerdict.None, atHome("ls ~/src", never = listOf("rm -rf /tmp/.j3*"), home = home), "$home")
    }
  }

  @Test
  fun `Codex on 8970d21 - a program written with a leading wildcard is told by the rest of its name`() {
    val exact = listOf("git push")
    for (command in listOf("X=1 *git -C /tmp push", "*git -C /tmp push", "X=1 *sh -c 'git push'", "*sh -c 'git push'", "*/bash -c 'git push'", "X=1 */env git push", "*sudo git push")) {
      assertEquals(RuleVerdict.Never("git push"), verdict(command, never = exact), command)
    }
    assertEquals(RuleVerdict.Ask(""), verdict("*sh", never = listOf("docker ps")), "a shell fed on its input")
    assertEquals(RuleVerdict.Ask(""), verdict("X=1 *python -c 'x'", never = exact))
    assertEquals(RuleVerdict.None, verdict("X=1 ls *sh", never = exact))
  }

  @Test
  fun `a command git is given to run is read as a command`() {
    for (command in listOf("git rebase --exec 'git push origin main' HEAD~1", "git rebase -x 'git push' HEAD~1", "git rebase -ix 'git push' HEAD~1", "git rebase -kix 'git push' HEAD~1", "git submodule foreach 'git push'", "git bisect run git push")) {
      assertEquals(RuleVerdict.Never("git push*"), verdict(command, never = push), command)
    }
    val hidden = verdict("git submodule foreach 'git\${IFS}push'", never = push)
    assertTrue(hidden == RuleVerdict.Ask("") || hidden is RuleVerdict.Never, "$hidden")
    assertEquals(RuleVerdict.Ask(""), verdict("git -c alias.x='!git push' x", never = push))
  }

  @Test
  fun `a message git is given is no command`() {
    val result = verdict("git commit -m 'git push later'", never = push)
    assertTrue(result == RuleVerdict.None || result is RuleVerdict.Ask, "$result")
  }
}
