"""Private release gate: inspect a Docker-export tar without extracting it.

This is a bounded first-party source/map/known-secret check, NOT a comprehensive
secret scanner, malware scanner, dependency license audit or anti-decompilation tool.
Third-party node_modules and bundled dependency JARs retain their source/notices.
"""
import io
import re
import shutil
import sys
import tarfile
import tempfile
import zipfile
from pathlib import PurePosixPath

TOKEN = re.compile(rb"(?:gsk_[A-Za-z0-9]{30,}|sk-(?:proj-)?[A-Za-z0-9_-]{35,}|-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----)")
SOURCE_SUFFIXES = {".java", ".ts", ".tsx", ".py", ".vue"}


def check(path, payload=None, templates=False):
    parts = PurePosixPath(path).parts
    if any(p in {".git", "_backups", "Claude outputs"} or p.startswith(".env") for p in parts):
        raise ValueError(f"Private file in runtime: {path}")
    if "node_modules" in parts:
        return
    # These files implement the product's intentional generated-project download feature.
    template = templates and path.startswith("test-projects/")
    if not template and ("src" in parts or PurePosixPath(path).suffix in SOURCE_SUFFIXES):
        raise ValueError(f"First-party source in runtime: {path}")
    if path.endswith((".map", ".p12", ".pfx", ".key")):
        raise ValueError(f"Source map or key material in runtime: {path}")
    if payload is not None and TOKEN.search(payload):
        # Never include the offending content in a log.
        raise ValueError(f"Possible private key/token in runtime: {path}")


def audit_jar(stream):
    with tempfile.TemporaryFile() as jar:
        shutil.copyfileobj(stream, jar)
        jar.seek(0)
        with zipfile.ZipFile(jar) as archive:
            for entry in archive.infolist():
                if entry.is_dir() or not entry.filename.startswith("BOOT-INF/classes/"):
                    continue
                name = entry.filename.removeprefix("BOOT-INF/classes/")
                check(name, templates=True)
                if not name.endswith(".class") and entry.file_size <= 8 * 1024 * 1024:
                    check(name, archive.read(entry), templates=True)


def audit(path):
    seen_app = False
    with tarfile.open(path, mode="r|*") as archive:
        for entry in archive:
            name = entry.name.removeprefix("./")
            if not name.startswith("app/"):
                continue
            seen_app = True
            check(name)
            if not entry.isfile() or "/node_modules/" in name:
                continue
            if name == "app/app.jar":
                audit_jar(archive.extractfile(entry))
            elif entry.size <= 8 * 1024 * 1024:
                check(name, archive.extractfile(entry).read())
    if not seen_app:
        raise ValueError("No /app runtime payload found; refusing an empty inspection")


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit("Usage: audit-runtime.py docker-export.tar")
    try:
        audit(sys.argv[1])
    except (ValueError, tarfile.TarError, zipfile.BadZipFile) as error:
        sys.exit(str(error))
    print("Runtime source/map/known-secret gate passed (not a full security or license audit).")
