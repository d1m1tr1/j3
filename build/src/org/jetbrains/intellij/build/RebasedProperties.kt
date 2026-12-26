// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
// Modified by j3.
package org.jetbrains.intellij.build

import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.plus
import org.jetbrains.intellij.build.BuildPaths.Companion.COMMUNITY_ROOT
import org.jetbrains.intellij.build.impl.createBuildContext
import org.jetbrains.intellij.build.impl.qodana.QodanaProductProperties
import org.jetbrains.intellij.build.io.copyDir
import org.jetbrains.intellij.build.io.copyFileToDir
import org.jetbrains.intellij.build.productLayout.CommunityModuleSets
import org.jetbrains.intellij.build.productLayout.CommunityProductFragments.platformCoreFragment
import org.jetbrains.intellij.build.productLayout.ProductModulesContentSpec
import org.jetbrains.intellij.build.productLayout.productModules
import java.nio.file.Files
import java.nio.file.Path

val MAVEN_ARTIFACTS_ADDITIONAL_MODULES: PersistentList<String> = persistentListOf(
  "intellij.tools.jps.build.standalone",
  "intellij.devkit.jps",
  "intellij.idea.community.build.tasks",
  "intellij.platform.debugger.testFramework",
  "intellij.platform.vcs.testFramework",
  "intellij.platform.externalSystem.testFramework",
  "intellij.platform.uast.testFramework",
  "intellij.maven.testFramework",
  "intellij.tools.reproducibleBuilds.diff",
  "intellij.space.java.jps",
) + JewelMavenArtifacts.STANDALONE.keys

internal fun createCommunityBuildContext(
  options: BuildOptions,
  projectHome: Path = COMMUNITY_ROOT.communityRoot, lifetime: BuildLifetime,
): BuildContext {
  return createBuildContext(
    projectHome = projectHome,
    productProperties = RebasedProperties(COMMUNITY_ROOT.communityRoot).apply {
      configureJ3Browser(options.targetOs, options.targetArch)
    },
    setupTracer = true,
    // j3: the macOS image is signed on this Mac when J3_MACOS_SIGN_IDENTITY and J3_MACOS_KEYCHAIN are set; else as before.
    proprietaryBuildTools = j3ProprietaryBuildTools(System.getenv(), COMMUNITY_ROOT.communityRoot),
    options = options,
    lifetime = lifetime,
  )
}


/**
 * we have renamed from `IdeaCommunityProperties` in the upstream repo and commented out stuff that's not relevant to the git client.
 *
 * to avoid upstream conflicts (and to make the code less confusing), we should probably create a separate subclass of
 * [JetBrainsProductProperties] for Rebased instead of modifying the intellij community one, but it was much easier to do it this way
 * because it's very difficult to narrow down which plugins depend on others when trying to cut out modules we don't want
 */
