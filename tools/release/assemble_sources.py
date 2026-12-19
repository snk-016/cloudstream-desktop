"""Build the v1.1.0 player and runtime source companions from a verified source inventory."""
# SPDX-License-Identifier: GPL-3.0-only
import csv
import hashlib
import io
import sys
import tarfile
import tempfile
from pathlib import Path

src, out = map(Path, sys.argv[1:])
tools = Path(__file__).resolve().parent
version = "CloudStream-Desktop-1.1.0-"


def sha(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def check(entries, root):
    for name, digest in entries.items():
        path = root / name
        if not path.resolve().is_relative_to(root.resolve()) or sha(path) != digest:
            raise ValueError("Source checksum mismatch " + name)


def bundle(kind, parts):
    path = out / (version + kind + "-Source.tar")
    sums = {}
    with tarfile.open(path, "x") as archive:
        for name, part in sorted(parts.items()):
            data = part if isinstance(part, bytes) else part.read_bytes()
            sums[name] = hashlib.sha256(data).hexdigest()
            member = tarfile.TarInfo(name)
            member.size = len(data)
            archive.addfile(member, io.BytesIO(data))
        index = "".join(f"{digest}  {name}\n" for name, digest in sums.items()).encode()
        info = tarfile.TarInfo("SHA256SUMS")
        info.size = len(index)
        archive.addfile(info, io.BytesIO(index))
    with tarfile.open(path) as archive:
        for member in archive:
            data = archive.extractfile(member)
            if member.name == "SHA256SUMS":
                assert data.read() == index
            else:
                assert hashlib.file_digest(data, "sha256").hexdigest() == sums.pop(member.name)
    assert not sums and path.stat().st_size < 1024**3
    print(kind, len(parts), path.stat().st_size)


def subset(source, destination, keep):
    with tarfile.open(source) as original, tarfile.open(destination, "x:gz", compresslevel=3) as revised:
        for member in original:
            relative = member.name.partition("/")[2]
            if not keep(relative):
                continue
            if member.name.endswith(("/configure", "/autogen.sh", "/config.guess", "/config.sub")):
                member.mode |= 0o111
            revised.addfile(member, original.extractfile(member) if member.isfile() else None)


def prepare(temp):
    inventory = {name: h for h, name in (line.split("  ", 1) for line in
                 (src / "SHA256SUMS").read_text().splitlines())}
    if len(inventory) != 442:
        raise ValueError("Unexpected source inventory")
    check(inventory, src)
    print("Verified", len(inventory), "source members plus inventory", flush=True)
    runtime = {name: src/name for name in inventory if name.startswith("runtime/")}
    subset(src/"installer/wix.tgz", temp/"wix.tgz", lambda n:
           not n.startswith(("test/", "tools/bin/")) and not n.lower().endswith((".exe", ".dll", ".msi")))
    runtime.update({"installer/wix.tgz": temp/"wix.tgz",
                    "installer/MS-RL.txt": tools/"native-licenses/WiX-3.11.2-MS-RL.txt",
                    "runtime/Temurin-NOTICE.txt": tools/"Temurin-NOTICE.txt",
                    "README.md": (tools/"Runtime-source.md").read_bytes()})
    bundle("Runtime", runtime)

    player = {n: src/n for n in inventory if n.startswith(("upstream/", "rust/")) or
              n in ("configuration.txt", "upstream.txt", "subrandr-crates.tsv")}
    player["README.md"] = tools/"Player-source.md"
    player["GPL-3.0.txt"] = tools.parents[1]/"LICENSE"
    player["PLAYER-NOTICES.md"] = tools/"PLAYER-NOTICES.md"
    for p in (tools/"native-licenses").rglob("*"):
        if p.is_file():
            player[p.relative_to(tools).as_posix()] = p
    for n in ("cppwinrt.tgz", "mujs.tgz", "mujs.wrap", "wrapdb.tgz"):
        player["build/"+n] = src/"candidate"/n
    subset(src/"candidate/windows-rs.tgz", temp/"windows-rs.tgz", lambda n:
           "/" not in n or n.startswith("crates/libs/bindgen/default/"))
    player["build/windows-rs.tgz"] = temp/"windows-rs.tgz"
    rows = []
    exclusions = {
        "openapv": ("test/bitstream/",),
        "openh264": ("res/",),
        "vmaf": ("resource/doc/", "resource/yuv/"),
        "libwebp": ("gradle/wrapper/gradle-wrapper.jar", "swig/libwebp.jar"),
        "sdl": ("android-project/gradle/wrapper/gradle-wrapper.jar",),
        "harfbuzz": ("test/subset/data/fonts/",),
        "libjxl": ("tools/scripts/test_cost-",),
    }
    with (src/"recipe.tsv").open() as fd:
        for row in csv.DictReader(fd, delimiter="\t"):
            key = row["key"]
            if key in ("libdrm", "libpciaccess", "ffnvcodec2", "ffnvcodec3"):
                continue
            path = src/"candidate/deps"/(key+".tgz")
            if sha(path) != row["archive_sha256"]:
                raise ValueError(key)
            if key in exclusions or key in ("amf", "libmp3lame"):
                revised = temp/path.name
                subset(path, revised, lambda n: (n.startswith("amf/public/include/") or
                       n in ("LICENSE.txt", "README.md")) if key == "amf" else
                       not n.startswith(exclusions.get(key, ())))
                path = revised
            row["included_sha256"] = sha(path)
            player["deps/"+path.name] = path
            rows.append(row)
    index = io.StringIO()
    writer = csv.DictWriter(index, fieldnames=rows[0].keys(), delimiter="\t", lineterminator="\n")
    writer.writeheader()
    writer.writerows(rows)
    player["recipe.tsv"] = index.getvalue().encode()
    bundle("Player", player)


if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as tmp:
        prepare(Path(tmp))
