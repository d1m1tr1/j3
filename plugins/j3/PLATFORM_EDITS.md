# Edits outside `plugins/j3`

Every change j3 makes to files it does not own. Check this list when merging a new Rebased release branch.

| File | What changed | Why |
|---|---|---|
| `community-resources/resources/idea/RebasedApplicationInfo.xml` | Company, icons and product names set to j3 | Branding. File name and `platformPrefix = "Rebased"` are kept to limit merge conflicts |
| `community-resources/resources/j3.svg`, `j3_16.svg`, `j3_16@2x.svg` | New files | j3 icon |
| `build/src/org/jetbrains/intellij/build/RebasedProperties.kt` | `baseFileName` and `getBaseArtifactName` return `j3`; `getSystemSelector` returns `J3<major>.<minor>` instead of `IdeaIC…` | Packaged builds get their own name and settings folder, not IDEA Community's |
| `platform/platform-impl/update-checker/src/com/intellij/openapi/updateSettings/impl/UpdateChecker.kt` | `J3_PLATFORM_UPDATES_ENABLED = false`; `loadProductData` returns null when it is false | j3 has no update channel. Without this the app queried `api.github.com/repos/detachHead/rebased/releases/latest` at every start and could offer Rebased builds as updates |
| `idea/customization/base/src/RebasedExternalResourceUrls.kt` | `bugReportUrl` and `whatIsNewPageUrl` return null | Internal errors from j3 must not be filed on Rebased's issue tracker. `productPageUrl` still points at Rebased (it is non-nullable and now only reachable from the disabled update UI) |

Not yet rebranded (packaging, later plan): `build/idea-community-images/` (app icons for installers), `LICENSE.txt` copied into the app.
