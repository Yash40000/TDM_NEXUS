"""Run on Linux: python3 -m unittest discover -s scripts/release/tests -v.

Actual Bash helper + filesystem/permissions; fake Docker, no services or network.
"""
import fcntl
import hashlib
import importlib.util
import io
import json
import os
from pathlib import Path
import shutil
import subprocess
import tarfile
import tempfile
import unittest
import zipfile

ROOT = Path(__file__).resolve().parents[3]
FILES = ["scenara.sh", "compose.yaml", "Caddyfile", "INSTALL.md", "RELEASE-NOTES.txt", "release.env", "images.lock", "images.tar"]
spec = importlib.util.spec_from_file_location("audit_runtime", ROOT / "scripts/release/audit-runtime.py")
audit = importlib.util.module_from_spec(spec)
spec.loader.exec_module(audit)


def checksum(directory):
    (directory / "SHA256SUMS").write_text("".join(
        hashlib.sha256((directory / name).read_bytes()).hexdigest() + "  " + name + "\n" for name in FILES))


class InstallerTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix="scenara-release-test-")
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.bin = self.root / "bin"
        self.bin.mkdir()
        shutil.copy(ROOT / "scripts/release/tests/fake_docker.py", self.bin / "docker")
        (self.bin / "docker").chmod(0o755)
        self.env = dict(os.environ, PATH=str(self.bin) + os.pathsep + os.environ["PATH"], FAKE_DOCKER_ROOT=str(self.root))
        self.state = self.root / "private state"
        self.release = self.make_release("1.0.0")

    def make_release(self, version):
        release = self.root / ("release " + version)
        release.mkdir()
        for name in ("scenara.sh", "compose.yaml", "Caddyfile"):
            shutil.copy(ROOT / "deploy/linux" / name, release / name)
        (release / "INSTALL.md").write_text("fixture guide")
        (release / "RELEASE-NOTES.txt").write_text("fixture only")
        (release / "images.tar").write_bytes(b"FAKE TEST IMAGES")
        refs = dict(API=f"scenara/api:{version}-amd64", CONSOLE=f"scenara/console:{version}-amd64",
                    DB=f"scenara/postgres:{version}-amd64", GATEWAY=f"scenara/gateway:{version}-amd64")
        (release / "release.env").write_text(f"SCENARA_VERSION={version}\nSCENARA_PLATFORM=linux/amd64\n" +
            "".join(f"SCENARA_{key}_IMAGE={value}\n" for key, value in refs.items()))
        (release / "images.lock").write_text("".join(f"{ref} sha256:{hashlib.sha256(ref.encode()).hexdigest()}\n" for ref in refs.values()))
        checksum(release)
        return release

    def run_helper(self, *args, release=None, ok=True, **extra_env):
        result = subprocess.run(["bash", str((release or self.release) / "scenara.sh"), "--state-dir", str(self.state), *args],
            env=dict(self.env, **extra_env), text=True, capture_output=True, timeout=20)
        if ok:
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        else:
            self.assertNotEqual(result.returncode, 0, result.stdout + result.stderr)
        return result

    def init(self):
        self.run_helper("init", "--host", "scenara.example.internal")

    def calls(self):
        path = self.root / "calls.jsonl"
        return [json.loads(line) for line in path.read_text().splitlines()] if path.exists() else []

    def test_init_generates_distinct_secrets_without_logging_and_never_overwrites(self):
        result = self.run_helper("init", "--host", "scenara.internal")
        config = self.state / "config.env"
        initial = config.read_text()
        secrets = [line.split("=", 1)[1] for line in initial.splitlines() if line.startswith("FORGETDM_")]
        self.assertEqual(len(set(secrets)), 4)
        for secret in secrets:
            self.assertRegex(secret, "^[a-f0-9]{64}$")
            self.assertNotIn(secret, result.stdout + result.stderr)
        self.assertEqual(config.stat().st_mode & 0o777, 0o600)
        self.run_helper("init", "--host", "different.internal", ok=False)
        self.assertEqual(config.read_text(), initial)
        self.assertEqual(self.calls(), [])

    def test_init_rejects_host_injection(self):
        self.run_helper("init", "--host", "host;touch injected", ok=False)
        self.assertFalse((self.state / "config.env").exists())

    def test_template_is_not_misrepresented_as_built_release(self):
        self.run_helper("verify", release=ROOT / "deploy/linux", ok=False)

    def test_release_tamper_fails_before_docker(self):
        (self.release / "compose.yaml").write_text("tampered")
        self.run_helper("install", ok=False)
        self.assertEqual(self.calls(), [])

    def test_checksum_path_traversal_refused(self):
        (self.release / "SHA256SUMS").write_text("a" * 64 + "  ../private\n")
        self.run_helper("verify", ok=False)

    def test_private_permissions_required(self):
        self.init()
        (self.state / "config.env").chmod(0o644)
        self.run_helper("doctor", ok=False)
        self.assertEqual(self.calls(), [])

    def test_old_compose_refused(self):
        self.init()
        self.run_helper("doctor", FAKE_COMPOSE_VERSION="v2.23.0", ok=False)

    def test_remote_docker_is_refused(self):
        self.init()
        self.run_helper("install", FAKE_DOCKER_ENDPOINT="ssh://remote", ok=False)
        self.assertFalse(any("up" in c or c[:2] == ["image", "load"] for c in self.calls()))

    def test_offline_install_pins_images_no_build_or_pull(self):
        self.init()
        self.run_helper("install")
        self.assertEqual((self.state / "active-release").read_text().strip(), str(self.release))
        up = next(call for call in self.calls() if "up" in call)
        self.assertIn("--no-build", up)
        self.assertEqual(up[up.index("--pull") + 1], "never")
        self.assertIn("--wait", up)
        self.assertFalse(any(c[0] in {"build", "pull"} for c in self.calls()))

    def test_wrong_image_identity_never_starts(self):
        self.init()
        self.run_helper("install", FAKE_BAD_IMAGE="1", ok=False)
        self.assertFalse(any("up" in call for call in self.calls()))

    def test_wrong_image_architecture_never_starts(self):
        self.init()
        self.run_helper("install", FAKE_IMAGE_PLATFORM="linux/arm64", ok=False)
        self.assertFalse(any("up" in call for call in self.calls()))

    def test_existing_foreign_project_and_orphan_volumes_refused(self):
        self.init()
        self.run_helper("install", FAKE_OWNER="/another/install", ok=False)
        self.run_helper("install", FAKE_ORPHAN_VOLUME="1", ok=False)
        self.assertFalse(any("up" in call for call in self.calls()))

    def test_configuration_is_not_executed_as_shell(self):
        self.init()
        tripwire = self.root / "EXECUTED"
        with (self.state / "config.env").open("a") as stream:
            stream.write(f"UNRELATED=$(touch {tripwire})\n")
        self.run_helper("doctor")
        self.assertFalse(tripwire.exists())

    def test_unhealthy_install_is_failure_not_success(self):
        self.init()
        result = self.run_helper("install", FAKE_FAIL_UP="1.0.0", ok=False)
        self.assertNotIn("Scenara is healthy", result.stdout)
        self.run_helper("status")  # Failed release remains inspectable/recoverable.

    def test_second_mutating_operation_is_locked(self):
        self.init()
        with (self.state / "operation.lock").open("w") as lock:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            self.run_helper("install", ok=False)
        self.assertFalse(any("up" in call for call in self.calls()))

    def test_backup_requires_maintenance_and_backs_up_all_persistent_payloads(self):
        self.init()
        self.run_helper("install")
        self.run_helper("backup", ok=False)
        self.run_helper("backup", "--maintenance")
        backup = next((self.state / "backups").iterdir())
        for name in ("metadata.dump", "files.tar.gz", "certificates.tar.gz", "config.env", "release.env", "COMPLETE", "SHA256SUMS"):
            self.assertTrue((backup / name).is_file(), name)
        self.assertEqual(subprocess.run(["sha256sum", "-c", "SHA256SUMS"], cwd=backup, capture_output=True).returncode, 0)

    def test_failed_backup_has_no_complete_marker_and_restarts_old_release(self):
        self.init()
        self.run_helper("install")
        result = self.run_helper("backup", "--maintenance", FAKE_BACKUP_FAIL="1", ok=False)
        self.assertIn("attempting to restart", result.stderr)
        self.assertFalse(list((self.state / "backups").glob("*/COMPLETE")))

    def test_upgrade_backs_up_before_start_and_preserves_secrets(self):
        self.init()
        self.run_helper("install")
        before = (self.state / "config.env").read_bytes()
        newer = self.make_release("1.1.0")
        self.run_helper("upgrade", "--maintenance", release=newer)
        calls = self.calls()
        backup_index = next(i for i, c in enumerate(calls) if "pg_dump" in c)
        new_up_index = next(i for i, c in enumerate(calls) if "up" in c and str(newer) in c)
        self.assertLess(backup_index, new_up_index)
        self.assertEqual((self.state / "config.env").read_bytes(), before)
        self.assertEqual((self.state / "active-release").read_text().strip(), str(newer))
        self.run_helper("start", ok=False)  # Old release cannot silently downgrade.

    def test_failed_upgrade_backup_never_starts_new_release(self):
        self.init()
        self.run_helper("install")
        newer = self.make_release("1.1.0")
        self.run_helper("upgrade", "--maintenance", release=newer, FAKE_BACKUP_FAIL="1", ok=False)
        self.assertEqual((self.state / "active-release").read_text().strip(), str(self.release))
        self.assertFalse(any("up" in c and str(newer) in c for c in self.calls()))

    def test_migration_startup_failure_does_not_automatically_downgrade(self):
        self.init()
        self.run_helper("install")
        newer = self.make_release("1.1.0")
        self.run_helper("upgrade", "--maintenance", release=newer, FAKE_FAIL_UP="1.1.0", ok=False)
        last_up = [c for c in self.calls() if "up" in c][-1]
        self.assertIn(str(newer), last_up)
        self.assertTrue(list((self.state / "backups").glob("*/COMPLETE")))

    def test_downgrade_refused_before_backup(self):
        self.init()
        self.run_helper("install")
        older = self.make_release("0.9.0")
        self.run_helper("upgrade", "--maintenance", release=older, ok=False)
        self.assertFalse(any("pg_dump" in c for c in self.calls()))

    def test_stop_never_removes_volumes(self):
        self.init()
        self.run_helper("install")
        self.run_helper("stop")
        self.assertFalse(any("down" in c or "prune" in c for c in self.calls()))


