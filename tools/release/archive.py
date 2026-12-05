"""Create and check the reproducibility of a release archive from an app image."""
import argparse
import gzip
import hashlib
from pathlib import Path
import shutil
import stat
import tarfile
import tempfile
import zipfile

parser = argparse.ArgumentParser()
parser.add_argument("platform", choices=("linux", "windows"))
parser.add_argument("image", type=Path)
parser.add_argument("output", type=Path)
args = parser.parse_args()
image = args.image
windows = args.platform == "windows"
root = "CloudStream Desktop"
paths = sorted(image.rglob("*"), key=lambda p: p.relative_to(image).as_posix())
resources = image / ("app/resources" if windows else "lib/app/resources")
runtime = image / ("runtime" if windows else "lib/runtime")

assert (image / ("CloudStream Desktop.exe" if windows else "bin/CloudStream Desktop")).is_file()
for name in ("LICENSE", "licenses/colorpicker-MIT.txt", "licenses/mihon-Apache-2.0.txt", "SOURCE-AND-ATTRIBUTION.md"):
    assert (resources / name).stat().st_size > 0
assert (runtime / "release").stat().st_size > 0
assert (runtime / "legal/java.base/LICENSE").stat().st_size > 0
if windows:
    for name in ("CloudStreamWebViewBridge.exe", "WebView2Loader.dll",
                 "WebView2-LICENSE.txt", "WebView2-NOTICE.txt"):
        assert (resources / "webview2" / name).stat().st_size > 0
for path in paths:
    assert path.name.lower() not in {"repo.json", "plugins.json", "repositories.json", "youtube.jar", "dashfixture.jar"}
    assert path.suffix.lower() not in {".cs3", ".apk", ".pfx"}
    if path.is_symlink():
        assert path.resolve().is_relative_to(image.resolve()), path

def write(path, reverse):
    # Inputs are sorted explicitly. The second pass enumerates them in reverse
    # before sorting and uses an independent output file.
    entries = sorted(reversed(paths) if reverse else paths, key=lambda p: p.relative_to(image).as_posix())
    if windows:
        with zipfile.ZipFile(path, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=9) as archive:
            for file in entries:
                assert not file.is_symlink()
                target = root + "/" + file.relative_to(image).as_posix()
                info = zipfile.ZipInfo(target + "/" if file.is_dir() else target, (1980, 1, 1, 0, 0, 0))
                info.create_system = 3
                if file.is_dir():
                    info.external_attr = (stat.S_IFDIR | 0o755) << 16 | 0x10
                    archive.writestr(info, b"")
                else:
                    info.external_attr = (stat.S_IFREG | 0o644) << 16
                    info.compress_type = zipfile.ZIP_DEFLATED
                    with file.open("rb") as source, archive.open(info, "w") as dest:
                        shutil.copyfileobj(source, dest)
    else:
        with path.open("wb") as stream, gzip.GzipFile(filename="", mode="wb", fileobj=stream, mtime=0) as compressed:
            with tarfile.open(fileobj=compressed, mode="w", format=tarfile.GNU_FORMAT, dereference=False) as archive:
                for file in entries:
                    item = archive.gettarinfo(str(file), root + "/" + file.relative_to(image).as_posix())
                    item.mtime = 0
                    item.uid = item.gid = 0
                    item.uname = item.gname = ""
                    item.mode = 0o755 if item.isdir() or item.mode & 0o111 else 0o644
                    if item.isfile():
                        with file.open("rb") as stream:
                            archive.addfile(item, stream)
                    else:
                        archive.addfile(item)

def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()

write(args.output, False)
with tempfile.TemporaryDirectory(dir=args.output.parent) as scratch:
    second = Path(scratch) / args.output.name
    write(second, True)
    assert digest(args.output) == digest(second)
if windows:
    with zipfile.ZipFile(args.output) as archive:
        assert archive.testzip() is None
else:
    with tarfile.open(args.output) as archive:
        for member in archive:
            if member.isfile():
                with archive.extractfile(member) as content:
                    hashlib.file_digest(content, "sha256")
print(digest(args.output), args.output.name, "repeat archive PASS")