open class RebasedProperties(private val communityHomeDir: Path) : JetBrainsProductProperties() {
  init {
    configurePropertiesForAllEditionsOfIntelliJIdea(this)
    platformPrefix = "Rebased"
    applicationInfoModule = "intellij.idea.community.customization"
    scrambleMainJar = false
    useSplash = false
    buildCrossPlatformDistribution = true
    buildSourcesArchive = true
    runtimeDistribution = JetBrainsRuntimeDistribution.VANILLA

    imagesDirectoryPath = communityHomeDir.resolve("build/idea-community-images")

    productLayout.productImplementationModules = listOf(
      "intellij.platform.starter",
      "intellij.idea.community.customization",
    )

    productLayout.bundledPluginModules = REBASED_BUNDLED_PLUGINS + sequenceOf(
      "intellij.idea.customization.plugin",
      // j3: the IDE's own Java, Kotlin and Python plugins, for navigation in j3's file tabs, and what they need
      JavaPluginLayout.MAIN_MODULE_NAME,
      org.jetbrains.intellij.build.kotlin.KotlinPluginBuilder.MAIN_KOTLIN_PLUGIN_MODULE,
      // intellij.java.ui needs intellij.java.aetherDependencyResolver
      "intellij.java.aetherDependencyResolver.plugin",
      // intellij.java.execution.impl (needed by Kotlin) needs intellij.platform.smRunner
      "intellij.platform.testRunner.plugin",
      // the Python community plugin
      "intellij.python.community.plugin",
      // Python needs org.toml.lang
      "intellij.toml",
      // intellij.python.community.impl needs intellij.json
      "intellij.json",
      // intellij.python.community.impl.conda needs intellij.yaml
      "intellij.yaml",
      // from upstream:
      //"intellij.javaFX.community"
    )
    productLayout.pluginLayouts = lazy { getCommunityRepositoryPlugins() + persistentListOf(JavaPluginLayout.javaPlugin(), j3Plugin()) }

    productLayout.prepareCustomPluginRepositoryForPublishedPlugins = false
    productLayout.buildAllCompatiblePlugins = true

    // from upstream:
    //productLayout.pluginLayouts = lazy {
    //  getCommunityRepositoryPlugins() + persistentListOf(
    //    JavaPluginLayout.javaPlugin(),
    //    groovyPlugin()
    //  ) + androidPlugin()
    //}

    productLayout.skipUnresolvedContentModules = true

    mavenArtifacts.forIdeModules = true
    // from upstream:
    //mavenArtifacts.additionalModules += MAVEN_ARTIFACTS_ADDITIONAL_MODULES
    //mavenArtifacts.additionalModules += JewelMavenArtifacts.STANDALONE.keys
    mavenArtifacts.squashedModules += persistentListOf(
      "intellij.platform.util.base",
      "intellij.platform.util.base.multiplatform",
      "intellij.platform.util.zip",
    )
    mavenArtifacts.validateForMavenCentralPublication = { module ->
      JewelMavenArtifacts.isPublishedJewelModule(module) || JewelMavenArtifacts.isPublishedPlatformDependency(module)
    }
    mavenArtifacts.patchCoordinates = { module, coordinates ->
      when {
        JewelMavenArtifacts.isPublishedJewelModule(module) -> JewelMavenArtifacts.patchCoordinates(module, coordinates)
        else -> coordinates
      }
    }
    mavenArtifacts.patchDependencies = { module, dependencies ->
      when {
        JewelMavenArtifacts.isPublishedJewelModule(module) -> JewelMavenArtifacts.patchDependencies(module, dependencies)
        else -> dependencies
      }
    }
    mavenArtifacts.inlineModuleDependency = { module, dependency ->
      JewelMavenArtifacts.isPublishedJewelModule(module) && JewelMavenArtifacts.isInlinedLibraryModule(dependency)
    }
    mavenArtifacts.addPomMetadata = { module, model ->
      when {
        JewelMavenArtifacts.isPublishedJewelModule(module) -> JewelMavenArtifacts.addPomMetadata(module, model)
        JewelMavenArtifacts.isPublishedPlatformDependency(module) -> JewelMavenArtifacts.addPlatformPomMetadata(module, model)
      }
    }
    mavenArtifacts.isJavadocJarRequired = {
      JewelMavenArtifacts.isPublishedPlatformDependency(it) ||
      (JewelMavenArtifacts.isPublishedJewelModule(it) && it.name != "intellij.platform.jewel.intUi.decoratedWindow")
    }
    mavenArtifacts.validate = { context, artifacts ->
      JewelMavenArtifacts.validate(context, artifacts)
    }

    versionCheckerConfig = CE_CLASS_VERSIONS
    baseDownloadUrl = "https://download.jetbrains.com/idea/"
    buildDocAuthoringAssets = true

    @Suppress("SpellCheckingInspection")
    qodanaProductProperties = QodanaProductProperties("QDJVMC", "Qodana Community for JVM")
    additionalVmOptions = persistentListOf("-Dllm.show.ai.promotion.window.on.start=false")
  }

  /** How the plugin with the main module [module] is packed, where that is said here; null when its modules alone say it. */
  fun layoutOf(module: String): org.jetbrains.intellij.build.impl.PluginLayout? = productLayout.pluginLayouts.value.firstOrNull { it.mainModule == module }

  val bundlesJ3Browser: Boolean get() = "intellij.jcef.plugin" in productLayout.bundledPluginModules

