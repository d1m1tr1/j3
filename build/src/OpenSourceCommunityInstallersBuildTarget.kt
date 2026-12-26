// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
// Modified by j3.

import org.jetbrains.intellij.build.BuildLifetime
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.intellij.build.BuildOptions
import org.jetbrains.intellij.build.OsFamily
import org.jetbrains.intellij.build.buildCommunityStandaloneJpsBuilder
import org.jetbrains.intellij.build.createCommunityBuildContext
import org.jetbrains.intellij.build.impl.buildDistributions
import org.jetbrains.intellij.build.telemetry.TraceManager.spanBuilder
import org.jetbrains.intellij.build.telemetry.use

@ApiStatus.Internal
object OpenSourceCommunityInstallersBuildTarget {
  /**
   * The steps that are excessive because the results are never published by `.github/workflows/IntelliJ_IDEA.yml`.
   * Also, skipping them allows sparing the GitHub runner's disk space.
   */
  private val BUILD_STEPS_DISABLED_FOR_GITHUB_ACTIONS: Set<String> = setOf(
    BuildOptions.CROSS_PLATFORM_DISTRIBUTION_STEP,
    BuildOptions.SOURCES_ARCHIVE_STEP,
    BuildOptions.ARCHIVE_PLUGINS,
  )

  val OPTIONS: BuildOptions = BuildOptions().apply {
    // do not bother external users about clean/incremental
    // just remove out/ directory for clean build
    incrementalCompilation = true
    useCompiledClassesFromProjectOutput = false
    // j3: macOS is signed when the build is given an identity (J3MacSigning.kt); the release workflow notarizes the .dmg itself.
    // A local build (development mode) skips signing on its own: asked for, it is signed there too.
    if (org.jetbrains.intellij.build.j3SignsMac(System.getenv())) {
      buildStepsToSkip -= BuildOptions.MAC_SIGN_STEP
      buildStepsToSkip += BuildOptions.MAC_NOTARIZE_STEP
    }
    else buildStepsToSkip += BuildOptions.MAC_SIGN_STEP
    buildStepsToSkip += BuildOptions.WIN_SIGN_STEP
    // j3: asked for with -Dj3.build.windows.installer=true, the installer is built on a Mac too, to try it before a release.
    if (OsFamily.currentOs == OsFamily.MACOS && !java.lang.Boolean.getBoolean("j3.build.windows.installer")) {
      // generally not needed; doesn't work well on build agents
      buildStepsToSkip += BuildOptions.WINDOWS_EXE_INSTALLER_STEP
    }
  }

  @JvmStatic
  fun main(args: Array<String>) {
    BuildLifetime().use { lifetime ->

      val options = OPTIONS.copy(buildStepsToSkip = OPTIONS.buildStepsToSkip + BUILD_STEPS_DISABLED_FOR_GITHUB_ACTIONS)
      val context = createCommunityBuildContext(options, lifetime = lifetime)
      context.compileModules(moduleNames = null, includingTestsInModules = listOf("intellij.platform.jps.build.tests"))
      buildDistributions(context)
      spanBuilder("build standalone JPS").use {
        buildCommunityStandaloneJpsBuilder(targetDir = context.paths.artifactDir.resolve("jps"), context)
      }

    }
  }
}
