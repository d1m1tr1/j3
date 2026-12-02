package j3.ui.chat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ScriptNamesTest {
  @Test
  fun `the interpreter of a shebang names the file of its language`() {
    val expected = mapOf(
      "#!/bin/bash" to "a.sh", "#!/bin/sh -e" to "a.sh", "#!/usr/bin/env bash" to "a.sh", "#!/usr/bin/env zsh" to "a.sh",
      "#!/usr/bin/env fish" to "a.sh", "#! /bin/dash" to "a.sh", "#!/usr/bin/env python3" to "a.py", "#!/usr/bin/python3.12 -u" to "a.py",
      "#!/usr/bin/env python" to "a.py", "#!/usr/bin/env node" to "a.js", "#!/usr/local/bin/node --harmony" to "a.js",
      "#!/usr/bin/env -S deno run --allow-net" to "a.ts", "#!/usr/bin/env ts-node" to "a.ts", "#!/usr/bin/env bun" to "a.ts",
      "#!/usr/bin/env ruby" to "a.rb", "#!/usr/bin/perl -w" to "a.pl", "#!/usr/bin/env php" to "a.php", "#!/usr/bin/env lua5.4" to "a.lua",
      "#!/usr/bin/env groovy" to "a.groovy", "#!/usr/bin/make -f" to "Makefile", "#!/usr/bin/env pwsh" to "a.ps1",
      "#!/usr/bin/env Rscript" to "a.r", "#!/usr/bin/env -S kotlin" to "a.kts", "#!/usr/bin/env swift" to "a.swift",
      "#!/usr/bin/env FOO=1 python3" to "a.py", "#!/usr/bin/env -i PATH=/bin bash" to "a.sh",
    )
    for ((line, file) in expected) assertEquals(file, scriptFile(line), line)
  }

  @Test
  fun `a first line that is no shebang, or names nothing j3 colours, names nothing`() {
    for (line in listOf(null, "", "# a comment", "#!", "#!   ", "#!/usr/bin/env", "#!/usr/bin/env -S", "#!/usr/bin/awk -f", "  #!/bin/bash",
                        "#!/bin/../../etc/passwd", "#!/usr/bin/env ../../bash")) {
      assertNull(scriptFile(line), line.toString())
    }
  }

  @Test
  fun `env's long flag for a setting to take away, and a quoted interpreter, are read as env reads them`() {
    assertEquals("a.py", scriptFile("#!/usr/bin/env --unset NAME python3"))
    assertEquals("a.py", scriptFile("#!/usr/bin/env -u NAME python3"))
    assertEquals("a.py", scriptFile("#!/usr/bin/env -S \"python3\" -u"))
    assertEquals("a.sh", scriptFile("#!/usr/bin/env -S 'bash' -e"))
  }

  @Test
  fun `only the start of a long first line is read`() {
    assertNull(scriptFile("#!/usr/bin/env " + "-x ".repeat(200) + "bash"))
    assertEquals("a.sh", scriptFile("#!/bin/bash " + "x".repeat(100_000)))
  }

  @Test
  fun `names the platform reads as patterns only stand for their language`() {
    val expected = mapOf(
      "Dockerfile.dev" to "Dockerfile", "dockerfile.prod" to "Dockerfile", "Containerfile.ci" to "Dockerfile",
      "Jenkinsfile.prod" to "Jenkinsfile", "Jenkinsfile-nightly" to "Jenkinsfile", ".env.local" to ".env", ".env.production" to ".env",
    )
    for ((name, file) in expected) assertEquals(file, languageFileOf(name, null), name)
    for (name in listOf("Dockerfile", "Jenkinsfile", ".env", "Dockerfile.", "notes.txt", "main.kt", "Makefile", "my.env.local", ".envrc")) {
      assertNull(languageFileOf(name, null), name)
    }
  }

  @Test
  fun `a file with no extension is told by its shebang, one with an extension is not`() {
    assertEquals("a.sh", languageFileOf("deploy", "#!/usr/bin/env bash"))
    assertEquals("a.py", languageFileOf("manage", "#!/usr/bin/env python3"))
    assertEquals("a.sh", languageFileOf(".myrc", "#!/bin/zsh"))
    assertNull(languageFileOf("notes.txt", "#!/bin/bash"))
    assertNull(languageFileOf("deploy", "echo hi"))
    assertNull(languageFileOf("deploy", null))
    // A pattern wins over the first line.
    assertEquals("Dockerfile", languageFileOf("Dockerfile.dev", "#!/bin/bash"))
  }

  @Test
  fun `the name a diff side is coloured by keeps a name the platform knows, and gives one where it does not`() {
    assertEquals("Main.kt", colourName("src/Main.kt", "#!/bin/bash"))
    assertEquals("a.sh", colourName("bin/deploy", "#!/usr/bin/env bash"))
    assertEquals("Dockerfile", colourName("docker/Dockerfile.dev", null))
    assertEquals("deploy", colourName("bin/deploy", "echo hi"))
    assertEquals("", colourName("", null))
  }

  @Test
  fun `a fence with no word is told by the shebang of its code, a fence with a word by its word`() {
    assertEquals("a.sh", blockFile("", "#!/usr/bin/env bash\necho hi"))
    assertEquals("Shell", blockLabel("", "#!/usr/bin/env bash\necho hi"))
    assertEquals("a.py", blockFile("python", "#!/usr/bin/env bash\necho hi"))
    assertNull(blockFile("console", "#!/usr/bin/env bash\necho hi"))
    assertEquals("Text", blockLabel("console", "#!/usr/bin/env bash"))
    assertNull(blockFile("", "echo hi"))
    assertEquals("Text", blockLabel("", "echo hi"))
  }
}