  /**
   * Each build of j3 ships the Chromium of its own system and processor, except the one for Intel Macs. The plugin
   * builder takes the layout that fits, puts the jars in the indexes and keeps the framework links. On a Mac the
   * folder is said in the launcher's arguments; elsewhere the browser plugin itself says where it lies.
   */
  fun configureJ3Browser(targetOs: List<OsFamily>, arch: JvmArchitecture?) {
    if (targetOs.isEmpty() || bundlesJ3Browser) return
    val onlyMac = targetOs.singleOrNull() == OsFamily.MACOS
    if (onlyMac && arch != JvmArchitecture.aarch64) return
    val module = "intellij.jcef.plugin"
    if (onlyMac) {
      val layout = productLayout.pluginLayouts.value.single {
        it.mainModule == module && it.bundlingRestrictions.supportedOs.singleOrNull() == OsFamily.MACOS &&
        it.bundlingRestrictions.supportedArch.singleOrNull() == arch
      }
      additionalIdeJvmArguments += "-Djcef.native.bundle.path=\$APP_PACKAGE/Contents/plugins/${layout.directoryName}/jcef"
    }
    // The platform goes by the name of the Linux; j3 asks the system itself before it starts the engine (BrowserSandbox.kt).
    else additionalIdeJvmArguments += "-Dide.browser.jcef.sandbox.disable_linux_os_check=true"
    productLayout.bundledPluginModules += module
    additionalIdeJvmArguments += listOf(
      "-Djcef.remote.enabled=false",
      "-Dide.browser.jcef.osr.siteIsolation.disable=false",
      "-Dide.browser.jcef.debug.port=-1",
      "-Dide.browser.jcef.debug.port.random.enabled=false",
      "-Dide.browser.jcef.sandbox.enable=true",
      "-Djcef_skip_chromium_special_args=true",
      "-Dide.browser.jcef.component.update.disable=true",
      "-Dide.browser.jcef.run-under-superuser.allowed=false",
    )
  }

  override val baseFileName: String
    get() = "j3"

  override fun getProductContentDescriptor(): ProductModulesContentSpec = productModules {
    include(intellijCommunityBaseFragment(platformPrefix))
  }

  fun copyJ3Notices(targetDir: Path) {
    copyFileToDir(communityHomeDir.resolve("LICENSE.txt"), targetDir)
    copyFileToDir(communityHomeDir.resolve("NOTICE.txt"), targetDir)
  }

  override fun copyAdditionalFiles(targetDir: Path, context: BuildContext) {
    super.copyAdditionalFiles(targetDir, context)

    copyJ3Notices(targetDir)

    copyDir(
      sourceDir = context.paths.communityHomeDir.resolve("build/conf/ideaCE/common/bin"),
      targetDir = targetDir.resolve("bin"),
    )

    bundleExternalPlugins(context, targetDir)
  }

  protected open fun bundleExternalPlugins(context: BuildContext, targetDirectory: Path) {}

  override fun createWindowsCustomizer(projectHome: Path): WindowsDistributionCustomizer = ideaCommunityWindowsCustomizer(communityHomeDir)

  override fun createLinuxCustomizer(projectHome: Path): LinuxDistributionCustomizer = ideaCommunityLinuxCustomizer(communityHomeDir)

  override fun createMacCustomizer(projectHome: Path): MacDistributionCustomizer = ideaCommunityMacCustomizer(communityHomeDir)

  override fun getSystemSelector(appInfo: ApplicationInfoProperties, buildNumber: String): String {
    // The prefix must not end in a digit: it would run into the version, and one build step cuts the prefix at the first digit.
    return "J3App${appInfo.majorVersion}.${appInfo.minorVersionMainPart}"
  }

  override fun getBaseArtifactName(appInfo: ApplicationInfoProperties, buildNumber: String): String = "j3"

  override fun getOutputDirectoryName(appInfo: ApplicationInfoProperties): String = "idea-ce"
}

@Suppress("unused")
open class AndroidStudioProperties(communityHomeDir: Path) : RebasedProperties(communityHomeDir) {
  init {
    platformPrefix = "AndroidStudio"
    applicationInfoModule = "intellij.idea.android.customization"

    productLayout.productImplementationModules += "intellij.idea.android.customization"

    val defaultBundledPlugins = IDEA_BUNDLED_PLUGINS
      .removing("intellij.mcpserver.plugin")
      .removing("intellij.featuresTrainer")

    productLayout.bundledPluginModules = defaultBundledPlugins + persistentListOf(
      "intellij.android.compose-ide-plugin",
      "intellij.android.design-plugin.descriptor",
      "intellij.android.plugin.descriptor",
      "intellij.android.smali",
    )
  }

