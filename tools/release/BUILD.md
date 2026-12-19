# Packaging CloudStream Desktop 1.1.0 for Windows x64

This tree already contains the prepared application source. Use JDK 17 x64
and the root Gradle wrapper. Keep downloaded build inputs in a separate
staging directory. This procedure describes packaging and does not authorize
signing or publishing.

1. Build `:desktopApp:jvmJar` with the default portable identity and retain desktopApp-jvm.jar as portable.jar.
2. Build `:desktopApp:jvmJar -PdesktopInstallType=msi` separately and retain the result as msi.jar. Check desktop-identity.properties inside each JAR.
3. Stage the locked Windows dependencies with `:desktopApp:copyRuntimeLibs` in a fresh input directory. Refresh library-jvm and shared-jvm from the same source. Include the common Gradle resources under input/resources. Copy TMDB-configuration.txt there. Never substitute a personal key. Keep player-check.mp4 in the application JAR for Test Launch.
4. Follow the [native build instructions](../../native/README.md). Stage the matching JNI bridge, libmpv and WebView2 loader with their notices under input/resources/player. Keep the loader version distinct from the managed bridge SDK as described in [the player notices](PLAYER-NOTICES.md).
5. In the directory containing input, stage gradle.properties, portable.jar, msi.jar, icon-windows.ico, Build-Windows.ps1, Prerequisites.cs and Windows-runtime.sha256 from tools/release, the script and C# source from tools/webview2-sdk and the locked SDK NuGet file as sdk.nupkg. Use Build-Windows.ps1 with -Jdk and -Wix pointing to the JDK 17 and WiX 3.11.2 roots. Run `python3 tools/desktop/archive.py windows <stage>/portable/CloudStream <output>`. Never archive the MSI-flavor app as a portable image.

## Release inventory

Follow [source access](SOURCE-ACCESS.md) and the [release notes](../../docs/releases/v1.1.0.md).
Ship Windows Setup with embedded MSI, the standalone MSI and portable ZIP.
Provide the matching Application, Player and Runtime source archives,
Notices ZIP, SOURCE-ACCESS.md and SHA256SUMS. Keep Linux source and
historical licensing records. Linux binaries are outside this release.
Use tools/release/manifest.py once in a fresh Windows asset directory.
The manifest expires 90 days after generation. Verify all eight asset entries and the UTC deadline before the separate signing review.

## Windows typography

Use the twelve Inter static fonts under shared/src/commonMain/composeResources/font.
They are unchanged files from extras/ttf in [Inter 4.1](https://github.com/rsms/inter/releases/tag/v4.1)
with lowercase resource filenames. Use Thin, Light, Regular, Medium, Bold and
Black with their italic counterparts. The upstream ZIP SHA-256 is
9883fdd4a49d4fb66bd8177ba6625ef9a64aa45899767dde3d36aa425756b11e.
Keep native-licenses/Inter-OFL.txt and the copyright notice with every image.
Stage rust/rust-notices.txt from Player source as native-licenses/rust-notices.txt.

## Distribution checks

Use the current THIRD_PARTY_NOTICES.md from the source root. The Windows
resource tree needs PLAYER-NOTICES.md and the complete native-licenses
directory from tools/release alongside LICENSE, player, webview2 and
licenses/THIRD_PARTY_NOTICES.md. The Gradle preparePortableResources task
copies the shared notice for shared dependencies and the player notices on Windows.
For manual Windows staging copy these files explicitly. Retain the older
dependency archive separately. Preserve both Microsoft notice pairs and
player/LICENSE.LGPL. Build-Windows.ps1 checks required files before packaging.
File presence alone cannot establish redistribution rights.

### Native source delivery

Follow README.md and recipe.tsv in Player-Source and README.md in Runtime-Source.
Stage tools/release/Temurin-NOTICE.txt in resources/licenses in the Windows image.
Keep the separate module legal trees. Include the WiX license with Setup
and MSI downloads and in Windows resources/native-licenses, and supply the
corresponding WiX code and UI assets, including the unmodified custom actions.
Preserve the MuJS notice alongside the player notices. Keep Microsoft runtime
permissions separate from WebView2 SDK permissions.

For a download release place the checked source archives, build instructions,
component notice index and license texts next to each binary download. Give
equivalent source access at no extra charge, including from the updater's
release page. Preserve that access while offering the binaries. Keep the
private working archive out of distribution.

## External runtime candidates

Use a new empty Windows staging directory. The build compares all 49
app-local Microsoft runtime names and hashes with Windows-runtime.sha256
before moving those copies outside the two app images. Keep excluded-*
and the extracted JDK template private. Investigate drift when the JDK
changes. The Windows 10 x64 19044 minimum remains in force. Use Windows
Update for UCRT. Install or repair the [Microsoft Visual C++ v14 x64
Redistributable](https://aka.ms/vc14/vc_redist.x64.exe) independently.

The script uses the pinned JDK's WiX template for direct MSI and updater
launch conditions. Setup and the portable Check requirements.exe share
detection and Recheck. Run the portable checker before the launcher.
Use --report with a fresh output path for diagnostics. Only the new
Setup accepts --preview for UI tests without installation. Never rely
on this argument with older installers.
