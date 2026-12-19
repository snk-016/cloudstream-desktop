"""Validate and archive the independent Compose application image."""

import argparse
import hashlib
import os
from pathlib import Path
import shutil
import struct
import zipfile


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
    app = resources.parent
    jars = list(app.glob("desktopApp-jvm*.jar"))
    if len(jars) != 1:
        raise SystemExit("Expected a single Desktop application JAR")
    with zipfile.ZipFile(jars[0]) as jar:
        identity = dict(line.split("=", 1) for line in
                        jar.read("desktop-identity.properties").decode("ascii").splitlines())
    if identity["installation"] != "portable":
        raise SystemExit("Refusing to build a portable update from an MSI image")
    (image / "desktop-image.txt").write_text(
        f"{identity['version']} {args.platform.upper()}\n", encoding="ascii")
    # Preserve the Linux tarball for manual installs. Both updater targets use ZIP.
    formats = [archive_format] if archive_format == "zip" else [archive_format, "zip"]
    with (args.output / "SHA256SUMS").open("w", encoding="ascii", newline="\n") as sums:
        for fmt in formats:
            archive = Path(shutil.make_archive(str(file_base), fmt, image.parent, image.name))
            with archive.open("rb") as binary:
                digest = hashlib.file_digest(binary, "sha256").hexdigest()
            sums.write(f"{digest}  {archive.name}\n")
            print(archive)


if __name__ == "__main__":
    main()