  override fun getProductContentDescriptor(): ProductModulesContentSpec = productModules {
    include(intellijCommunityBaseFragment(platformPrefix))
    // no community extensions
  }
}

/**
 * Base IntelliJ Community content fragment.
 * This fragment is composable - subclasses can include this and optionally add community extensions.
 */
fun intellijCommunityBaseFragment(platformPrefix: String? = null): ProductModulesContentSpec = productModules {
  if (platformPrefix == "AndroidStudio") {
    alias("com.intellij.modules.androidstudio")
  }

  // from upstream:
  //if (platformPrefix != "AndroidStudio") {
  //  alias("com.intellij.platform.ide.provisioner")
  //}
  //
  //include(CommunityProductFragments.javaIdeBaseFragment())
  // this is part of javaIdeBaseFragment but since we don't include that we need to include it here
  include(platformCoreFragment())
  // j3: the Java plugin's modules need the product to say it can host Java
  alias("com.intellij.modules.java-capable")
  // j3: the Python plugin needs the product to say it can host Python (upstream IDEA declares both)
  alias("com.intellij.modules.python-core-capable")
  alias("com.intellij.modules.python-in-non-pycharm-ide-capable")
  // j3: intellij.kotlin.injection needs the platform's language injection (Rebased cut it from ide.common)
  module("intellij.platform.langInjection")
  module("intellij.platform.langInjection.backend")

  // from upstream:
  //module("intellij.platform.coverage")
  //module("intellij.platform.coverage.agent")
  //module("intellij.xml.xmlbeans")
  module("intellij.libraries.log4j.to.slf4j")
  module("intellij.libraries.xmlbeans")
  //module("intellij.platform.ide.newUiOnboarding")
  //module("intellij.platform.ide.newUsersOnboarding")
  //module("intellij.ide.startup.importSettings")
  // the sqlite JDBC driver `importSettings` needs; private, so plugins bundle their own copy of it
  privateModule("intellij.libraries.sqlite")
  // Load-bearing product defaults stay core-time.
  // The com.intellij.idea.customization plugin holds only additive rows.
  module("intellij.platform.customization.min")
  module("intellij.idea.customization.base")
  if (platformPrefix == "AndroidStudio") {
    // Android Studio's bundled plugin set is managed externally, so this module stays in its core
    module("intellij.idea.customization.backend")
  }

  // from upstream:
  //module("intellij.platform.tips")
  //if (System.getProperty("idea.platform.prefix") == "AndroidStudio") {
  //  module("intellij.idea.android.customization")
  //}

  moduleSet(CommunityModuleSets.ideCommon())
  // from upstream:
  // the bundled Compose plugin needs the Compose runtime
  // j3: the Compose UI plugin (bundled for the j3 UI) needs the Compose runtime in the platform
  moduleSet(CommunityModuleSets.composeRuntime())
  //moduleSet(CommunityModuleSets.platformResourceDefaults())
  //moduleSet(CommunityModuleSets.rdCommon())

  embeddedModule("intellij.idea.community.ide.customization")

  module("intellij.platform.ide.nonModalWelcomeScreen")
  module("intellij.platform.ide.nonModalWelcomeScreen.frontend")
  module("intellij.platform.ide.nonModalWelcomeScreen.backend")
}

inline fun ideaCommunityWindowsCustomizer(
  projectHome: Path,
  configure: WindowsCustomizerBuilder.() -> Unit = {},
): WindowsDistributionCustomizer = windowsCustomizer(projectHome) {
  fileAssociations = emptyList()

  fullName { "j3" }
  installDirNameHandler { "j3" }

  configure()
}

