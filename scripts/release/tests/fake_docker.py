#!/usr/bin/env python3
"""TEST DOUBLE ONLY. No Docker daemon, application process or database is started."""
import hashlib
import io
import json
import os
from pathlib import Path
import sys
import tarfile
import zipfile

a = sys.argv[1:]
root = Path(os.environ["FAKE_DOCKER_ROOT"])
with (root / "calls.jsonl").open("a") as log:
    log.write(json.dumps(a) + "\n")


def fail(message):
    sys.exit(message)


def archive_bytes(name="data.txt", value=b"fictional fixture"):
    data = io.BytesIO()
    with tarfile.open(fileobj=data, mode="w:gz") as tar:
        entry = tarfile.TarInfo(name)
        entry.size = len(value)
        tar.addfile(entry, io.BytesIO(value))
    return data.getvalue()


if a[:1] == ["info"]:
    print("linux")
elif a[:2] == ["context", "inspect"]:
    print(os.environ.get("FAKE_DOCKER_ENDPOINT", "unix:///var/run/docker.sock"))
elif a[:2] == ["compose", "version"]:
    print(os.environ.get("FAKE_COMPOSE_VERSION", "2.39.0"))
elif a[:1] == ["ps"]:
    if os.environ.get("FAKE_OWNER"):
        print("foreign-container")
elif a[:1] == ["inspect"]:
    print(os.environ.get("FAKE_OWNER", ""))
elif a[:2] == ["volume", "ls"]:
    if os.environ.get("FAKE_ORPHAN_VOLUME"):
        print("orphaned_metadata")
elif a[:2] == ["image", "load"]:
    pass
elif a[:2] == ["image", "inspect"]:
    if "--format" not in a:
        sys.exit(1)  # Private builder checks tag reuse before any build.
    fmt = a[a.index("--format") + 1]
    if fmt == "{{.Id}}":
        print("sha256:" + ("0" * 64 if os.environ.get("FAKE_BAD_IMAGE") else hashlib.sha256(a[-1].encode()).hexdigest()))
    else:
        print(os.environ.get("FAKE_IMAGE_PLATFORM", "linux/amd64"))
elif a[:1] in (["build"], ["pull"], ["tag"]):
    if os.environ.get("FAKE_BUILD_FAIL"):
        fail("simulated build failure")
elif a[:1] == ["create"]:
    print("fixture-api" if "/api:" in a[1] else "fixture-console")
elif a[:1] == ["export"]:
    if a[-1] == "fixture-api":
        jar = io.BytesIO()
        with zipfile.ZipFile(jar, "w") as z:
            z.writestr("BOOT-INF/classes/io/forgetdm/Demo.class", b"fixture bytecode")
        data = archive_bytes("app/app.jar", jar.getvalue())
    else:
        data = archive_bytes("app/server.js", b"// compiled fixture")
    Path(a[a.index("--output") + 1]).write_bytes(data)
elif a[:2] == ["container", "rm"]:
    pass
elif a[:2] == ["image", "save"]:
    Path(a[a.index("--output") + 1]).write_bytes(b"FAKE IMAGES FOR TESTS ONLY; NOT DEPLOYABLE")
elif a[:1] == ["compose"]:
    # Strip global Compose arguments, keeping the release path for upgrade assertions.
    release_path = Path(a[a.index("--project-directory") + 1])
    release_text = (release_path / "release.env").read_text()
    rest = a[a.index("-f") + 2:]
    if rest[:1] == ["config"]:
        if "--images" in rest:
            for line in release_text.splitlines():
                if "_IMAGE=" in line:
                    print(line.split("=", 1)[1])
    elif rest[:1] == ["up"]:
        if os.environ.get("FAKE_FAIL_UP") and ("SCENARA_VERSION=" + os.environ["FAKE_FAIL_UP"]) in release_text:
            fail("simulated unhealthy service")
    elif rest[:1] == ["stop"]:
        pass
    elif rest[:1] == ["ps"]:
        print("forgetdm-db\nforgetdm\nfrontend\ngateway")
    elif rest[:1] == ["exec"] and "pg_dump" in rest:
        if os.environ.get("FAKE_BACKUP_FAIL"):
            fail("simulated failed backup")
        sys.stdout.buffer.write(b"PGDMP-fixture-only")
    elif rest[:1] == ["run"]:
        sys.stdout.buffer.write(archive_bytes())
    elif rest[:1] == ["cp"]:
        Path(rest[-1]).write_text("PUBLIC CERTIFICATE FIXTURE")
    elif rest[:1] == ["logs"]:
        print("fixture log")
    else:
        fail("Unhandled fake Compose call: " + repr(rest))
else:
    fail("Unhandled fake Docker call: " + repr(a))
