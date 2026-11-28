# Edits outside `plugins/j3`

Every change j3 makes to files it does not own. Check this list when merging a new Rebased release branch.

| File | What changed | Why |
|---|---|---|
| `community-resources/resources/idea/RebasedApplicationInfo.xml` | Company, icons and product names set to j3 | Branding. File name and `platformPrefix = "Rebased"` are kept to limit merge conflicts |
| `community-resources/resources/idea/RebasedApplicationInfo.xml`, `community-resources/resources/j3_logo.png`, `j3_logo@2x.png` | Motto "A desk for coding agents"; the start picture is j3's icon on j3's ground, drawn by `plugins/j3/build/logo.swift` | The motto named the IntelliJ platform and the start picture was IDEA Community's. j3 shows no start picture today (`useSplash = false`): the file is there for the day it does |
| `community-resources/resources/j3.svg`, `j3_16.svg`, `j3_16@2x.svg` | New files; redrawn 2026-11-26 after the user's icon (`docs/assets/j3-icon.png`) | The icon the running app shows in its window and Dock. The `.icns` under `build/idea-community-images/mac/` is only what Finder shows |
| `build/src/org/jetbrains/intellij/build/RebasedProperties.kt` | `baseFileName` and `getBaseArtifactName` return `j3`; `getSystemSelector` returns `J3<major>.<minor>` instead of `IdeaIC…` | Packaged builds get their own name and settings folder, not IDEA Community's |
| `platform/platform-impl/update-checker/src/com/intellij/openapi/updateSettings/impl/UpdateChecker.kt` | `J3_PLATFORM_UPDATES_ENABLED = false`; `loadProductData` returns null when it is false | j3 has no update channel. Without this the app queried `api.github.com/repos/detachHead/rebased/releases/latest` at every start and could offer Rebased builds as updates |
| `idea/customization/base/src/RebasedExternalResourceUrls.kt` | Every address is null: bug reports, news, help, the list of keys, downloads, support, feedback. `productPageUrl` cannot be null in its base class: it fails when read | j3 has no pages on the web, and the inherited ones were JetBrains' and Rebased's. With no address the platform hides the entry. `productPageUrl` is read by the update code only, which is turned off (see `UpdateChecker.kt`) |
| `.idea/modules.xml` | Added `intellij.j3` and `intellij.j3.tests` | Registers the j3 modules |
| `platform/build-scripts/src/org/jetbrains/intellij/build/BaseIdeaProperties.kt` | Added `"intellij.j3"` to `REBASED_BUNDLED_PLUGINS` | Bundles the j3 plugin into the app |
| `build/bazel-generated-file-list.txt`, `build/dev-dist-content/dev_dist_content_sets.bzl`, `build/dev-dist-launch/idea_community.launch.json`, `build/dev_dist_plan.bzl` | Regenerated, not hand-edited | Produced by `./build/jpsModelToBazelCommunityOnly.cmd` and `./bazel.cmd run //build:dev_dist_generator`. On a merge conflict, take upstream's version and rerun both |
| `platform/build-scripts/src/org/jetbrains/intellij/build/BaseIdeaProperties.kt` | Added `"intellij.platform.compose.plugin"` to `REBASED_BUNDLED_PLUGINS` | Rebased strips Compose; the j3 UI is written in Compose and Jewel |
| `build/src/org/jetbrains/intellij/build/RebasedProperties.kt` | Un-commented `moduleSet(CommunityModuleSets.composeRuntime())` | The Compose UI plugin needs the Compose runtime modules in the platform |
| `libraries/acp-kotlin-sdk/` (new module `intellij.libraries.acp.kotlin.sdk`) | New library module for `com.agentclientprotocol:acp-jvm:0.34.0` and `acp-model-jvm`, sha256-verified, modelled on `libraries/mcp-kotlin-sdk` | The agent protocol library. Registered in `.idea/modules.xml`; embedded by the j3 plugin as its own content module |
| `lib/BUILD.bazel`, `lib/MODULE.bazel` | Regenerated: download rules for the two ACP jars | Produced by `jpsModelToBazelCommunityOnly.cmd` |
| `platform/platform-impl/src/com/intellij/diagnostic/GithubIssueReporter.kt` | `submit` returns false when `bugReportUrl` is null instead of `!!` | With the bug-report URL nulled above, "Report to GitHub" in the error dialog would have thrown |
| `platform/build-scripts/licenses/src/CommunityLibraryLicenses.kt` | Licence entry for `com.agentclientprotocol.acp` (Apache 2.0, from its Maven POM) | The installer build refuses a bundled library without one |
| `build/src/org/jetbrains/intellij/build/RebasedProperties.kt` | macOS: bundle id `dev.j3.app`, URL scheme `j3`, app folder `j3.app`; settings selector `J3App<major>.<minor>` | A packaged j3 no longer collides with an installed Rebased |
| `build/idea-community-images/mac/product.icns`, `product_EAP.icns` | Replaced with the j3 icon (source: `docs/assets/j3-icon.png` in the docs repository) | App icon |
| `platform/build-scripts/src/org/jetbrains/intellij/build/impl/BuildTasksImpl.kt` | `ideaPropertiesSettingsDir` removes the version at the end of the selector, not the first digits it finds | With the selector `J3App263.7307` the first digits are the `3` of the name, and the path examples in `idea.properties` came out as `JApp263.7307` |
| `plugins/terminal/src/org/jetbrains/plugins/terminal/AbstractTerminalRunner.java` | The handoff of a new `TtyConnector` to its widget closes the connector when the widget or the project is disposed, and runs also for a disposed project | The shell is made off the UI thread before the handoff. A terminal that was ended meanwhile dropped the connector unclosed, and the shell ran on. j3 ends terminals with their threads, so it meets this |
| `build/idea-community-images/mac/dmg_background.tiff` | Redrawn by `plugins/j3/build/dmg-background.swift`: j3's dark ground, a panel behind the two icons, an arrow, a grey band behind each name. No words | The picture of the installer window named JetBrains. Redraw it with `swift plugins/j3/build/dmg-background.swift build/idea-community-images/mac/dmg_background.tiff` |
| `build/src/org/jetbrains/intellij/build/RebasedProperties.kt` | macOS: no `.ipr` association; `j3InfoPlist` rewrites the bundle's `Info.plist` after the platform wrote it: `CFBundleGetInfoString` names j3 and keeps the platform's copyright, and the "All documents" type is removed. Windows name and folder `j3`; Linux folder `j3` | The bundle said "Copyright JetBrains" as if j3 were theirs, and claimed IDEA project files and every document. The template `platform/build-scripts/resources/mac/Contents/Info.plist` is shared by all products and is not edited. `j3InfoPlist` fails the build when the template no longer has what it rewrites |

Note on `dev_dist_content_sets.bzl`: regenerating also removed `intellij.grid.plugin` from the bundled set. That is not a j3 change. Rebased had already commented it out of the bundle (`ProductModulesLayout.kt:97`) and its committed generated file was stale.

Note: `IDEA_BUNDLED_PLUGINS` extends `REBASED_BUNDLED_PLUGINS`, so `intellij.j3` is also listed for the IDEA and Android Studio property sets. Those products are not built here.

## Not yet rebranded (packaging, later plan)

A packaged j3 built today would still identify as Rebased or IDEA in these places:
- `build/src/org/jetbrains/intellij/build/RebasedProperties.kt`: `getOutputDirectoryName` = `idea-ce` (a folder of the build, not of the app); `baseDownloadUrl` is JetBrains' (written to the bill of materials only).
- The build number keeps the product code `IC-`. It is shown by `CFBundleVersion` (System Information, not Finder's Get Info), `product-info.json`, `build.txt` and the log.
- `LICENSE.txt` and `NOTICE.txt` copied into the app are the platform's, and stay so.
