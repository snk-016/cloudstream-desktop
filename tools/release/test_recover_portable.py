# SPDX-License-Identifier: GPL-3.0-only
import hashlib
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
import uuid
import zipfile

import recover_portable as recovery


class Recovery(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        parent = Path(directory.name)
        self.root = parent / "CloudStream"
        self.next = parent / (".cloudstream-next-" + str(uuid.uuid4()))
        self.backup = parent / (".cloudstream-backup-" + str(uuid.uuid4()))
        self.exe = Path("CloudStream.exe" if os.name == "nt" else "bin/CloudStream")
        self.old = self.fixture(self.root, "1.0.0")
        self.new = self.fixture(self.next, "1.1.0")

    def fixture(self, root, version):
        launcher = root / self.exe
        launcher.parent.mkdir(parents=True)
        launcher.write_text(version)
        launcher.chmod(0o755)
        platform = "WINDOWS" if os.name == "nt" else "LINUX"
        marker = root / "desktop-image.txt"
        marker.write_text(version + " " + platform)
        archive = root.parent / (version + ".zip")
        with zipfile.ZipFile(archive, "x") as z:
            z.write(launcher, "CloudStream/" + self.exe.as_posix())
            z.write(marker, "CloudStream/desktop-image.txt")
        return archive, hashlib.sha256(archive.read_bytes()).hexdigest()

    def interrupt(self, moves):
        # No cleanup handler runs in the failed process.
        code = ("import os,sys; root,backup,new,n=sys.argv[1:]; os.rename(root,backup);"
                "int(n)>=2 and os.rename(new,root); int(n)==3 and os.rename(root,new); os._exit(17)")
        child = subprocess.run([sys.executable, "-c", code, self.root, self.backup, self.next, str(moves)],
                               timeout=10, check=False)
        self.assertEqual(child.returncode, 17)

    def restore(self, *current):
        recovery.recover(self.root, self.backup, *self.old, *current, apply=True)

    def test_missing_launcher(self):
        self.interrupt(1)
        recovery.recover(self.root, self.backup, *self.old)
        self.assertFalse(self.root.exists())
        self.restore()
        self.assertEqual((self.root / self.exe).read_text(), "1.0.0")

    def test_unconfirmed_preserved(self):
        self.interrupt(2)
        with self.assertRaises(ValueError):
            self.restore()
        self.restore(*self.new)
        parked, = self.root.parent.glob(".cloudstream-unconfirmed-*")
        self.assertEqual((parked / self.exe).read_text(), "1.1.0")

    def test_interrupted_rollback(self):
        self.interrupt(3)
        self.restore()
        self.assertTrue(self.next.exists())
        self.assertEqual((self.root / self.exe).read_text(), "1.0.0")

    def test_modified_or_untrusted(self):
        self.interrupt(1)
        with self.assertRaises(ValueError):
            recovery.recover(self.root, self.backup, self.old[0], "0"*64, apply=True)
        (self.backup / self.exe).write_text("1.9.9")
        with self.assertRaises(ValueError):
            self.restore()
        self.assertFalse(self.root.exists())

    def test_locked_backup(self):
        self.interrupt(2)
        move = recovery.move

        def locked(source, dest):
            if source == self.backup:
                raise PermissionError()
            move(source, dest)

        with patch.object(recovery, "move", locked), self.assertRaises(PermissionError):
            self.restore(*self.new)
        self.assertEqual((self.root / self.exe).read_text(), "1.1.0")
        self.assertTrue(self.backup.exists())


if __name__ == "__main__":
    unittest.main()
