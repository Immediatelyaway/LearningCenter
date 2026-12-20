"""Build the isolated x64 sidecar on a Windows, macOS or Linux build host."""
import argparse
import hashlib
from pathlib import Path
import shutil
import subprocess
import sys
from urllib.request import urlopen
import zipfile

SOURCE = Path(__file__).resolve().parent
RUNTIME = "https://www.python.org/ftp/python/3.12.10/python-3.12.10-embed-amd64.zip"
DIGEST = "4acbed6dd1c744b0376e3b1cf57ce906f9dc9e95e68824584c8099a63025a3c3"


def main():
    options = argparse.ArgumentParser()
    options.add_argument("target", type=Path)
    options.add_argument("--archive", type=Path, default=SOURCE.parent/"desktop/dist/graph-runtime/python.zip")
    options.add_argument("--wheels", type=Path, help="Local wheelhouse for an offline build")
    args = options.parse_args()
    if not args.archive.exists():
        args.archive.parent.mkdir(exist_ok=True, parents=True)
        with urlopen(RUNTIME, timeout=90) as response:
            data = response.read()
        if hashlib.sha256(data).hexdigest() != DIGEST:
            raise ValueError("CPython download checksum mismatch")
        args.archive.write_bytes(data)
    if hashlib.sha256(args.archive.read_bytes()).hexdigest() != DIGEST:
        raise ValueError("Invalid CPython archive")
    dest = args.target
    dest.mkdir(parents=True, exist_ok=False)
    with zipfile.ZipFile(args.archive) as archive:
        archive.extractall(dest/"python")
    (dest/"python/python312._pth").write_text("python312.zip\n.\n..\\packages\n..\n", encoding="ascii")
    index = ["--no-index", "--find-links", str(args.wheels)] if args.wheels else []
    subprocess.run([sys.executable, "-m", "pip", "install", "--disable-pip-version-check",
                    "--target", str(dest/"packages"), "--only-binary=:all:", "--platform", "win_amd64",
                    "--python-version", "3.12", "--implementation", "cp", "--abi", "cp312",
                    "--no-compile", "--no-deps", *index, "-r", str(SOURCE/"requirements-win.lock")],
                   check=True)
    shutil.copytree(SOURCE/"lingua_agent", dest/"lingua_agent",
                    ignore=shutil.ignore_patterns("__pycache__", "*.pyc"))


if __name__ == "__main__":
    main()
