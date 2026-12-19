### Reconstructing the integrated JNI build

Use native/host.cpp, player.inc, WebView2.h and EventToken.h from Application-Source.
Use the v0.42.0 x86_64-w64-mingw32-lgpl development ZIP from mpv-player/mpv
(SHA-256 8e5f77430efc53ef175804ba6618527e3af0448a0dcabf04d3cc72659d1a6fce).
Set MPV_DEV to its unpacked root, WIN_JDK to the Windows 17 JDK root and
LLVM_MINGW to the 20261117 UCRT cross toolchain. From native/ in a private
build directory the equivalent command for the archived script is

```bash
"$LLVM_MINGW/bin/x86_64-w64-mingw32-clang++" -DCLOUDSTREAM_INTERNAL_PLAYER \
  -std=c++20 -O2 -static -shared -I"$WIN_JDK/include" -I"$WIN_JDK/include/win32" \
  -I"$MPV_DEV/include" -I. host.cpp "$MPV_DEV/libmpv.dll.a" \
  -lshlwapi -lole32 -luuid -luser32 -o cloudstream-mpv.dll
```

Keep the integrated flag and use the matching host.cpp and player.inc together.
The episode drawer depends on the matching JNI bridge. Keep a compatible,
replaceable libmpv-2.dll beside the bridge. Preserve permission to modify
and debug the library.
