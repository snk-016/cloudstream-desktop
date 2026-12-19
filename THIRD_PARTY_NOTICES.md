# Third-party notices

- **[Inter 4.1](https://github.com/rsms/inter/releases/tag/v4.1)** — Copyright (c) 2016 The Inter Project Authors. Twelve unmodified static TrueType faces from extras/ttf ship under the SIL Open Font License 1.1. See native-licenses/Inter-OFL.txt in the Windows resources and Notices ZIP, or tools/release/native-licenses/Inter-OFL.txt in source.

- **CloudStream** — Original application code, APIs and artwork by [CloudStream contributors](https://github.com/recloudstream/cloudstream/graphs/contributors). The upstream [GNU GPLv3 license](https://github.com/recloudstream/cloudstream/blob/master/LICENSE) is reproduced in [LICENSE](LICENSE).
- **Compose Color Picker** — Source copyright and MIT terms are preserved in the [vendored notice](shared/src/commonMain/kotlin/com/lagradost/cloudstream4/compose/colorpicker/LICENSE) and source headers.
- **Mihon** — Source copyright and Apache License 2.0 terms are preserved in the [vendored notice](shared/src/commonMain/kotlin/com/mihon/LICENSE) and source headers.
- **FuzzyKot** — Konstantin Tskhovrebov. See the MIT notice retained in the vendored source.
- **The Movie Database** — TMDB logo artwork by Travis Bell, from [Wikimedia Commons](https://commons.wikimedia.org/wiki/File:Tmdb.new.logo.svg), used under [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/). The About view uses a raster rendering of the logo. This product uses the TMDB API but is not endorsed or certified by TMDB.
- **TMDB settings artwork** — Official short logo from [TMDB branding](https://www.themoviedb.org/about/logos-attribution). The bundled SVG specifies its dimensions and gradient inline for desktop rendering.

The Gradle dependency lockfiles and WebView2 SDK build scripts identify the versions used by this source. Third-party dependencies retain their own license and notice obligations. See [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor/tree/v0.26.3), [NiceHttp](https://github.com/Blatzar/NiceHttp/tree/0.4.18), and [Eclipse Temurin](https://github.com/adoptium/temurin17-binaries) for their upstream sources and distribution terms.

This modified Desktop edition includes Windows x64 packaging, JVM extension management, native player and WebView2 integration, and desktop navigation. Linux source remains available for future development. CloudStream Desktop is GPL-3.0-only. Modified 2026-12-16. Use the matching application source archive for this edition.

## Runtime and installer

The Windows installer and portable packages include a modular Eclipse Temurin 17.0.21+9 runtime.
See Temurin-NOTICE.txt and the runtime legal directory for GPLv2, the
Classpath Exception where designated, the Assembly Exception and component
notices. Windows supplies the Universal CRT. Obtain the separate
[Microsoft Visual C++ x64 Redistributable](https://aka.ms/vc14/vc_redist.x64.exe)
from Microsoft before launching the Windows application.

The Windows MSI, also embedded in Setup, includes WiX Toolset 3.11.2 custom
actions and UI resources. Copyright (c) .NET Foundation and contributors.
These components are under the Microsoft Reciprocal License. See
native-licenses/WiX-3.11.2-MS-RL.txt in Windows resources and
[WiX 3.11.2 source](https://github.com/wixtoolset/wix3/tree/wix3112rtm).

## Windows internal playback

The integrated host, engine and local controls adapt [errorcode26/cloudstream-desktop-unofficial](https://github.com/errorcode26/cloudstream-desktop-unofficial/tree/5892a1ac6acb0469fdd6be64c4a5631090905e18). See [player notices](tools/release/PLAYER-NOTICES.md) in the source tree or PLAYER-NOTICES.md in Windows resources for modifications, MediaMP interop attribution and dependency terms.

CloudStream uses [mpv 0.42.0](https://github.com/mpv-player/mpv/releases/tag/v0.42.0) through a separate shared library. The upstream Windows x64 LGPL build is LGPLv3. It contains libraries from [FFmpeg](https://github.com/FFmpeg/FFmpeg/tree/baa68e68b34e2de912eb7e94342cebd2545f05ed) under LGPL version 3 or later. The original mpv LGPL 2.1 file alone does not cover this build. See PLAYER-NOTICES.md, the application GPLv3 LICENSE and native-licenses/LGPL-3.0.txt in Windows resources.

Additional components include subrandr (MPL 2.0), LuaJIT (MIT), MuJS (ISC), uchardet (LGPL 2.1 or later option), libarchive and libsixel. Preserve their individual notices. The two Microsoft WebView2 loaders have separate accompanying terms. Linux uses external playback and does not include this Windows player.

See native-licenses/Player-dependencies.txt for the Windows dependency credits including OpenSSL. Historical 1.0.0 notices cover earlier dependencies only.

## CloudStream Desktop 1.1.0 · Source and notices

Version 1.1.0 targets **Windows x64**. Linux distribution is deferred.
The historical v1.0.0 Linux package and its source obligations remain unchanged.

For published builds, open [GitHub Releases](https://github.com/snk-016/cloudstream-desktop/releases)
and select the matching version. Distribute corresponding sources at no
additional charge alongside the binaries. Keep these instructions with any
mirror. An automatic GitHub snapshot alone omits packaging inputs and
dependency sources.

| Package | Source assets |
| --- | --- |
| Windows Setup, MSI and portable ZIP | Application, Player, Runtime |

- **CloudStream-Desktop-1.1.0-Application-Source.tar.gz** includes the
  modified GPLv3 application, JNI host, WebView2 bridge, launcher and
  packaging scripts. Start with tools/release/BUILD.md in appsource.
- **CloudStream-Desktop-1.1.0-Player-Source.tar** contains the Windows
  libmpv 0.42.0 and FFmpeg sources, static inputs including OpenSSL 3.6.5,
  configuration, patches and build recipes. See README.md and recipe.tsv
  for source paths. MPL 2.0 sources include upstream/subrandr.tgz,
  deps/srt.tgz and deps/libzmq.tgz. Their source files retain the MPL terms.
- **CloudStream-Desktop-1.1.0-Runtime-Source.tar** includes Temurin 17.0.21+9
  sources and build scripts shared across platforms, plus WiX 3.11.2 sources
  and MS-RL terms for the Windows installers.
- **CloudStream-Desktop-1.1.0-Notices.zip** contains the license texts,
  attributions and this guide. Verify each downloaded file with SHA256SUMS.

Windows requires build 19044 or later x64. Setup embeds the application
MSI. Install the [Microsoft x64 Visual C++ Redistributable](https://aka.ms/vc14/vc_redist.x64.exe)
separately. Windows supplies UCRT. WebView2 Evergreen is required for the
internal player. The Windows portable checker is Check requirements.exe.

The Windows application dynamically loads libmpv-2.dll. You may modify
the library and reverse engineer for debugging those changes. With the
application closed, replace the DLL with an interface-compatible x64
build in the active image's app/resources/player directory. Keep a backup.
Portable updates retain the original launcher and store later images under
.cloudstream-images. Its active file identifies the selected directory.
Use the original launcher for subsequent starts.

## Checking the download

Match the file name, byte length and SHA-256 digest with the release inventory.
In PowerShell run `Get-FileHash -Algorithm SHA256 -LiteralPath .\CloudStream-windows-x64.zip`
for the portable package, or substitute the name of your download. A plain
checksum detects file changes. The in-app updater also authenticates the
exact manifest bytes using its pinned Ed25519 key and checks expiry.
Extract each source archive separately. Check the internal SHA256SUMS
in the Player and Runtime trees. For Windows use the build instructions
in appsource/tools/release/BUILD.md. The historical dependency notices
preserve earlier credits and do not add a Linux download to this release.

## Finding notices

The Notices ZIP includes the player, WebView2, Windows installer and runtime
credits. For Rust components see `native-licenses/rust-notices.txt` there
or `rust/rust-notices.txt` in the Player source. The Windows dependency
archive under `licenses/` and earlier shared credits under `historical-credits/`
retain their original version references. The Runtime source includes common
build scripts. Those references do not announce other v1.1.0 platforms.
