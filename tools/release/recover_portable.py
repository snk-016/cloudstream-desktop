"""Offline recovery after interrupted portable replacement. No extraction or execution."""
# SPDX-License-Identifier: GPL-3.0-only
import argparse
import ctypes
import hashlib
import os
from pathlib import Path
import re
import stat
import sys
import uuid
import zipfile


def require(ok, message):
    if not ok:
        raise ValueError(message)


def regular(path, kind):
    info = path.lstat()
    require(kind(info.st_mode) and not getattr(info, "st_file_attributes", 0) &
            stat.FILE_ATTRIBUTE_REPARSE_POINT, "Unexpected link or file type")


def verify(image, archive, trusted):
    """Compare the entire image to a separately authenticated release ZIP."""
    regular(image, stat.S_ISDIR)
    regular(archive, stat.S_ISREG)
    with archive.open("rb") as stream:
        require(hashlib.file_digest(stream, "sha256").hexdigest() == trusted.lower(),
                "Untrusted ZIP digest")
        with zipfile.ZipFile(stream) as package:
            files = {i.filename: i for i in package.infolist() if not i.is_dir()}
            require(len(files) == sum(not i.is_dir() for i in package.infolist()), "Duplicate member")
            marker = package.read("CloudStream/desktop-image.txt").decode("ascii").strip()
            require(re.fullmatch(r"\d+\.\d+\.\d+ (WINDOWS|LINUX)", marker), "Unexpected identity")
            launcher = "CloudStream.exe" if marker.endswith("WINDOWS") else "bin/CloudStream"
            require("CloudStream/" + launcher in files, "Missing launcher")

            def visit(directory):
                for path in directory.iterdir():
                    if stat.S_ISDIR(path.lstat().st_mode):
                        regular(path, stat.S_ISDIR)
                        visit(path)
                        continue
                    regular(path, stat.S_ISREG)
                    member = files.pop("CloudStream/" + path.relative_to(image).as_posix(), None)
                    require(member and member.file_size == path.stat().st_size, "Unexpected file or size")
                    with path.open("rb") as disk, package.open(member) as original:
                        require(hashlib.file_digest(disk, "sha256").digest() ==
                                hashlib.file_digest(original, "sha256").digest(), "Changed file")
            visit(image)
            require(not files and os.access(image / launcher, os.X_OK), "Incomplete or non-executable image")
            return marker.split()[-1]


def move(source, dest):
    # Never replace even an empty destination that appeared during validation.
    if os.name == "nt":
        source.rename(dest)
    elif sys.platform == "linux":
        libc = ctypes.CDLL(None, use_errno=True)
        if libc.renameat2(-100, os.fsencode(source), -100, os.fsencode(dest), 1):
            raise OSError(ctypes.get_errno(), "Exclusive rename failed")
        parent = os.open(dest.parent, os.O_RDONLY | os.O_DIRECTORY)
        try:
            os.fsync(parent)
        finally:
            os.close(parent)
    else:
        raise ValueError("Unsupported platform")


def recover(root, backup, old, digest, current=None, current_digest=None, apply=False):
    root, backup = root.absolute(), backup.absolute()
    require(root.parent == backup.parent and root != backup and
            root.name not in ("", "..") and not root.name.startswith(".cloudstream-"),
            "Expected sibling installation and backup paths")
    require(re.fullmatch(r"\.cloudstream-backup-[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}",
                         backup.name), "Unexpected backup name")
    platform = verify(backup, old, digest)
    parked = None
    if os.path.lexists(root):
        require(current and current_digest, "Existing installation requires its own verified ZIP and digest")
        require(verify(root, current, current_digest) == platform, "Platform mismatch")
        parked = root.with_name(".cloudstream-unconfirmed-" + str(uuid.uuid4()))
    else:
        require(current is None and current_digest is None, "Expected active image is absent")
    if not apply:
        return "Verified only. No changes."
    if parked:
        move(root, parked)
    try:
        move(backup, root)
    except OSError:
        if parked and not os.path.lexists(root):
            move(parked, root)
        raise
    return "Backup restored." + (" Preserved " + parked.name if parked else "")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("root", "backup", "old"):
        parser.add_argument(name, type=Path)
    parser.add_argument("digest", help="Independently verified SHA-256 of the previous ZIP")
    parser.add_argument("--current", type=Path)
    parser.add_argument("--current-digest")
    parser.add_argument("--apply", action="store_true")
    print(recover(**vars(parser.parse_args())))
