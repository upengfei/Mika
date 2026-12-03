"""Build, smoke-test and archive the desktop CLI on the current platform."""

import argparse
import json
import os
from pathlib import Path
import subprocess
import sys
import tarfile
import tempfile
from zipfile import ZIP_DEFLATED, ZipFile


REPO = Path(__file__).resolve().parents[2]
CLI = REPO / "tools/mika"
sys.path.insert(0, str(CLI / "tests"))

from test_mika_cli import api, SNAPSHOT, TOKEN


def smoke_test(executable, directory):
    def run(*args):
        return subprocess.run([str(executable), *args], cwd=directory, text=True, encoding="utf-8",
                              capture_output=True, check=True, timeout=30).stdout

    version = run("--version").strip()
    if not version.startswith("shike "):
        raise RuntimeError(f"Unexpected CLI identity: {version}")
    if "usage: shike doctor" not in run("doctor", "--help"):
        raise RuntimeError("The packaged command could not display the doctor usage.")

    token_file = directory / "token"
    token_file.write_text(TOKEN, encoding="utf-8")
    with api() as server:
        options = ("--url", f"http://127.0.0.1:{server.server_port}", "--token-file", str(token_file), "--json")
        connection = json.loads(run(*options, "connect"))
        if not connection.get("connected") or connection.get("transport") != "http":
            raise RuntimeError("The packaged command could not connect to the test server.")
        status = json.loads(run(*options, "task", "status", SNAPSHOT["task_id"]))
        if status != SNAPSHOT:
            raise RuntimeError("The packaged command did not return the expected task status.")
        if not all(method == "GET" for method, _, _ in server.calls):
            raise RuntimeError("The packaging smoke test should only read the test server.")


def verify_desk_assets(executable):
    from PyInstaller.archive.readers import CArchiveReader

    entries = CArchiveReader(str(executable)).toc
    packaged = {name.replace("\\", "/") for name in entries}
    desk = CLI / "scripts/mika_desk"
    expected = {f"mika_desk/{path.name}" for path in desk.iterdir()
                if path.suffix in {".html", ".css", ".js", ".png"}}
    if not expected or not expected.issubset(packaged):
        raise RuntimeError(f"The packaged desk is missing assets: {sorted(expected - packaged)}")


def package(platform, output):
    output.mkdir(parents=True, exist_ok=True)
    name = f"shike-cli-{platform}"
    windows = os.name == "nt"
    with tempfile.TemporaryDirectory(prefix="shike-cli-") as directory:
        root = Path(directory)
        subprocess.run([
            sys.executable, "-m", "PyInstaller", "--noconfirm", "--onefile", "--name", "shike",
            "--paths", str(CLI / "scripts"),
            "--add-data", f"{CLI / 'scripts/mika_desk'}:mika_desk",
            "--distpath", str(root / "dist"), "--workpath", str(root / "build"),
            "--specpath", str(root), str(CLI / "scripts/shike_cli.py"),
        ], cwd=CLI, check=True)
        binary = root / "dist" / ("shike.exe" if windows else "shike")
        verify_desk_assets(binary)
        smoke_test(binary, root)
        files = {binary.name: binary, "LICENSE": CLI / "LICENSE"}
        if windows:
            archive = output / f"{name}.zip"
            with ZipFile(archive, mode="w", compression=ZIP_DEFLATED) as bundle:
                for filename, path in files.items():
                    bundle.write(path, arcname=filename)
        else:
            archive = output / f"{name}.tar.gz"
            with tarfile.open(archive, mode="w:gz") as bundle:
                for filename, path in files.items():
                    bundle.add(path, arcname=filename)
    print(f"Verified and packaged {archive}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--platform", required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    package(args.platform, args.output.resolve())
