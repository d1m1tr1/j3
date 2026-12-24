package org.jetbrains.intellij.build

import org.jetbrains.intellij.build.BuildPaths.Companion.COMMUNITY_ROOT
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

class J3LicenseTest {
  @Test
  fun `the app includes the Apache license and the original credits`(@TempDir target: Path) {
    val root = COMMUNITY_ROOT.communityRoot
    val license = Files.readAllBytes(root.resolve("LICENSE.txt"))
    val digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(license))
    assertEquals("cfc7749b96f63bd31c3c42b5c471bf756814053e847c10f3eb003417bc523d30", digest)
    val notice = Files.readString(root.resolve("NOTICE.txt"))
    for (credit in listOf("Copyright (C) JetBrains s.r.o.", "https://github.com/DetachHead/rebased", "j3 is an independent project")) {
      assertTrue(credit in notice, credit)
    }
    RebasedProperties(root).copyJ3Notices(target)
    for (name in listOf("LICENSE.txt", "NOTICE.txt")) {
      assertEquals(-1L, Files.mismatch(root.resolve(name), target.resolve(name)), name)
    }
  }
}
