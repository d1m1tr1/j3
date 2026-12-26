# j3's launcher for Windows

Chromium keeps a page in its sandbox on Windows only when the program that starts it is linked with the sandbox of the
same Chromium. Since version 138 that is a ready program of the Chromium Embedded Framework, `bootstrap.exe`: it makes
the sandbox and loads a library with the name of the program. In the package `j364.exe` is that program with j3's icon and
version (`j3.exe` is `bootstrapc.exe`, the one for a console), and `j364.dll` and `j3.dll` are j3's launcher (`src/bootstrap.rs` calls the launcher of the platform).

| File | From |
|---|---|
| `bootstrap.exe` | `cef_binary_<version>_windows64_minimal.tar.bz2` of https://cef-builds.spotifycdn.com, `Release/bootstrap.exe`, with the icon, version and manifest of the platform's `xplat-launcher.exe`: `python3 -I resources.py <bootstrap.exe> <xplat-launcher.exe> windows-x64/bootstrap.exe`. The build then puts j3's own in their place |
| `bootstrapc.exe` | the same with `Release/bootstrapc.exe` and `xplat-launcher-win-con.exe` |
| `chrome_elf.dll` | the JCEF archive of the platform (`jcefBuild`), without its signature (`python3 -I unsigned.py`); `bootstrap.exe` needs it beside itself, and takes it only when its signature is that of the program. If j3's programs are signed one day, sign this one and the `.dll` files the same way |
| `j3.dll` | `./build.sh <folder>` from the sources in this folder |
| `version.txt` | the JCEF build and the Chromium that the files belong to |

All of them belong to one Chromium. The build of the package stops when `jcefBuild` is not the one of `version.txt`. Then:
take the files of the new version, change the two versions in `src/bootstrap.rs` and `version.txt`, and run `build.sh`.
`license/chromium-embedded-framework_license.txt` and `license/chromium-credits.zip` come from the same archive (`LICENSE.txt`, `CREDITS.html`).
