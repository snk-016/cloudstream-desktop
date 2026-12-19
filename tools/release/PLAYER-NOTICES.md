# CloudStream Desktop 1.1.0 Windows player

CloudStream Desktop and cloudstream-mpv.dll are GPL-3.0-only. See LICENSE.
The integrated host, engine and local controls adapt errorcode26/cloudstream-desktop-unofficial
at 5892a1ac6acb0469fdd6be64c4a5631090905e18. Changes dated 2026-12-15 and
2026-12-16 include the STA host, restricted local controls, JNI, D3D11 video,
source recovery and presentation modes. Preserve attribution in the native sources.
Reference interop from MediaMP eea517d0b155cfa3cb8a6bc7a0d3528a25f55894 is Apache-2.0.

libmpv 0.42.0 is from mpv-player/mpv b0841e8c4d156b8403dc1876c4cbd9011eb583f3.
The [upstream Windows x64 LGPL build](https://github.com/mpv-player/mpv/releases/tag/v0.42.0)
is LGPLv3. Keep player/LICENSE.LGPL (upstream LGPL 2.1), native-licenses/mpv-Copyright,
native-licenses/LGPL-3.0.txt and the GPLv3 LICENSE together.

This software uses FFmpeg libraries under LGPL version 3 or later.
[FFmpeg source](https://github.com/FFmpeg/FFmpeg/tree/baa68e68b34e2de912eb7e94342cebd2545f05ed)
includes libavcodec, libavdevice, libavfilter, libavformat, libavutil,
libswresample and libswscale. See native-licenses/FFmpeg-LICENSE.md.
The JNI bridge dynamically imports player/libmpv-2.dll. With the app closed,
an interface-compatible x64 replacement can be placed at that path in a
private portable copy. Modification and reverse engineering for debugging
such modifications are permitted. Keep the original for recovery.

[subrandr 1.4.0](https://github.com/afishhh/subrandr/tree/a41311bb5e382abcc47ef141e2ea1098d22a8d58)
is covered by MPL 2.0. See native-licenses/subrandr-MPL-2.0.txt.
LuaJIT 2.1 is copyright Mike Pall. See LuaJIT-COPYRIGHT in native-licenses
for the MIT terms and Lua credits. That directory also contains uchardet
authors and terms, libarchive and libsixel notices and LLVM and MinGW
runtime notices. See native-licenses/Player-dependencies.txt for additional
copyright, permission and disclaimer texts, including OpenSSL 3.6.5,
dav1d, libass, librist, uavs3d, SVT-AV1 and VMAF. This software is based
in part on the work of the FreeType Team.

Source for the MPL 2.0 components is available from the following trees.
Preserve the license and notices in the sources and any modified files.

- [subrandr](https://github.com/afishhh/subrandr/tree/a41311bb5e382abcc47ef141e2ea1098d22a8d58)
- [SRT](https://github.com/Haivision/srt/tree/9f2390232a8256ed4c72a5418c2b2777c49ad737)
- [ZeroMQ](https://github.com/zeromq/libzmq/tree/46493370217ac135246617fa2f6ac819d8b61bfc)

SRT and ZeroMQ source revisions follow the public win64-lgpl build recipe.
The associated build scripts record the SRT pkg-config edit. The notice
collection includes alternative terms and does not assert that all listed
files were linked.
The Microsoft WebView2 SDK 1.0.2592.51 loader license and notices are in player. The separate
browser bridge uses Microsoft.Web.WebView2 1.0.2903.40 with notices in webview2.
The system Evergreen runtime is required for internal controls and is supplied separately.
The 1.0.0 notices archive preserves attributions for shared dependencies.
