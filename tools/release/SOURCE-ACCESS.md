# CloudStream Desktop 1.1.0 · Source and notices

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
