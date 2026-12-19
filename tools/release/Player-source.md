# CloudStream Desktop 1.1.0 Windows player source

The distributed libmpv-2.dll is the x86_64-w64-mingw32-lgpl build from
mpv-player/mpv v0.42.0, SHA-256
94fb87247732c59915cd59808bc582e843a71c22214b7b6c1e5563aa8149cef4.
The JNI host, WebView2 interface and packaging sources are in the separate
Application-Source archive. The player remains replaceable. See
PLAYER-NOTICES.md, GPL-3.0.txt and native-licenses/LGPL-3.0.txt.

## Reconstructing the source trees

Verify SHA256SUMS after extracting this tar. Each nested source archive
has its own top directory. Extract into separate working trees. The files
retain their original terms. Use upstream.txt for the mpv, FFmpeg, LuaJIT,
libarchive, libsixel, subrandr and FFmpeg-Builds revisions. These snapshots
resolve the public Windows CI scripts' moving branch inputs at build time.
They are based on the release workflow, binary version strings and public
commit history. No claim of identical binary reproduction is made.

1. Start with upstream/FFmpeg-Builds.tgz c63bb308 and its win64-lgpl
   variant. Use images/base-win64/cross.meson, the CMake toolchain and
   scripts.d recipes. recipe.tsv maps each recipe to deps/KEY.tgz,
   its source revision, upstream archive checksum and included checksum.
   Substitute those trees for network clones, including nested inputs
   in the original submodule or DEPS locations. Use the listed revision
   for version generation where a script normally reads git metadata.
   Exports omit Git metadata. The collection includes supporting test
   and build sources where required by upstream dependency resolution.
2. Keep the recipe patches and inline changes. These include AOM's VMAF
   patch, VMAF symbol edits, SRT pkg-config changes and the OpenSSL 3.6.5
   build in 25-openssl.sh. Use the current FFmpeg branch of the header
   selection in 50-ffnvcodec.sh. AMF supplies only amf/public/include
   and license materials. Unused AMF binaries, selected test media,
   sample archives and platform wrappers are omitted. LAME r7113
   configure scripts have restored executable modes.
3. Use upstream/mpv.tgz b0841e8c and its ci/build-common.sh and
   ci/build-mingw64-full.sh inside the resulting build environment.
   Supply upstream/FFmpeg.tgz baa68e68 at ffmpeg, LuaJIT.tgz at LuaJIT,
   libsixel.tgz at libsixel, libarchive.tgz at libarchive and
   uchardet.tar.xz at uchardet instead of their floating clones.
   The ordered configuration is in configuration.txt. Keep gpl=false,
   static FFmpeg, version3 and the final disables of rav1e, librsvg and
   OpenAL. Preserve the LuaJIT Libs.private edit.
4. Supply upstream/subrandr.tgz at subrandr with its locked Cargo files.
   rust/crates supplies the exact registry archives in subrandr-crates.tsv.
   Populate the Cargo registry cache with these archives or vendor them
   for the locked packages. They include target-specific build inputs.
   See rust/rust-notices.txt and each crate's license files. MPL 2.0
   sources also include deps/srt.tgz and deps/libzmq.tgz.
5. Use build/cppwinrt.tgz 2.0.250303.1 and the windows-rs 73 metadata
   subset in build/windows-rs.tgz for SMTC. Use build/mujs.wrap,
   build/mujs.tgz and the packagefiles/mujs overlay from build/wrapdb.tgz
   for MuJS 1.3.8. Preserve the final Meson arguments in the CI script.
   Build the shared library target and install the x64 DLL alongside
   cloudstream-mpv.dll in app/resources/player with the app closed.
