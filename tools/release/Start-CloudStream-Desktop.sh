#!/bin/sh
set -eu
root=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
launcher="$root/bin/CloudStream Desktop"

if [ "${1:-}" = --check ]; then
    check_only=true
else
    check_only=false
fi

failed=''
if [ "$(uname -m)" != x86_64 ]; then
    failed='This archive requires an x86_64 Linux installation.'
elif ! command -v getconf >/dev/null || ! getconf GNU_LIBC_VERSION >/dev/null 2>&1; then
    failed='This archive requires glibc. Use a supported glibc-based Linux distribution.'
elif [ -z "${DISPLAY:-}" ]; then
    failed='An X11 display or XWayland session is required. Start CloudStream Desktop from your desktop session.'
elif ! command -v ldd >/dev/null; then
    failed='Install the standard glibc diagnostic tools for your distribution and recheck.'
else
    missing=$(
        for binary in "$launcher" "$root/lib/runtime/lib/libawt_xawt.so" \
            "$root/lib/runtime/lib/libfontmanager.so" "$root/lib/runtime/lib/server/libjvm.so" \
            "$root/lib/app"/libskiko*.so; do
            if [ -f "$binary" ]; then
                LD_LIBRARY_PATH="$root/lib/runtime/lib/server:$root/lib/runtime/lib${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}" ldd "$binary" 2>&1
            fi
        done | awk '/=> not found/ { print $1 }' | sort -u | paste -sd, -
    )
    if [ -n "$missing" ]; then
        failed="Missing system libraries: $missing. Install the corresponding libraries using your distribution's package manager, then run this launcher again."
    fi
    if [ -z "$failed" ] && command -v fc-list >/dev/null && [ -z "$(fc-list | head -n 1)" ]; then
        failed='No fonts were found. Install your distribution’s standard sans-serif fonts and run this launcher again.'
    fi
fi

if [ -n "$failed" ]; then
    printf '%s\n' "$failed" >&2
    if ! "$check_only" && command -v zenity >/dev/null && [ -n "${DISPLAY:-}" ]; then
        zenity --error --title='CloudStream Desktop prerequisites' --text="$failed" || :
    fi
    exit 2
fi

if "$check_only"; then
    printf '%s\n' 'Linux x64 display and native libraries | Installed' 'Java 17 | Bundled'
    for player in mpv vlc; do
        if command -v "$player" >/dev/null; then
            printf '%s\n' "$player | Installed | Optional media player"
        else
            printf '%s\n' "$player | Missing | Optional media player"
        fi
    done
    exit 0
fi
exec "$launcher" "$@"
