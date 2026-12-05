"""Assemble a branded app image from the sanitized Compose image."""
import argparse
import os
from pathlib import Path
import shutil
import subprocess

parser = argparse.ArgumentParser()
parser.add_argument("platform", choices=("linux", "windows"))
parser.add_argument("base", type=Path)
parser.add_argument("source", type=Path)
parser.add_argument("out", type=Path)
args = parser.parse_args()
packaging = Path(__file__).resolve().parent
windows = args.platform == "windows"
bin_dir = Path(os.environ["JAVA_HOME"]) / "bin"

def run(tool, *arguments):
    binary = bin_dir / (tool + (".exe" if windows else ""))
    subprocess.run([str(binary), *map(str, arguments)], check=True)

product = "CloudStream Desktop"
output = args.out.resolve()
output.mkdir(exist_ok=False)
app = args.base / ("app" if windows else "lib/app")
runtime = args.base / ("runtime" if windows else "lib/runtime")
input_dir = output / "input"
shutil.copytree(app, input_dir, ignore=shutil.ignore_patterns("*.cfg", ".jpackage.xml"))
classes = output / "classes"
classes.mkdir()
run("javac", "--release", "17", "-d", classes, packaging / "ReleaseLauncher.java")
run("jar", "--create", "--file", input_dir / "release-launcher.jar",
    "--date=2026-12-04T00:00:00Z", "-C", classes, ".")

resources = input_dir / "resources"
shutil.copy2(args.source / "THIRD_PARTY_NOTICES.md", resources / "SOURCE-AND-ATTRIBUTION.md")
if windows:
    shutil.copy2(output.parent / "Prerequisites.exe", resources)
icon = args.source / "desktopApp/src/desktop-icons" / ("icon-windows.ico" if windows else "icon-linux.png")
separator = "\\" if windows else "/"
run("jpackage", "--type", "app-image", "--name", product, "--app-version", "1.0.0",
    "--vendor", "CloudStream Desktop contributors", "--description", "Unofficial independent CloudStream desktop derivative",
    "--input", input_dir, "--main-jar", "release-launcher.jar", "--main-class", "cloudstream.release.ReleaseLauncher",
    "--dest", output, "--icon", icon, "--runtime-image", runtime,
    "--java-options", "-Dcompose.application.resources.dir=$APPDIR" + separator + "resources",
    "--java-options", "-Dcompose.application.configure.swing.globals=true",
    "--java-options", "-Dskiko.library.path=$APPDIR",
    "--java-options", "--enable-native-access=ALL-UNNAMED")
if not windows:
    shutil.copy2(packaging / "Start-CloudStream-Desktop.sh", output / product)
