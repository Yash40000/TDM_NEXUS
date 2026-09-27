"""Real, isolated PostgreSQL 17 recovery acceptance. No Docker/ZFS claims.

Creates only fictional databases in a unique temporary directory. Never uses the
Scenara metadata DB, existing clusters, saved credentials or production ports.
Leaves fixture files/logs for inspection; stops only the clusters this run starts.
The configuration must be exported by PostgresPhysicalSafetyTest, so this tests
the actual Java adapter's generated recovery settings, not a second implementation.
"""
import argparse
import json
import os
from pathlib import Path
import shutil
import socket
import subprocess
import tempfile
import time


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--bin", required=True, type=Path)
    parser.add_argument("--config", required=True, type=Path)
    parser.add_argument("--output-parent", required=True, type=Path)
    args = parser.parse_args()
    native_config = args.config.read_text(encoding="utf-8")
    args.output_parent.mkdir(parents=True, exist_ok=True)
    root = Path(tempfile.mkdtemp(prefix="pg17-acceptance-", dir=args.output_parent.resolve()))
    active = set()
    checks = []
    suffix = ".exe" if os.name == "nt" else ""

    def run(program, *values, ok=True, timeout=120):
        env = dict(os.environ)
        for key in list(env):
            if key.startswith("PG"):
                del env[key]
        env["LC_ALL"] = "C"
        # Windows child servers can inherit pipe handles from pg_ctl. Regular temporary
        # files avoid waiting for EOF from a successfully detached database process.
        with tempfile.TemporaryFile(mode="w+t", encoding="utf-8") as out, tempfile.TemporaryFile(mode="w+t", encoding="utf-8") as err:
            result = subprocess.run([str(args.bin / (program + suffix)), *map(str, values)],
                                    text=True, stdout=out, stderr=err, stdin=subprocess.DEVNULL,
                                    timeout=timeout, env=env)
            out.seek(0)
            err.seek(0)
            result.stdout = out.read()
            result.stderr = err.read()
        if ok and result.returncode:
            raise RuntimeError(f"{program} failed: {result.stderr[-2000:]}")
        return result

    def port():
        with socket.socket() as s:
            s.bind(("127.0.0.1", 0))
            return s.getsockname()[1]

    def start(data, number):
        # Register before launch, so even an uncertain pg_ctl return is reconciled in finally.
        active.add(data)
        run("pg_ctl", "-D", data, "-l", root / (data.name + ".log"), "-w", "-t", "60", "start")
        # pg_ctl/pg_isready are not proof that archive recovery has finished.
        deadline = time.monotonic() + 60
        while time.monotonic() < deadline:
            try:
                if sql(number, "SELECT NOT pg_is_in_recovery()") == "t":
                    return
            except RuntimeError:
                pass
            time.sleep(0.25)
        raise RuntimeError(f"SQL recovery verification timed out for fixture {data.name}")

    def stop(data):
        run("pg_ctl", "-D", data, "-w", "-t", "60", "-m", "fast", "stop")
        active.discard(data)

    def sql(number, query):
        return run("psql", "-XAt", "-v", "ON_ERROR_STOP=1", "-h", "127.0.0.1", "-p", number,
                   "-U", "scenara_lab", "-d", "postgres", "-c", query).stdout.strip()

    def backup(number, destination):
        run("pg_basebackup", "-h", "127.0.0.1", "-p", number, "-U", "scenara_lab", "-D", destination,
            "-Fp", "-Xs", "--checkpoint=fast", "--manifest-checksums=SHA256")
        run("pg_verifybackup", "--exit-on-error", destination)

    def configure(data, number):
        config = native_config.replace("listen_addresses = '*'", "listen_addresses = '127.0.0.1'")
        config = config.replace("port = 5432", f"port = {number}")
        config = config.replace("/var/lib/postgresql/data", data.as_posix())
        (data / "postgresql.conf").write_text(config, encoding="utf-8")
        (data / "postgresql.auto.conf").write_text("# isolated fixture\n", encoding="utf-8")
        (data / "scenara_hba.conf").write_text("local all all trust\nhost all all 127.0.0.1/32 trust\n", encoding="utf-8")
        for name in ("standby.signal", "recovery.signal"):
            (data / name).unlink(missing_ok=True)

    report = {"postgres": run("postgres", "--version").stdout.strip(), "zfsTested": False,
              "dockerTested": False, "fixtureRoot": str(root), "checks": checks}
    if " 17." not in report["postgres"]:
        raise RuntimeError("Use PostgreSQL 17 binaries")
    try:
        source = root / "source"
        run("initdb", "-D", source, "-U", "scenara_lab", "--auth=trust", "--encoding=UTF8", "--no-locale")
        source_port = port()
        configure(source, source_port)
        with (source / "scenara_hba.conf").open("a", encoding="utf-8") as hba:
            hba.write("host replication scenara_lab 127.0.0.1/32 trust\n")
        start(source, source_port)
        sql(source_port, "CREATE TABLE accounts(id text PRIMARY KEY, balance numeric(30,10)); INSERT INTO accounts VALUES ('0001',12345.1234567890),('0002',99.0000000001);")
        identity = sql(source_port, "SELECT system_identifier FROM pg_control_system()")
        base = root / "full1"
        backup(source_port, base)
        checks.append("full physical backup: manifest, SHA256 file checksums and required WAL verified")

        damaged = root / "damaged"
        shutil.copytree(base, damaged)
        candidate_file = next(p for p in (damaged / "base").rglob("*") if p.is_file() and p.stat().st_size >= 8192)
        with candidate_file.open("r+b") as f:
            f.seek(4096)
            byte = f.read(1)
            f.seek(4096)
            f.write(bytes([byte[0] ^ 255]))
        failure = run("pg_verifybackup", "--exit-on-error", damaged, ok=False)
        assert failure.returncode != 0, "Damaged backup incorrectly verified"
        checks.append("corrupted backup rejected")

        branch = root / "branch"
        shutil.copytree(base, branch)
        branch_port = port()
        configure(branch, branch_port)
        start(branch, branch_port)
        assert sql(branch_port, "SELECT system_identifier FROM pg_control_system()") == identity
        assert sql(branch_port, "SELECT pg_is_in_recovery()") == "f"
        assert sql(branch_port, "SHOW archive_mode") == "off"
        assert sql(branch_port, "SELECT id || ':' || balance FROM accounts ORDER BY id") == "0001:12345.1234567890\n0002:99.0000000001"
        checks.append("recovered branch identity, writable state, exact text keys and decimal values verified")

        stop(branch)
        control = run("pg_controldata", branch).stdout
        assert "shut down" in control and "in production" not in control
        bookmark = root / "closed-bookmark"
        shutil.copytree(branch, bookmark)
        start(branch, branch_port)
        sql(branch_port, "INSERT INTO accounts VALUES('branch-only',7)")
        assert sql(source_port, "SELECT count(*) FROM accounts") == "2"
        checks.append("closed bookmark captured; subsequent clone writes do not change source")

        sql(source_port, "INSERT INTO accounts VALUES('source-only',8)")
        new_base = root / "full2"
        backup(source_port, new_base)
        refreshed = root / "refreshed-candidate"
        shutil.copytree(new_base, refreshed)
        refreshed_port = port()
        configure(refreshed, refreshed_port)
        start(refreshed, refreshed_port)
        assert sql(refreshed_port, "SELECT string_agg(id,',' ORDER BY id) FROM accounts") == "0001,0002,source-only"
        assert sql(branch_port, "SELECT count(*) FROM accounts WHERE id='branch-only'") == "1"
        checks.append("refreshed candidate recovers newer source while previous branch remains usable")
        stop(branch)

        rewound = root / "rewound-candidate"
        shutil.copytree(bookmark, rewound)
        rewound_port = port()
        configure(rewound, rewound_port)
        start(rewound, rewound_port)
        assert sql(rewound_port, "SELECT string_agg(id,',' ORDER BY id) FROM accounts") == "0001,0002"
        assert sql(refreshed_port, "SELECT count(*) FROM accounts") == "3"
        assert sql(source_port, "SELECT count(*) FROM accounts") == "3"
        checks.append("bookmark rewind recovers earlier state without altering refreshed branch or source")
        report["status"] = "PASS"
    except Exception as e:
        report["status"] = "FAIL"
        report["error"] = str(e)
        raise
    finally:
        cleanup_errors = []
        for data in list(active):
            try:
                state = run("pg_ctl", "-D", data, "status", ok=False)
                if state.returncode == 0:
                    stop(data)
            except Exception as e:
                cleanup_errors.append(str(e))
        report["cleanupErrors"] = cleanup_errors
        (root / "report.json").write_text(json.dumps(report, indent=2), encoding="utf-8")
        print(json.dumps(report, indent=2))
        if cleanup_errors:
            raise RuntimeError("Some fixture clusters need operator cleanup; see report")


if __name__ == "__main__":
    main()