class RuntimeAuditTests(unittest.TestCase):
    def test_runtime_bundles_allowed_but_source_maps_and_sources_blocked(self):
        audit.check("app/.next/server/app/page.js", b"compiled")
        audit.check("app/node_modules/vendor/index.ts", b"dependency")
        audit.check("test-projects/selenium-java/src/test/Test.java", b"generated template", templates=True)
        for path in ("app/src/page.tsx", "app/page.ts", "app/.next/page.js.map", "app/.env.production", "app/.git/config", "app/key.pem"):
            with self.subTest(path=path):
                if path.endswith(".pem"):
                    with self.assertRaises(ValueError): audit.check(path, b"-----BEGIN PRIVATE KEY-----")
                else:
                    with self.assertRaises(ValueError): audit.check(path)

    def test_tokens_blocked_without_echoing_value(self):
        token = b"gsk_" + b"a" * 40
        with self.assertRaises(ValueError) as caught:
            audit.check("app/server.js", token)
        self.assertNotIn(token.decode(), str(caught.exception))

    def test_jar_bytecode_allowed_source_refused(self):
        for suffix, succeeds in (("class", True), ("java", False)):
            stream = io.BytesIO()
            with zipfile.ZipFile(stream, "w") as jar:
                jar.writestr("BOOT-INF/classes/io/forgetdm/Test." + suffix, "fixture")
            stream.seek(0)
            if succeeds:
                audit.audit_jar(stream)
            else:
                with self.assertRaises(ValueError): audit.audit_jar(stream)

    def test_compose_runtime_contract(self):
        compose = (ROOT / "deploy/linux/compose.yaml").read_text()
        self.assertNotIn("build:", compose)
        self.assertNotIn("docker.sock", compose)
        self.assertNotIn("privileged:", compose)
        self.assertNotIn(":5432\"", compose)
        self.assertIn('SCENARA_ORACLE_NATIVE_ENABLED: "false"', compose)
        self.assertIn('FORGETDM_VIRTUALIZATION_ZFS_POSTGRES_NATIVE_ENABLED: "false"', compose)

    def test_yaml_services_health_and_network_exposure(self):
        try:
            import yaml
        except ImportError:
            self.skipTest("Optional PyYAML structural check requires PyYAML")
        services = yaml.safe_load((ROOT / "deploy/linux/compose.yaml").read_text())["services"]
        self.assertEqual(set(services), {"forgetdm-db", "forgetdm", "frontend", "gateway"})
        for name, service in services.items():
            self.assertNotIn("build", service)
            self.assertEqual(service["restart"], "unless-stopped")
            self.assertEqual(service["logging"]["options"]["max-file"], "5")
            if name != "gateway":
                self.assertNotIn("ports", service)
        self.assertEqual(services["gateway"]["ports"], ["80:80", "443:443"])
        self.assertEqual(services["gateway"]["depends_on"]["frontend"]["condition"], "service_healthy")


class BuilderTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix="scenara-build-test-")
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        for name in ("scripts/release/build-linux.sh", "scripts/release/audit-runtime.py", "docs/INSTALL_LINUX.md",
                     "deploy/linux/api.Dockerfile", "deploy/linux/scenara.sh", "deploy/linux/compose.yaml",
                     "deploy/linux/Caddyfile", "frontend/Dockerfile"):
            destination = self.root / name
            destination.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy(ROOT / name, destination)
        (self.root / "bin").mkdir()
        shutil.copy(ROOT / "scripts/release/tests/fake_docker.py", self.root / "bin/docker")
        (self.root / "bin/docker").chmod(0o755)
        self.env = dict(os.environ, FAKE_DOCKER_ROOT=str(self.root), PATH=str(self.root / "bin") + os.pathsep + os.environ["PATH"])
        # Temporary private repository only; no commits/settings touch the user's repository.
        subprocess.run(["git", "init", "-q", str(self.root)], check=True)
        subprocess.run(["git", "-C", str(self.root), "-c", "user.name=Release Test", "-c", "user.email=test@example.invalid",
                        "-c", "commit.gpgsign=false", "commit", "--allow-empty", "-qm", "fixture"], check=True)
        (self.root / ".env").write_text("PRIVATE_FILE_MUST_NOT_BE_DELIVERED=yes\n")
        (self.root / "Private.java").write_text("private fixture source")

    def build(self, ok=True, **env):
        result = subprocess.run(["bash", str(self.root / "scripts/release/build-linux.sh"), "1.0.0", "linux/amd64"],
                                env=dict(self.env, **env), capture_output=True, text=True, timeout=30)
        self.assertEqual(result.returncode == 0, ok, result.stdout + result.stderr)
        return result

    def test_archive_allowlist_excludes_repo_private_files_and_source(self):
        self.build()
        name = "scenara-linux-1.0.0-amd64"
        with tarfile.open(self.root / "dist-linux" / (name + ".tar.gz")) as archive:
            self.assertEqual(set(archive.getnames()), {name + "/" + file for file in FILES + ["SHA256SUMS"]})
        release = self.root / "dist-linux" / name
        self.assertEqual(subprocess.run(["bash", str(release / "scenara.sh"), "verify"], capture_output=True).returncode, 0)
        self.assertIn("sha256:", (release / "images.lock").read_text())
        self.build(ok=False)  # Never overwrite a published version.

    def test_build_failure_cannot_publish_an_archive(self):
        self.build(ok=False, FAKE_BUILD_FAIL="1")
        self.assertFalse(list((self.root / "dist-linux").glob("*.tar.gz")))


if __name__ == "__main__":
    unittest.main()