inline fun ideaCommunityMacCustomizer(
  projectHome: Path,
  configure: MacCustomizerBuilder.() -> Unit = {},
): MacDistributionCustomizer = macCustomizer(projectHome) {
  urlSchemes = listOf("j3")
  associateIpr = false
  fileAssociations = emptyList()
  bundleIdentifier = "dev.j3.app"

  // j3: runs after the platform has written Info.plist from its template
  copyAdditionalFiles { targetDir, _, _ ->
    val infoPlist = targetDir.resolve("Info.plist")
    Files.writeString(infoPlist, j3InfoPlist(Files.readString(infoPlist), j3Version(projectHome)))
    // macOS takes the line of Get Info from these files before Info.plist, in the language of the user
    Files.newDirectoryStream(targetDir.resolve("Resources"), "*.lproj").use { languages ->
      for (strings in languages.map { it.resolve("InfoPlist.strings") }.filter { Files.isRegularFile(it) }) {
        Files.writeString(strings, j3InfoPlistStrings(Files.readString(strings)))
      }
    }
  }

  rootDirectoryName { _, _ -> "j3.app" }

  // Rebased bundles no Kotlin plugin / kotlinc binaries, so don't declare executable patterns for them
  // (os_specific_distributions fails the build on patterns that match no files).
  executableFilePatterns { base, _, _, _ ->
    base.filterNot { it == "plugins/**/*.sh" }
  }

  configure()
}

/** j3: as its modules say, and the small program between an agent and j3 in a jar of its own: Java starts it by that jar alone. */
private fun j3Plugin(): org.jetbrains.intellij.build.impl.PluginLayout = org.jetbrains.intellij.build.impl.PluginLayout.pluginAuto("intellij.j3") { spec ->
  spec.withModule("intellij.j3.bridge", "j3-bridge.jar")
}

/**
 * The version of j3: the one line of the file that the app shows its version from. [communityHome] is the root of the
 * repository. Fails when the file holds no version.
 */
fun j3Version(communityHome: Path): String {
  val file = communityHome.resolve("plugins/j3/resources/j3/version.txt")
  val version = Files.readString(file).trim()
  check(Regex("\\d+(\\.\\d+){1,3}").matches(version)) { "$file holds no version" }
  return version
}

/**
 * The `Info.plist` of the j3 bundle, from the one the platform writes for every product. Finder shows the [version] of
 * j3. `CFBundleVersion` stays the number of the build. The line that Finder shows
 * in Get Info names j3 and keeps the copyright of the platform. The bundle does not claim every kind of document.
 * The questions of macOS about private folders say who asks and that the user can refuse ([withPrivacyTexts]).
 * Fails when the platform's template no longer has what is rewritten here.
 */
fun j3InfoPlist(platformInfoPlist: String, version: String): String {
  val shortVersion = Regex("(<key>CFBundleShortVersionString</key>\\s*<string>)[^<]*(</string>)")
  check(shortVersion.containsMatchIn(platformInfoPlist)) { "Info.plist has no CFBundleShortVersionString" }
  val infoString = Regex("(<key>CFBundleGetInfoString</key>\\s*<string>)[^<]*(</string>)")
  check(infoString.containsMatchIn(platformInfoPlist)) { "Info.plist has no CFBundleGetInfoString" }
  val info = "j3 $version. Built on the IntelliJ Platform, Copyright JetBrains s.r.o. and contributors; see LICENSE.txt and NOTICE.txt."
  val withInfo = infoString.replace(shortVersion.replace(platformInfoPlist) { it.groupValues[1] + version + it.groupValues[2] }) { it.groupValues[1] + info + it.groupValues[2] }
  val allDocuments = Regex("\\s*<dict>(?:(?!</?dict>).)*<string>All documents</string>(?:(?!</?dict>).)*</dict>", RegexOption.DOT_MATCHES_ALL)
  check(allDocuments.containsMatchIn(withInfo)) { "Info.plist has no \"All documents\" type" }
  return withPrivacyTexts(allDocuments.replace(withInfo, ""))
}

/** What macOS says when a command wants to look into a private folder, a volume, Music or Photos. */
private const val LOOKS_HERE = "A command that an agent or you started in j3 wants to look here. Most work does not need it: you can refuse."

/** What macOS says the first time j3 writes to Downloads: Check for Updates saves a new version of j3 there (issue #18). */
private const val DOWNLOADS_HERE = "j3 saves a new version of j3 here when you download it, and a command that an agent or you started may look here. You can refuse."

