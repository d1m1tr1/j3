# Edits outside `plugins/j3`

Every change j3 makes to files it does not own. Check this list when merging a new Rebased release branch.

| File | What changed | Why |
|---|---|---|
| `platform/platform-impl/src/com/intellij/openapi/wm/impl/customFrameDecorations/header/CustomWindowHeaderUtil.kt` | Read the optional `MainToolbar.frameHeight` before scaling a header with a toolbar. | Both j3 themes keep room for the toolbar in compact mode. Other themes keep their defaults. |
| `build/src/org/jetbrains/intellij/build/RebasedProperties.kt`, `build/tests/testSrc/org/jetbrains/intellij/build/J3BrowserPackagingTest.kt` | The separate Apple silicon build bundles `intellij.jcef.plugin`. It starts Chromium in the app with the sandbox and site isolation on and the debug port off. | The browser uses the platform plugin and its native files. Other targets keep their existing layouts. |
| `platform/build-scripts/src/org/jetbrains/intellij/build/impl/plugins/bundledPluginBuilder.kt`, `J3MacJcef.kt` in the same folder | The installer restores `CefApp.handleBeforeTerminate()` in the staged JCEF jar for j3 on Apple silicon. It checks the hashes of both classes first. | Native JCEF 263-b16 calls this missing method when the user quits. Check the callback on each JCEF update. Remove the change when the library supplies it. |
| `community-resources/resources/idea/RebasedApplicationInfo.xml` | Company, icons and product names set to j3 | Branding. File name and `platformPrefix = "Rebased"` are kept to limit merge conflicts |
| `community-resources/resources/idea/RebasedApplicationInfo.xml`, `community-resources/resources/j3_logo.png`, `j3_logo@2x.png` | Motto "A desk for coding agents"; the start picture is j3's icon on j3's ground, drawn by `plugins/j3/build/logo.swift` | The motto named the IntelliJ platform and the start picture was IDEA Community's. j3 shows no start picture today (`useSplash = false`): the file is there for the day it does |
| `community-resources/resources/j3.svg`, `j3_16.svg`, `j3_16@2x.svg` | New files; redrawn 2026-12-24 (#102): the grey tile with an uppercase J3, from `docs/design/2026-12-24-app-icon/final/` in the docs repository (`draw.swift` there draws them) | The icon the running app shows in its window and Dock. The `.icns` under `build/idea-community-images/mac/` is only what Finder shows |
| `build/src/org/jetbrains/intellij/build/RebasedProperties.kt` | `baseFileName` and `getBaseArtifactName` return `j3`; `getSystemSelector` returns `J3<major>.<minor>` instead of `IdeaIC…` | Packaged builds get their own name and settings folder, not IDEA Community's |
| `platform/platform-impl/update-checker/src/com/intellij/openapi/updateSettings/impl/UpdateChecker.kt` | `J3_PLATFORM_UPDATES_ENABLED = false`; `loadProductData` returns null when it is false | j3 has no update channel. Without this the app queried `api.github.com/repos/detachHead/rebased/releases/latest` at every start and could offer Rebased builds as updates. j3's own check is `plugins/j3/src/j3/update/`: its action takes the place of `CheckForUpdate` at the start (issue #18) |
| `idea/customization/base/src/RebasedExternalResourceUrls.kt` | Every address is null: bug reports, news, help, the list of keys, downloads, support, feedback. `productPageUrl` cannot be null in its base class: it fails when read | j3 has no pages on the web, and the inherited ones were JetBrains' and Rebased's. With no address the platform hides the entry. `productPageUrl` is read by the update code only, which is turned off (see `UpdateChecker.kt`) |
| `.idea/modules.xml` | Added `intellij.j3`, `intellij.j3.tests` and `intellij.j3.web` | Registers the j3 modules and the optional browser |
| `platform/build-scripts/src/org/jetbrains/intellij/build/BaseIdeaProperties.kt` | Added `"intellij.j3"` to `REBASED_BUNDLED_PLUGINS` | Bundles the j3 plugin into the app |
| `build/bazel-generated-file-list.txt`, `build/dev-dist-content/dev_dist_content_sets.bzl`, `build/dev-dist-launch/idea_community.launch.json`, `build/dev_dist_plan.bzl` | Regenerated, not hand-edited | Produced by `./build/jpsModelToBazelCommunityOnly.cmd` and `./bazel.cmd run //build:dev_dist_generator`. On a merge conflict, take upstream's version and rerun both |
| `platform/build-scripts/src/org/jetbrains/intellij/build/BaseIdeaProperties.kt` | Added `"intellij.platform.compose.plugin"` to `REBASED_BUNDLED_PLUGINS` | Rebased strips Compose; the j3 UI is written in Compose and Jewel |
| `build/src/org/jetbrains/intellij/build/RebasedProperties.kt` | Un-commented `moduleSet(CommunityModuleSets.composeRuntime())` | The Compose UI plugin needs the Compose runtime modules in the platform |
| `libraries/acp-kotlin-sdk/` (new module `intellij.libraries.acp.kotlin.sdk`) | New library module for `com.agentclientprotocol:acp-jvm:0.34.0` and `acp-model-jvm`, sha256-verified, modelled on `libraries/mcp-kotlin-sdk` | The agent protocol library. Registered in `.idea/modules.xml`; embedded by the j3 plugin as its own content module |
| `lib/BUILD.bazel`, `lib/MODULE.bazel` | Regenerated: download rules for the two ACP jars | Produced by `jpsModelToBazelCommunityOnly.cmd` |
| `platform/platform-impl/src/com/intellij/diagnostic/GithubIssueReporter.kt` | `submit` returns false when `bugReportUrl` is null instead of `!!` | With the bug-report URL nulled above, "Report to GitHub" in the error dialog would have thrown |
| `platform/build-scripts/licenses/src/CommunityLibraryLicenses.kt` | Licence entry for `com.agentclientprotocol.acp` (Apache 2.0, from its Maven POM) | The installer build refuses a bundled library without one |
| `build/src/org/jetbrains/intellij/build/RebasedProperties.kt` | macOS: bundle id `dev.j3.app`, URL scheme `j3`, app folder `j3.app`; settings selector `J3App<major>.<minor>` | A packaged j3 no longer collides with an installed Rebased |
| `build/idea-community-images/mac/product.icns`, `product_EAP.icns`; `linux/product_128.png`, `product_128_EAP.png`; `win/product.ico`, `product_EAP.ico`, `install.ico`, `uninstall.ico`, `headerlogo.bmp`, `logo.bmp` in the same folder | Replaced with j3's icon (since 2026-12-24, #102: `docs/design/2026-12-24-app-icon/final/` in the docs repository, where `FILES.md` names each target and `build.sh` makes them anew) | App icon, launchers and the installer of Windows |
| `platform/build-scripts/src/org/jetbrains/intellij/build/impl/BuildTasksImpl.kt` | `ideaPropertiesSettingsDir` removes the version at the end of the selector, not the first digits it finds | With the selector `J3App263.7307` the first digits are the `3` of the name, and the path examples in `idea.properties` came out as `JApp263.7307` |
| `MODULE.bazel`, `MODULE.bazel.lock` | `rules_jvm_external` 6.10 comes from the tag's source archive on GitHub (`archive_override`, own sha256), not from its release archive through the registry; the same four patches. The lock file loses the registry's two lines for it | On 2026-12-13 GitHub's file server refused the release archive with `618 jwt-not-provided`, from CI and from a Mac, so no build could start. The source archive holds the same files and the same `MODULE.bazel`. On a merge, keep upstream's version when its release archive downloads again |
| `plugins/terminal/src/org/jetbrains/plugins/terminal/AbstractTerminalRunner.java` | The handoff of a new `TtyConnector` to its widget closes the connector when the widget or the project is disposed, and runs also for a disposed project | The shell is made off the UI thread before the handoff. A terminal that was ended meanwhile dropped the connector unclosed, and the shell ran on. j3 ends terminals with their threads, so it meets this |
| `build/idea-community-images/mac/dmg_background.tiff` | Redrawn by `plugins/j3/build/dmg-background.swift`: j3's dark ground, a panel behind the two icons, an arrow, a grey band behind each name. No words | The picture of the installer window named JetBrains. Redraw it with `swift plugins/j3/build/dmg-background.swift build/idea-community-images/mac/dmg_background.tiff` |
| `build/src/org/jetbrains/intellij/build/RebasedProperties.kt` | macOS: no `.ipr` association; `j3InfoPlist` rewrites the bundle's `Info.plist` after the platform wrote it: `CFBundleShortVersionString` is the version of j3 (`j3Version`, from `plugins/j3/resources/j3/version.txt`) and `CFBundleVersion` stays the platform's build; `CFBundleGetInfoString` names j3 with that version and keeps the platform's copyright, and the "All documents" type is removed. The texts of the privacy questions of macOS are j3's: one for folders, volumes, Music and Photos (the last two are added), and `j3` in place of `An application in j3` in the others. `j3InfoPlistStrings` takes the Get Info line and the privacy questions out of each `Resources/*.lproj/InfoPlist.strings`, which macOS reads before `Info.plist`. Windows name and folder `j3`; Linux folder `j3` | The bundle said "Copyright JetBrains" as if j3 were theirs, showed the platform's version (263.7307) as j3's in Finder, and claimed IDEA project files and every document. The question of macOS did not say that a command of an agent asks, nor that the user can refuse. The template `platform/build-scripts/resources/mac/Contents/Info.plist` is shared by all products and is not edited. `j3InfoPlist` and `j3InfoPlistStrings` fail the build when the template no longer has what they rewrite |
| `platform/platform-api/resources/messages/IdeBundle.properties` | "Rebased" is "j3" in the 12 lines where Rebased had put its name: the restart question, the leftover-folders texts, four settings labels, two update labels, a badge | These are texts of dialogs. The platform has no way to replace a text of its bundles from a plugin. The names of actions that said Rebased are set from `plugins/j3/src/j3/ui/ForeignEntries.kt` instead, without an edit |
| `platform/platform-impl/src/com/intellij/ide/ui/AppearanceConfigurable.kt` | `J3_MORE_THEMES_FROM_MARKETPLACE = false`: the list of themes on the Appearance page has no "Get More Themes" entry | The entry opens the plugin shop of JetBrains. The page adds it to the list inside its own class, after the themes that `ThemeListProvider` gives: j3 replaces that provider, and cannot reach this entry |
| `platform/platform-impl/initial-config-import/src/com/intellij/openapi/application/ConfigImportHelper.java` | `j3MarketplaceOn`: the plugin part of the first-start settings migration asks the plugin host (broken plugins, updates, downloads) only when `"pluginMarketplace": true` is in `settings.json` of the j3 home; otherwise plugins are migrated as they are | The migration of a packaged app's first start asked `plugins.jetbrains.com` and `downloads.marketplace.jetbrains.com` before any j3 code runs, with the marketplace off. Seen and checked by the dev check `p12 import-hosts` |
| `build/src/org/jetbrains/intellij/build/RebasedProperties.kt` | `bundledPluginModules` adds the Java plugin (`JavaPluginLayout.MAIN_MODULE_NAME`), Kotlin (`KotlinPluginBuilder.MAIN_KOTLIN_PLUGIN_MODULE`), `intellij.python.community.plugin`, and what they need: `intellij.java.aetherDependencyResolver.plugin`, `intellij.platform.testRunner.plugin`, `intellij.toml`, `intellij.json`, `intellij.yaml`. `pluginLayouts` adds `JavaPluginLayout.javaPlugin()`. `intellijCommunityBaseFragment` adds the aliases `com.intellij.modules.java-capable`, `python-core-capable`, `python-in-non-pycharm-ide-capable` and the modules `intellij.platform.langInjection`, `intellij.platform.langInjection.backend` | The user's decision of 2026-12-02: navigation in Java, Kotlin and Python files goes through the IDE's own plugins. Each line was needed for a plugin to load (measured on the throwaway branch `j3/measure-kotlin`): Rebased cut the aliases and language injection, and the Java plugin's layout is not in the community list. Their other UI is taken out at the start (`plugins/j3/src/j3/ui/ForeignEntries.kt`, `removeLanguageEntries`) |
| `java/vcs/resources/intellij.java.vcs.xml` | The `Vcs.VcsClone` reference no longer adds the action to `ProjectWidget.Actions` | Rebased moved this placement into the platform's own `VcsActions.xml` ("upstream this is defined in the java plugin"), and left the Java plugin's in place. With the Java plugin bundled the action was put in the group twice; round 6 of the measurement removed the second |
| `build/dev-dist-content/dev_dist_content_sets.bzl`, `build/dev-dist-descriptors/` (new: `intellij.compose.ide.plugin`, `intellij.groovy`, `intellij.platform.testRunner.plugin`), `build/dev-dist-launch/idea_community.launch.json`, `build/dev-dist-product-descriptors/BUILD.bazel`, `build/dev_dist_fragment_inputs.bzl`, the `BUILD.bazel` of `java/plugin`, `platform/smRunner`, `platform/testRunner`, `platform/tracing-ide`, `plugins/ByteCodeViewer`, `plugins/IntelliLang`, `plugins/commander`, `plugins/compose`, `plugins/groovy`, `plugins/java-i18n`, `plugins/kotlin/scripting-plugin`, `plugins/rareJavaRefactorings`; `java/plugin/intellij.java.plugin.dev-plan.json` removed | Regenerated by `./bazel.cmd run //build:dev_dist_generator` after the change above, not hand-edited | The dev build takes its plugins from this file: without the new lines the dev build has no Java, Kotlin or Python |
| (licences) | Nothing added | The three plugins are Apache 2.0, as the platform, and are covered by its `LICENSE.txt` and `NOTICE.txt`. The libraries they bundle already have their entries in `CommunityLibraryLicenses.kt` (upstream IDEA bundles the same plugins); the installer build refuses a bundled library without one, and it passed |
| `lib/BUILD.bazel`, `lib/MODULE.bazel` | Regenerated, not hand-edited: the download rules of `pdfbox-2.0.24.jar` and `fontbox-2.0.24.jar` (and their sources) moved, and a target `j3-pdfbox` was added. The pins and the sha256 sums are the ones flexmark already used | Produced by `jpsModelToBazelCommunityOnly.cmd` after `intellij.j3.iml` got the module library `pdfbox` (M.4, the PDF tab) and a dependency on `intellij.libraries.commons.logging`, which PDFBox logs through and the platform already embeds |
| `platform/build-scripts/licenses/src/CommunityLibraryLicenses.kt` | Licence entry for `pdfbox` (Apache PDFBox 2.0.24 with FontBox, Apache 2.0, https://pdfbox.apache.org) | The installer build refuses a bundled library without one. j3 bundles the library in `lib/pdfbox.jar` of its plugin; the dev build's `plugins/j3/BUILD.bazel` was regenerated by `dev_dist_generator` for it |
| `plugins/textmate/src/org/jetbrains/plugins/textmate/TextMateServiceImpl.kt` | `registerLanguageSupport` keeps a grammar's extensions in small letters, as it already kept its file names | The extensions are looked up in small letters, so a grammar that gives one in capitals was never used: R's gives `.R` only, and every `.r`/`.R` file was plain. Seen by the dev check `p16 highlight` |
| `platform/build-scripts/licenses/src/CommunityLibraryLicenses.kt` | Licence entries for the 15 grammars j3 ships (`attachedTo = "intellij.j3"`): Astro, Better Jinja, ElixirLS, GraphQL, Haskell (BSD 3-Clause), Laravel Blade, Nix IDE, OCaml Platform (ISC), Rainbow CSV, Ruby LSP (ERB), Scala, Solidity, Svelte, vscode-proto3, Zig; the others MIT. Each links its licence at the commit the grammar was taken from | The grammars are in `plugins/j3/resources/j3/grammars`, each folder with its licence file; the installer build lists what it bundles from this file. No grammar is in `plugins/textmate` |
| `platform/build-scripts/licenses/src/CommunityLibraryLicenses.kt` | Licence entries for the Codex ACP adapter and the 22 packages that are compiled into its one file (`attachedTo = "intellij.j3"`): MIT, ISC, BSD 3-Clause and Apache 2.0 | The file is `plugins/j3/resources/j3/adapters/codex-acp/codex-acp.mjs`, with its `LICENSE` and the texts of the others in `LICENSES.txt`; the installer build lists what it bundles from this file. `tools/adapters.sh` of the documents' repository makes all three |
| `build/src/org/jetbrains/intellij/build/J3MacSigning.kt` (new), `build/tests/testSrc/org/jetbrains/intellij/build/J3MacSigningTest.kt` (new), `build/mac/j3-entitlements.plist` (moved from `.github/macos/entitlements.plist`) | j3's `SignTool`: when `J3_MACOS_SIGN_IDENTITY` and `J3_MACOS_KEYCHAIN` are set, macOS files are signed on this Mac with `/usr/bin/codesign --force --timestamp --options runtime --keychain … --sign …`, executables and bundles with j3's entitlements; the app's `.sit` is unpacked, its nested bundles (the Java runtime, helpers) signed inside out, then the app, and packed again with `ditto`. Windows and Linux files are left alone. The identity is never in a log: the platform is given a placeholder identity | The release's macOS image is signed through the platform's own path, which signs native files inside jars as they are packed and rebuilds the jar indexes; a shell pass over the finished app could not |
| `build/src/org/jetbrains/intellij/build/RebasedProperties.kt` | `createCommunityBuildContext` passes `j3ProprietaryBuildTools(System.getenv(), …)`: the platform's `ProprietaryBuildTools.DUMMY` unless both variables are set | Gives the build j3's signing tool only when asked |
| `build/src/OpenSourceCommunityInstallersBuildTarget.kt` | `MAC_SIGN_STEP` is skipped unless `j3SignsMac`; then `MAC_NOTARIZE_STEP` is skipped instead | The platform's notarization goes through JetBrains' service; the release workflow notarizes the .dmg itself. Without the variables the options are as before |
| `platform/build-scripts/src/org/jetbrains/intellij/build/impl/nativeLib.kt` | In `SignNativeFileMode.ENABLED`, a `getPresignedLibraryFile` that returns null (which `SignTool` documents as "not fatal") has the library unpacked and signed here, as `PREPARE` does, instead of failing the build | j3 has no server of presigned libraries. JetBrains' tool, which returns a file, goes the way it went |
| `plugins/git4idea/backend/src/remote/hosting/gitAsyncExtensions.kt` | `J3_DISCOVERS_HOSTING_SERVERS = false`: `discoverServers` gives nothing when it is false | The GitHub and GitLab plugins asked the host of every remote of a repository, over HTTPS and HTTP, whether it is a server of theirs, as soon as a window had the repository and with no action of the user. Both go through this one function, from several places of their own (tool windows, review services, actions). github.com, gitlab.com and the servers of accounts the user added are known without asking, and stay. Seen and kept off by the dev check `net-watch`, which gives the dev repository a remote on `net-watch.j3.invalid` |
| `platform/platform-impl/src/com/intellij/platform/ide/bootstrap/StartupErrorReporter.java` | `J3_REPORTS_TO_JETBRAINS = false`: the window of an error at the start has `Close` and `Reset` only, no `Report` and no link to a support page | `Report` sent the error and the app's logs to JetBrains (`ea-report.jetbrains.com`, `uploads.jetbrains.com`), and the link opened a page of theirs. The window is shown before any plugin is loaded, so j3's own code cannot reach it. Checked by `QuietPlatformTest` |
| `platform/platform-api/src/com/intellij/ide/ui/LafManager.java`, `platform/platform-impl/src/com/intellij/ide/ui/laf/LafManagerImpl.kt` | `getPreferredLightThemeId()` (internal), the light twin of the existing `getPreferredDarkThemeId()` | j3's Light moved to the light theme with a light header (`plugins/j3/src/j3/ui/J3Theme.kt`). A user whose theme follows the system keeps the old Light as the preferred light theme, and the platform put it back at the next change of the system; without a getter j3 cannot see that preference to move it |
| `platform/built-in-server/src/org/jetbrains/io/SubServer.kt` | `J3_SERVER_LOOPBACK_ONLY = true`: a listener on a port of its own binds 127.0.0.1 also when the saved setting "can accept external connections" is on | The main built-in server is on 127.0.0.1 always; the second listener (a custom port) was on every interface with that setting. j3 has no page for the setting and serves nothing to another machine. The listener's manager cannot be taken out from j3: `BuiltInServerOptions` fails without it. Checked by `QuietPlatformTest` |
| `plugins/git4idea/backend/src/commit/signing/PinentryService.kt` | The listener for git's question for the passphrase of a signing key binds the loopback address, not every interface | It is opened when a commit is signed with the platform's own pinentry. On every interface, another machine could have had the app show a passphrase prompt. Found by Codex on `cd12c84ed1`. No test in j3's suite: git's module is not on its path |
| `build/src/org/jetbrains/intellij/build/RebasedProperties.kt` | `withPrivacyTexts`: `NSDownloadsFolderUsageDescription` gets its own text (`DOWNLOADS_HERE`): j3 saves a new version of j3 there, and a command may look there | Check for Updates (issue #18) downloads to Downloads; the shared text spoke only of commands |

Note on `dev_dist_content_sets.bzl`: regenerating also removed `intellij.grid.plugin` from the bundled set. That is not a j3 change. Rebased had already commented it out of the bundle (`ProductModulesLayout.kt:97`) and its committed generated file was stale.

Note: `IDEA_BUNDLED_PLUGINS` extends `REBASED_BUNDLED_PLUGINS`, so `intellij.j3` is also listed for the IDEA and Android Studio property sets. Those products are not built here.

## Not yet rebranded (packaging, later plan)

A packaged j3 built today would still identify as Rebased or IDEA in these places:
- `build/src/org/jetbrains/intellij/build/RebasedProperties.kt`: `getOutputDirectoryName` = `idea-ce` (a folder of the build, not of the app); `baseDownloadUrl` is JetBrains' (written to the bill of materials only).
- The build number keeps the product code `IC-`. It is shown by `CFBundleVersion` (System Information, not Finder's Get Info), `product-info.json`, `build.txt` and the log.

## Licence and notices

j3 is an independent project. The repository and the app include the Apache License 2.0 text from `9691014c2d11^:LICENSE.txt`.
`NOTICE.txt` keeps the credits for IntelliJ IDEA and Rebased. Third-party components keep their own terms.
`RebasedProperties.copyAdditionalFiles` copies both files to the distribution. The Tests workflow checks the licence digest.
`build/tests/testSrc/org/jetbrains/intellij/build/J3LicenseTest.kt` checks the source text, credits and packaged copies.
The release workflow calls `build/mac/j3-sign-dmg.sh`. Its fake runner is `build/mac/test-j3-sign-dmg.sh`.

### Files without inline change notices

Compare with Rebased at `d56aa7c417a0`. Changed source files carry a modification notice near the top.
The README is maintained separately. Keep the licence text verbatim. The notice file identifies the changes itself.
The following generated files, IDE model files and binary assets carry their notice here.
The list includes new generated descriptors, the ACP module file and new pictures.

- `.github/assets/screenshot.png`
- `.idea/modules.xml`
- `MODULE.bazel.lock`
- `build/bazel-generated-file-list.txt`
- `build/dev-dist-content/dev_dist_content_sets.bzl`
- `build/dev-dist-descriptors/intellij.compose.ide.plugin/BUILD.bazel`
- `build/dev-dist-descriptors/intellij.groovy/BUILD.bazel`
- `build/dev-dist-descriptors/intellij.java.plugin/BUILD.bazel`
- `build/dev-dist-descriptors/intellij.platform.testRunner.plugin/BUILD.bazel`
- `build/dev-dist-launch/idea_community.launch.json`
- `build/dev-dist-product-descriptors/BUILD.bazel`
- `build/dev_dist_fragment_inputs.bzl`
- `build/dev_dist_module_sets.bzl`
- `build/dev_dist_plan.bzl`
- `build/idea-community-images/mac/dmg_background.tiff`
- `build/idea-community-images/mac/product.icns`
- `build/idea-community-images/mac/product_EAP.icns`
- `community-resources/resources/j3_logo.png`
- `community-resources/resources/j3_logo@2x.png`
- `java/plugin/BUILD.bazel`
- `lib/BUILD.bazel`
- `lib/MODULE.bazel`
- `libraries/acp-kotlin-sdk/BUILD.bazel`
- `libraries/acp-kotlin-sdk/intellij.libraries.acp.kotlin.sdk.iml`
- `platform/smRunner/BUILD.bazel`
- `platform/smRunner/dashboard/BUILD.bazel`
- `platform/testRunner/BUILD.bazel`
- `platform/testRunner/plugin/BUILD.bazel`
- `platform/tracing-ide/BUILD.bazel`
- `plugins/ByteCodeViewer/BUILD.bazel`
- `plugins/IntelliLang/BUILD.bazel`
- `plugins/IntelliLang/backend/BUILD.bazel`
- `plugins/commander/BUILD.bazel`
- `plugins/compose/BUILD.bazel`
- `plugins/compose/intellij.compose.ide.plugin.gradleTooling/BUILD.bazel`
- `plugins/compose/intellij.compose.ide.plugin.shared/BUILD.bazel`
- `plugins/groovy/BUILD.bazel`
- `plugins/groovy/ant/BUILD.bazel`
- `plugins/groovy/byteCodeViewer/BUILD.bazel`
- `plugins/groovy/intellij.groovy.copyright/BUILD.bazel`
- `plugins/groovy/langInjection/BUILD.bazel`
- `plugins/groovy/spock/BUILD.bazel`
- `plugins/groovy/structuralsearch-groovy/BUILD.bazel`
- `plugins/java-i18n/BUILD.bazel`
- `plugins/kotlin/scripting-plugin/BUILD.bazel`
- `plugins/rareJavaRefactorings/BUILD.bazel`
