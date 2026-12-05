"""Validate and archive the independent Compose application image."""

import argparse
import hashlib
import os
from pathlib import Path
import shutil
import struct


def require_files(paths):
    for path in paths:
        if not path.is_file() or path.stat().st_size == 0:
            raise SystemExit(f"Missing package file {path}")


def require_x64_pe(path):
    with path.open("rb") as binary:
        if binary.read(2) != b"MZ":
            raise SystemExit(f"Invalid PE header in {path}")
        binary.seek(0x3C)
        binary.seek(int.from_bytes(binary.read(4), "little"))
        signature, machine = struct.unpack("<4sH", binary.read(6))
        if signature != b"PE\0\0" or machine != 0x8664:
            raise SystemExit(f"Expected an x64 PE image in {path}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("platform", choices=["linux", "windows"])
    parser.add_argument("image", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    image = args.image.resolve()

    if args.platform == "windows":
        resources = image / "app/resources"
        bridge = resources / "webview2"
        launcher = image / "CloudStream.exe"
        require_files([launcher, image / "runtime/bin/server/jvm.dll",
                       bridge / "CloudStreamWebViewBridge.exe", bridge / "WebView2Loader.dll",
                       bridge / "Microsoft.Web.WebView2.Core.dll", bridge / "Microsoft.Web.WebView2.WinForms.dll",
                       bridge / "WebView2-LICENSE.txt", bridge / "WebView2-NOTICE.txt"])
        for binary in (launcher, bridge / "CloudStreamWebViewBridge.exe", bridge / "WebView2Loader.dll"):
            require_x64_pe(binary)
        runtime = image / "runtime"
        archive_format = "zip"
    else:
        launcher = image / "bin/CloudStream"
        resources = image / "lib/app/resources"
        require_files([launcher, image / "lib/runtime/lib/server/libjvm.so"])
        if not os.access(launcher, os.X_OK):
            raise SystemExit(f"Launcher is not executable: {launcher}")
        runtime = image / "lib/runtime"
        archive_format = "gztar"

    require_files([
        runtime / "release",
        resources / "LICENSE",
        resources / "licenses/colorpicker-MIT.txt",
        resources / "licenses/mihon-Apache-2.0.txt",
    ])
    module_line = next((line for line in (runtime / "release").read_text().splitlines()
                        if line.startswith('MODULES=')), '')
    modules = module_line.removeprefix('MODULES=').strip('"').split()
    if not {"java.desktop", "java.net.http", "jdk.httpserver"}.issubset(modules):
        raise SystemExit("Bundled Java runtime is missing required modules")

    args.output.mkdir(parents=True, exist_ok=True)
    file_base = args.output / f"CloudStream-{args.platform}-x64"
    archive = Path(shutil.make_archive(str(file_base), archive_format, image.parent, image.name))
    with archive.open("rb") as binary:
        digest = hashlib.file_digest(binary, "sha256").hexdigest()
    (args.output / "SHA256SUMS").write_text(f"{digest}  {archive.name}\n", encoding="ascii", newline="\n")
    print(archive)


if __name__ == "__main__":
    main()