/** The questions that a command which walks the disk brings up, and that the platform's template has. */
private val LOOK_QUESTIONS = listOf(
  "NSDesktopFolderUsageDescription", "NSDocumentsFolderUsageDescription", "NSDownloadsFolderUsageDescription",
  "NSNetworkVolumesUsageDescription", "NSRemovableVolumesUsageDescription",
)

/** The same for Music and Photos: the platform's template does not have them. */
private val ADDED_LOOK_QUESTIONS = listOf("NSAppleMusicUsageDescription", "NSPhotoLibraryUsageDescription")

/** Questions of another kind that the template has. Their texts keep their meaning and name j3 as the one that asks. */
private val OTHER_QUESTIONS = listOf(
  "NSCameraUsageDescription", "NSMicrophoneUsageDescription", "NSLocationUsageDescription", "NSBluetoothAlwaysUsageDescription",
  "NSAppleEventsUsageDescription", "NSLocalNetworkUsageDescription",
)

/**
 * [plist] with j3's texts for the privacy questions of macOS. The questions about folders, volumes, Music and Photos
 * get one text. The others say `j3` in place of `An application in j3`. Fails when a question is no longer there, or
 * when one of the others does not begin with j3 then.
 */
private fun withPrivacyTexts(plist: String): String {
  fun entry(key: String) = Regex("(<key>$key</key>\\s*<string>)[^<]*(</string>)")
  for (key in LOOK_QUESTIONS + OTHER_QUESTIONS) check(entry(key).containsMatchIn(plist)) { "Info.plist has no $key" }
  var texts = Regex("(<key>NS\\w+UsageDescription</key>\\s*<string>)An application in j3 ").replace(plist) { "${it.groupValues[1]}j3 " }
  for (key in OTHER_QUESTIONS) check(Regex("<key>$key</key>\\s*<string>j3\\b").containsMatchIn(texts)) { "Info.plist: $key does not say that j3 asks" }
  for (key in LOOK_QUESTIONS) texts = entry(key).replace(texts) { it.groupValues[1] + (if (key == "NSDownloadsFolderUsageDescription") DOWNLOADS_HERE else LOOKS_HERE) + it.groupValues[2] }
  for (key in ADDED_LOOK_QUESTIONS) {
    texts = if (entry(key).containsMatchIn(texts)) entry(key).replace(texts) { it.groupValues[1] + LOOKS_HERE + it.groupValues[2] }
    else texts.replaceFirst("<key>${LOOK_QUESTIONS.first()}</key>", "<key>$key</key>\n    <string>$LOOKS_HERE</string>\n    <key>${LOOK_QUESTIONS.first()}</key>")
  }
  return texts
}

/**
 * An `InfoPlist.strings` of the j3 bundle, from the one the platform writes: without its own line for Get Info and
 * without its privacy questions, so the texts of `Info.plist` ([j3InfoPlist]) are shown in every language. Fails when
 * the file has no such lines.
 */
fun j3InfoPlistStrings(platformStrings: String): String {
  fun lines(key: String) = Regex("^$key\\s*=.*(?:\\R+|\\z)", RegexOption.MULTILINE)
  for (key in LOOK_QUESTIONS + OTHER_QUESTIONS + "CFBundleGetInfoString") check(lines(key).containsMatchIn(platformStrings)) { "InfoPlist.strings has no $key" }
  val left = lines("NS\\w+UsageDescription").replace(lines("CFBundleGetInfoString").replace(platformStrings, ""), "")
  // The platform's files have no other text. A file with nothing in it is not valid, one with a comment is.
  return left.ifBlank { "/* The texts are in Info.plist. */\n" }
}

inline fun ideaCommunityLinuxCustomizer(
  projectHome: Path,
  configure: LinuxCustomizerBuilder.() -> Unit = {},
): LinuxDistributionCustomizer = linuxCustomizer(projectHome) {

  rootDirectoryName { _, _ -> "j3" }

  // Rebased bundles no Kotlin plugin / kotlinc binaries, so don't declare executable patterns for them
  // (os_specific_distributions fails the build on patterns that match no files).
  executableFilePatterns { base, _, _, _, _ ->
    base.filterNot { it == "plugins/**/*.sh" }
  }

  configure()
}
