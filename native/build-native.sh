#!/usr/bin/env bash
set -eu
"$LLVM_MINGW/bin/x86_64-w64-mingw32-clang++" -DCLOUDSTREAM_INTERNAL_PLAYER \
  -std=c++20 -O2 -static -shared -I"$WIN_JDK/include" -I"$WIN_JDK/include/win32" \
  -I"$MPV_DEV/include" -I. host.cpp "$MPV_DEV/libmpv.dll.a" \
  -lshlwapi -lole32 -luuid -luser32 -o cloudstream-mpv.dll
