# CloudStream Desktop 1.1.0 runtime and installer source

Check SHA256SUMS from the extracted archive root. Unpack each compressed
source tree separately. The JDK files retain their licenses including
GPLv2 and the Classpath Exception where identified. See the license
headers and legal directories in the JDK source and packaged images.

- runtime/jdk.tar.gz is the Temurin 17.0.21+9 OpenJDK source, revision
  551f220d8884e13cfd14f4ec8845d83e6e30d951. Use the OpenJDK building guide
  and runtime/temurin-build.tgz (1cf43d7a3e77886bfea7d550a902e151a87d724d)
  for the Windows x64 JDK build. Shared Linux build inputs remain in the
  source archive. Only Windows x64 ships in v1.1.0. See runtime/Temurin-NOTICE.txt.
- The application source includes desktopApp/build.gradle.kts and
  tools/release/Build-Windows.ps1 for the modular runtime, jpackage,
  external VC++ policy, WiX customization and MSI transaction sequence.
- installer/wix.tgz contains WiX 3.11.2 source from wix3112rtm including
  src/ext/ca/wixca, src/ext/UIExtension/ca and the UI bitmaps. See
  installer/MS-RL.txt. Unrelated tests and prebuilt tools are excluded.
  Use the WiX 3.11.2 build environment for the WiX source.

The Microsoft Visual C++ Redistributable and WebView2 Evergreen Runtime
are acquired separately. Windows provides the Universal CRT.
