#!/usr/bin/python3
"""Experimental Oracle 19c backup -> NOOPEN auxiliary -> CLOSED ZFS snapshot.

Fixed stdin/stdout JSON protocol. Install root-owned at /opt/scenara/oracle-native/worker.py.
The initial restore does not open a database. Separately gated lifecycle.py handles lab-only
opening/cloning. Neither path publishes application-ready VDBs, destroys datasets, rolls them
back in place, executes source writes, or accepts shell commands.
"""
import hashlib
import json
import os
import pathlib
import re
import socket
import subprocess
import sys
import time
import importlib.util

CONFIG = pathlib.Path("/etc/scenara/oracle-native.json")
PARAMETERS = ("stagingHost", "stagingDatabaseName", "stagingRoot", "backupDirectory", "oracleHome", "zfsDataset")
STAGES = {"PREFLIGHT", "BACKUP_VERIFY", "AUXILIARY_START", "RMAN_DUPLICATE", "VERIFY_MOUNTED", "AUXILIARY_STOP", "ZFS_SNAPSHOT", "COMPLETE"}


class Blocked(Exception):
    def __init__(self, code):
        super().__init__(code)
        self.code = code


def require(condition, code):
    if not condition:
        raise Blocked(code)


def digest(value):
    return hashlib.sha256(json.dumps(value, sort_keys=True, separators=(",", ":")).encode()).hexdigest()


def real_path(value, directory=True):
    require(isinstance(value, str) and re.fullmatch(r"(/[A-Za-z0-9_][A-Za-z0-9_.-]*){2,}", value), "UNSAFE_PATH")
    p = pathlib.Path(value)
    require(str(p) == value and not any(x in (".", "..") for x in p.parts), "UNSAFE_PATH")
    require(p.resolve(strict=True) == p and not p.is_symlink(), "SYMLINK_PATH")
    require(p.is_dir() if directory else p.is_file(), "PATH_TYPE")
    return p


def inside(path, root):
    return path != root and path.is_relative_to(root)


def atomic_json(path, value):
    # Private, pre-existing state directory. No broad removal or recursive cleanup.
    tmp = path.with_suffix(".tmp")
    fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC | os.O_NOFOLLOW, 0o600)
    with os.fdopen(fd, "w") as output:
        json.dump(value, output, sort_keys=True)
        output.flush()
        os.fsync(output.fileno())
    os.replace(tmp, path)
    fd = os.open(path.parent, os.O_DIRECTORY)
    try:
        os.fsync(fd)
    finally:
        os.close(fd)


class Commands:
    def __init__(self, profile, state, run_id):
        self.profile, self.state, self.run_id = profile, state, run_id
        self.env = {"PATH": "/usr/bin:/bin", "LANG": "C", "LC_ALL": "C",
                    "ORACLE_HOME": profile["oracleHome"], "ORACLE_SID": profile["stagingDatabaseName"],
                    "HOME": str(state)}

    LOG_LIMIT = 64_000_000      # whole run log (all commands)
    COMMAND_LIMIT = 8_000_000   # output of one command

    def run(self, args, text="", timeout=120):
        # Raw diagnostics stay in a 0600 local file, never in API responses. The log is appended per
        # command with a header, so the output of every stage survives for a DBA investigation.
        log = self.state / (self.run_id + ".command.log")
        fd = os.open(log, os.O_WRONLY | os.O_CREAT | os.O_APPEND | os.O_NOFOLLOW, 0o600)
        with os.fdopen(fd, "ab") as output:
            header = "\n=== %s exit=? %s ===\n" % (time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()), pathlib.PurePath(args[0]).name)
            output.write(header.encode())
            output.flush()
            start = output.tell()
            require(start <= self.LOG_LIMIT, "COMMAND_OUTPUT_LIMIT")
            try:
                result = subprocess.run(args, input=text.encode(), stdout=output, stderr=subprocess.STDOUT,
                                        timeout=timeout, env=self.env, cwd=self.state, shell=False, close_fds=True)
            except subprocess.TimeoutExpired:
                output.write(b"\n=== TIMEOUT ===\n")
                raise Blocked("COMMAND_TIMEOUT") from None
            output.write(("\n=== exit=%d ===\n" % result.returncode).encode())
        size = log.stat().st_size
        require(size - start <= self.COMMAND_LIMIT and size <= self.LOG_LIMIT, "COMMAND_OUTPUT_LIMIT")
        with log.open("rb") as data:
            data.seek(start)
            chunk = data.read(self.COMMAND_LIMIT + 1)
        text_out = chunk.decode(errors="replace")
        marker = text_out.rfind("\n=== exit=")
        return result.returncode, text_out if marker < 0 else text_out[:marker]

    def sql(self, sql):
        return self.run([self.profile["oracleHome"] + "/bin/sqlplus", "-L", "-S", "/ as sysdba"],
                        "whenever oserror exit failure\nwhenever sqlerror exit failure\n"
                        "set heading off feedback off pagesize 0 linesize 32767 trimspool on echo off\n" + sql + "\nexit;\n")

    def zfs(self, *args):
        code, output = self.run(["/usr/sbin/zfs", *args])
        require(code == 0, "ZFS_COMMAND_FAILED")
        return output.strip()


def load_profile(request):
    require(sys.platform.startswith("linux") and os.geteuid() != 0, "DEDICATED_LINUX_USER_REQUIRED")
    real_path(str(CONFIG), directory=False)
    info = CONFIG.stat()
    require(info.st_uid == 0 and not (info.st_mode & 0o022), "CONFIG_NOT_ROOT_PROTECTED")
    require(CONFIG.stat().st_size <= 128_000, "CONFIG_TOO_LARGE")
    config = json.loads(CONFIG.read_text())
    require(config.get("enabled") is True and config.get("isolatedLabAcknowledged") is True, "WORKER_DISABLED")
    require(config.get("machineId") == pathlib.Path("/etc/machine-id").read_text().strip(), "HOST_IDENTITY_CHANGED")
    require(config.get("workerUid") == os.geteuid(), "WRONG_WORKER_USER")
    state = real_path(config["stateDirectory"])
    require(state.stat().st_uid == os.geteuid() and not (state.stat().st_mode & 0o077), "STATE_NOT_PRIVATE")
    p = config["profiles"].get(request["profileId"])
    require(p is not None and p.get("enabled") is True, "PROFILE_DISABLED")
    require(p.get("stagingHost") in {socket.gethostname(), socket.getfqdn()}, "WRONG_HOST")
    # Aliases must not let two profiles race against one SID or storage root.
    active = [v for v in config["profiles"].values() if v.get("enabled") is True]
    for key in ("stagingDatabaseName", "stagingRoot", "zfsDataset"):
        require(len({v.get(key) for v in active}) == len(active), "DUPLICATE_WORKER_RESOURCE")
    for key in ("stagingRoot", "backupDirectory", "oracleHome"):
        other = real_path(p[key])
        require(state != other and not state.is_relative_to(other) and not other.is_relative_to(state), "STATE_PATH_OVERLAP")
        if key == "stagingRoot":
            require(other.stat().st_uid == os.geteuid() and not (other.stat().st_mode & 0o077), "STAGING_NOT_PRIVATE")
    return p, state


def validate_request(request, p):
    require(request.get("action") in {"probe", "execute", "status", "release"}, "UNSUPPORTED_ACTION")
    require(re.fullmatch(r"[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}", request.get("runId", "")), "INVALID_RUN_ID")
    require(re.fullmatch(r"[A-Za-z0-9_-]{1,64}", request.get("profileId", "")), "INVALID_PROFILE")
    params = request.get("parameters", {})
    require(all(params.get(k) == p.get(k) for k in PARAMETERS), "PROFILE_SETTINGS_CHANGED")
    for name in ("sourceDbid", "sourceResetlogsScn"):
        require(re.fullmatch(r"[1-9][0-9]{0,37}", str(params.get(name, ""))) and params[name] == p.get(name), "SOURCE_IDENTITY_MISMATCH")
    require(request.get("sourceDatabaseName") == p.get("sourceDatabaseName"), "SOURCE_IDENTITY_MISMATCH")
    for name in ("sourceDatabaseName", "stagingDatabaseName"):
        require(re.fullmatch(r"[A-Z][A-Z0-9]{0,7}", p.get(name, "")), "INVALID_DATABASE_NAME")
    require(p["sourceDatabaseName"] != p["stagingDatabaseName"], "SOURCE_TARGET_SAME_NAME")
    require(params.get("scope") == p.get("scope") and params["scope"] in {"WHOLE_DATABASE", "WHOLE_CDB_ALL_PDBS"}, "SCOPE_MISMATCH")
    require(re.fullmatch(r"[1-9][0-9]{0,37}", str(params.get("untilScnExclusive", ""))), "INVALID_SCN")
    require(re.fullmatch(r"[A-Za-z][A-Za-z0-9_-]*(/[A-Za-z0-9][A-Za-z0-9_-]*){2,}", p.get("zfsDataset", "")), "INVALID_DATASET")


def preflight(request, p, commands):
    validate_request(request, p)
    root, backups, home = (real_path(p[k]) for k in ("stagingRoot", "backupDirectory", "oracleHome"))
    for a, b in ((root, backups), (root, home), (home, backups)):
        require(a != b and not a.is_relative_to(b) and not b.is_relative_to(a), "PATH_OVERLAP")
    require(not list(root.iterdir()), "STAGING_NOT_EMPTY")
    require(os.statvfs(backups).f_flag & os.ST_RDONLY, "BACKUPS_NOT_READONLY")
    require(not os.statvfs(root).f_flag & os.ST_RDONLY, "STAGING_READONLY")
    for binary in ("sqlplus", "rman"):
        file = real_path(str(home / "bin" / binary), directory=False)
        require(os.access(file, os.X_OK), "MISSING_ORACLE_BINARY")
    code, version = commands.run([str(home / "bin/sqlplus"), "-V"])
    require(code == 0 and re.search(r"Release 19\.", version), "ORACLE_HOME_NOT_19C")
    require(p.get("oracleVersion") and p["oracleVersion"] in version, "ORACLE_PATCH_MISMATCH")
    dataset = p["zfsDataset"]
    require(commands.zfs("list", "-H", "-o", "name,mountpoint", "-r", dataset) == dataset + "\t" + str(root), "DATASET_MOUNT_OR_CHILDREN")
    properties = commands.zfs("get", "-Hp", "-o", "property,value", "guid,mounted,readonly,available", dataset)
    props = dict(line.split("\t", 1) for line in properties.splitlines())
    require(props.get("guid") == str(p.get("datasetGuid")) and props.get("mounted") == "yes" and props.get("readonly") == "off", "DATASET_IDENTITY")
    # Bind mount identity as well as ZFS properties; reject an over-mounted/aliased path.
    code, mounted = commands.run(["/usr/bin/findmnt", "-n", "-T", str(root), "-o", "SOURCE,FSTYPE,TARGET"])
    require(code == 0 and mounted.split() == [dataset, "zfs", str(root)], "MOUNT_IDENTITY")
    require(int(props["available"]) >= int(p["minimumFreeBytes"]) > 0, "INSUFFICIENT_SPACE")
    code, idle = commands.sql("select instance_name from v$instance;")
    require(code != 0 and "ORA-01034" in idle and "ORA-01031" not in idle, "AUXILIARY_NOT_IDLE")
    manifest_path = real_path(str(backups / "scenara-backup-manifest.json"), directory=False)
    require(manifest_path.stat().st_size <= 2_000_000, "MANIFEST_TOO_LARGE")
    manifest = json.loads(manifest_path.read_text())
    require(all(manifest.get(k) == p.get(k) for k in ("sourceDbid", "sourceResetlogsScn", "sourceDatabaseName", "scope", "oracleVersion")), "BACKUP_IDENTITY_MISMATCH")
    scn = int(request["parameters"]["untilScnExclusive"])
    require(int(manifest["minUntilScnExclusive"]) <= scn <= int(manifest["maxUntilScnExclusive"]) and scn > int(p["sourceResetlogsScn"]), "BACKUP_RANGE")
    require(0 < len(manifest["pieces"]) <= 10_000 and 0 < len(manifest["datafiles"]) <= 10_000, "BACKUP_INVENTORY")
    identities, names = [], set()
    for piece in manifest["pieces"]:
        require(re.fullmatch(r"[A-Za-z0-9_][A-Za-z0-9_.-]{0,200}", piece["name"]) and piece["name"] not in names, "UNSAFE_BACKUP_NAME")
        names.add(piece["name"])
        require(re.fullmatch(r"[a-f0-9]{64}", piece["sha256"]), "INVALID_BACKUP_DIGEST")
        path = real_path(str(backups / piece["name"]), directory=False)
        info = path.stat()
        require(info.st_size == piece["bytes"] and info.st_size > 0, "BACKUP_SIZE_CHANGED")
        identities.append([piece["name"], info.st_dev, info.st_ino, info.st_size, info.st_mtime_ns])
    # RMAN catalogs the location: reject unlisted files/subdirectories instead of allowing a hidden backup set.
    require({x.name for x in backups.iterdir()} == names | {"scenara-backup-manifest.json"}, "UNLISTED_BACKUP_FILES")
    require(all(re.fullmatch(r"[0-9]+:[1-9][0-9]*", item) for item in manifest["datafiles"])
            and len(set(manifest["datafiles"])) == len(manifest["datafiles"]), "DATAFILE_INVENTORY")
    return digest({"profile": p, "manifest": manifest, "files": identities}), manifest


def verify_backup_bytes(p, manifest):
    for piece in manifest["pieces"]:
        h = hashlib.sha256()
        with (pathlib.Path(p["backupDirectory"]) / piece["name"]).open("rb") as data:
            for chunk in iter(lambda: data.read(1024 * 1024), b""):
                h.update(chunk)
        require(h.hexdigest() == piece["sha256"], "BACKUP_CHECKSUM_MISMATCH")


def pfile(p):
    root = p["stagingRoot"]
    require(isinstance(p.get("memoryTargetMb"), int) and 512 <= p["memoryTargetMb"] <= 65_536, "INVALID_MEMORY_LIMIT")
    return (f"db_name='{p['stagingDatabaseName']}'\ndb_unique_name='{p['stagingDatabaseName']}'\ndb_domain=''\n"
            f"db_create_file_dest='{root}/data'\ndb_create_online_log_dest_1='{root}/redo'\n"
            f"control_files='{root}/control/control01.ctl'\ndiagnostic_dest='{root}/diagnostics'\naudit_file_dest='{root}/audit'\n"
            f"sga_target={p['memoryTargetMb']}M\npga_aggregate_target=256M\n"
            "cluster_database=false\njob_queue_processes=0\nremote_listener=''\nlocal_listener=''\n"
            "dg_broker_start=false\nlog_archive_dest_state_1=DEFER\n"
            + ("enable_pluggable_database=true\n" if p["scope"] == "WHOLE_CDB_ALL_PDBS" else ""))


def duplicate(request, p):
    return (f"DUPLICATE DATABASE '{p['sourceDatabaseName']}' DBID {p['sourceDbid']} TO '{p['stagingDatabaseName']}'\n"
            f" UNTIL SCN {request['parameters']['untilScnExclusive']}\n BACKUP LOCATION '{p['backupDirectory']}'\n"
            f" PFILE='{p['stagingRoot']}/init{p['stagingDatabaseName']}.ora'\n NOOPEN;\nEXIT;\n")


VERIFY_SQL = """
select 'DB|'||name||'|'||dbid||'|'||open_mode||'|'||cdb||'|'||resetlogs_change# from v$database;
select 'FILE|'||con_id||':'||file#||'|'||name from v$datafile;
select 'PATH|'||name from v$controlfile;
select 'PATH|'||member from v$logfile;
select 'PATH|'||name from v$tempfile;
select 'HEADER|'||con_id||':'||file#||'|'||nvl(error,'OK')||'|'||fuzzy from v$datafile_header;
"""


def verify_mounted(text, p, manifest):
    rows = [line.strip().split("|") for line in text.splitlines() if line.strip()]
    db = [row for row in rows if row[0] == "DB"]
    require(len(db) == 1 and len(db[0]) == 6, "DATABASE_EVIDENCE_MISSING")
    _, name, dbid, mode, cdb, resetlogs = db[0]
    require(name == p["stagingDatabaseName"] and dbid.isdigit() and int(dbid) > 0 and dbid != p["sourceDbid"]
            and mode == "MOUNTED" and cdb == ("YES" if p["scope"] == "WHOLE_CDB_ALL_PDBS" else "NO"), "AUXILIARY_IDENTITY")
    require(resetlogs == p["sourceResetlogsScn"], "RECOVERED_INCARNATION_MISMATCH")
    files = [row for row in rows if row[0] == "FILE"]
    require(len(files) == len(manifest["datafiles"]) and {r[1] for r in files} == set(manifest["datafiles"]), "DATAFILE_COVERAGE")
    headers = [row for row in rows if row[0] == "HEADER"]
    require(len(headers) == len(files) and {r[1] for r in headers} == set(manifest["datafiles"])
            and all(len(r) == 4 and r[2:] == ["OK", "NO"] for r in headers), "DATAFILE_HEADERS_NOT_CLEAN")
    root = pathlib.Path(p["stagingRoot"])
    for row in rows:
        if row[0] in {"FILE", "PATH"}:
            path = pathlib.Path(row[-1])
            require(path.is_absolute() and inside(path, root) and path.resolve() == path, "RECOVERED_PATH_ESCAPE")
    require(any(r[0] == "PATH" for r in rows), "CONTROLFILE_EVIDENCE_MISSING")
    return {"auxiliaryDbid": dbid, "datafileCount": len(files)}


def perform(request, p, commands, manifest, record):
    root = pathlib.Path(p["stagingRoot"])
    record("BACKUP_VERIFY")
    verify_backup_bytes(p, manifest)
    for part in ("data", "redo", "control", "diagnostics", "audit"):
        (root / part).mkdir(mode=0o700)
    file = root / ("init" + p["stagingDatabaseName"] + ".ora")
    with file.open("x") as output:
        output.write(pfile(p))
    os.chmod(file, 0o600)
    record("AUXILIARY_START")
    code, output = commands.sql(f"startup nomount pfile='{file}';")
    require(code == 0 and not re.search(r"(ORA|SP2)-[0-9]+", output), "AUXILIARY_START_FAILED")
    record("RMAN_DUPLICATE")
    code, output = commands.run([p["oracleHome"] + "/bin/rman", "auxiliary", "/", "nocatalog"], duplicate(request, p), timeout=12_600)
    require(code == 0 and "Finished Duplicate Db" in output and not re.search(r"(RMAN-00569|RMAN-03002|ORA-[0-9]+)", output), "RMAN_RECOVERY_FAILED")
    record("VERIFY_MOUNTED")
    code, output = commands.sql(VERIFY_SQL)
    require(code == 0, "RECOVERY_VERIFY_FAILED")
    evidence = verify_mounted(output, p, manifest)
    record("AUXILIARY_STOP", **evidence)
    code, output = commands.sql("shutdown immediate;")
    require(code == 0 and "ORACLE instance shut down" in output, "AUXILIARY_SHUTDOWN_UNCONFIRMED")
    code, idle = commands.sql("select instance_name from v$instance;")
    require(code != 0 and "ORA-01034" in idle, "AUXILIARY_STILL_RUNNING")
    record("ZFS_SNAPSHOT", **evidence)
    snapshot = p["zfsDataset"] + "@scenara-" + request["runId"]
    commands.zfs("snapshot", snapshot)
    guid = commands.zfs("get", "-Hp", "-o", "value", "guid", snapshot)
    require(guid.isdigit() and int(guid) > 0, "SNAPSHOT_UNCONFIRMED")
    return {**evidence, "snapshot": snapshot, "snapshotGuid": guid}


def run(request, p, state, commands):
    import fcntl
    validate_request(request, p)
    run_id = request["runId"]
    journal = state / (run_id + ".json")
    # One lock/claim per actual dataset, independent of alias/profile ID.
    slot = digest({"dataset": p["zfsDataset"], "root": p["stagingRoot"]})
    lock = state / (slot + ".lock")
    claim = state / (slot + ".claim")
    with os.fdopen(os.open(lock, os.O_RDWR | os.O_CREAT | os.O_NOFOLLOW, 0o600), "a+") as held:
        locked = False
        try:
            fcntl.flock(held, fcntl.LOCK_EX | fcntl.LOCK_NB)
            locked = True
        except BlockingIOError:
            pass
        if request["action"] == "release":
            return release(request, p, commands, journal, claim, slot, state, locked)
        if request["action"] == "status" or journal.exists():
            require(journal.is_file() and not journal.is_symlink(), "JOURNAL_NOT_FOUND")
            result = json.loads(journal.read_text())
            require(result.get("requestDigest") == digest({k: v for k, v in request.items() if k != "action"}), "RUN_PAYLOAD_CHANGED")
            if locked and result["status"] == "RUNNING":
                result.update(status="RECOVERY_REQUIRED", errorCode="WORKER_INTERRUPTED")
                atomic_json(journal, result)
            return public(result)
        require(locked and not claim.exists(), "DATASET_ALREADY_CLAIMED")
        profile_digest, manifest = preflight(request, p, commands)
        if request["action"] == "probe":
            return {"runId": run_id, "status": "READY", "stage": "PREFLIGHT", "profileDigest": profile_digest}
        require(request.get("expectedProfileDigest") == profile_digest, "PREVIEW_STALE")
        fd = os.open(claim, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600)
        with os.fdopen(fd, "w") as output:
            output.write(run_id)
            output.flush()
            os.fsync(output.fileno())
        result = {"runId": run_id, "status": "RUNNING", "stage": "PREFLIGHT", "profileDigest": profile_digest,
                  "requestDigest": digest({k: v for k, v in request.items() if k != "action"}), "history": []}
        def record(stage, **evidence):
            require(stage in STAGES, "INVALID_STAGE")
            result.update(stage=stage, **evidence)
            result["history"].append({"stage": stage, "status": result["status"]})
            atomic_json(journal, result)
        try:
            record("PREFLIGHT")
            evidence = perform(request, p, commands, manifest, record)
            result.update(status="SNAPSHOT_CAPTURED", **evidence)
            record("COMPLETE")
        except Exception as error:
            result.update(status="RECOVERY_REQUIRED", errorCode=error.code if isinstance(error, Blocked) else "WORKER_ERROR")
            atomic_json(journal, result)
        return public(result)


def release(request, p, commands, journal, claim, slot, state, locked):
    """Free a dataset slot after a DBA has cleaned up. Never deletes data or stops an instance itself.

    Allowed only when no worker process holds the dataset lock, the auxiliary SID is idle, the run is
    finished (or never reached this worker) and the staging root is empty again. The claim is renamed,
    not deleted, so the evidence of which run used the dataset is kept."""
    run_id = request["runId"]
    require(locked, "OPERATION_STILL_RUNNING")
    owned = claim.is_file() and not claim.is_symlink() and claim.read_text().strip() == run_id
    if journal.exists():
        require(journal.is_file() and not journal.is_symlink(), "JOURNAL_NOT_FOUND")
        result = json.loads(journal.read_text())
        require(result.get("requestDigest") == digest({k: v for k, v in request.items() if k != "action"}), "RUN_PAYLOAD_CHANGED")
        if result.get("releasedAt"):
            return {"runId": run_id, "status": "RELEASED", "stage": "COMPLETE"}
        if result.get("status") == "RUNNING":
            result.update(status="RECOVERY_REQUIRED", errorCode="WORKER_INTERRUPTED")
        require(result.get("status") in {"SNAPSHOT_CAPTURED", "RECOVERY_REQUIRED"} and not result.get("supersededBy"), "NOT_RELEASABLE")
        require(owned, "CLAIM_NOT_OWNED")
    else:
        # The run never started here (lost before dispatch): it holds no claim, so there is nothing to free.
        require(not owned, "JOURNAL_NOT_FOUND")
        return {"runId": run_id, "status": "RELEASED", "stage": "COMPLETE"}
    root = real_path(p["stagingRoot"])
    require(not list(root.iterdir()), "STAGING_NOT_EMPTY")
    code, idle = commands.sql("select instance_name from v$instance;")
    require(code != 0 and "ORA-01034" in idle and "ORA-01031" not in idle, "AUXILIARY_NOT_IDLE")
    os.replace(claim, state / (slot + ".claim.released-" + run_id))
    fd = os.open(state, os.O_DIRECTORY)
    try:
        os.fsync(fd)
    finally:
        os.close(fd)
    result.update(releasedAt=int(time.time()))
    atomic_json(journal, result)
    return {"runId": run_id, "status": "RELEASED", "stage": "COMPLETE"}


def public(result):
    value = {k: v for k, v in result.items() if k not in {"requestDigest", "history", "image"}}
    if result.get("supersededBy"):
        value["status"] = "SUPERSEDED"
    return value


def main():
    request = {}
    try:
        os.umask(0o077)
        raw = sys.stdin.buffer.read(32_769)
        require(len(raw) <= 32_768, "REQUEST_TOO_LARGE")
        request = json.loads(raw)
        # Validate identifiers before using them to select any file/profile.
        require(re.fullmatch(r"[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}", request.get("runId", "")), "INVALID_RUN_ID")
        require(re.fullmatch(r"[A-Za-z0-9_-]{1,64}", request.get("profileId", "")), "INVALID_PROFILE")
        p, state = load_profile(request)
        if request.get("operation"):
            # -I deliberately disables arbitrary import paths. Load only the sibling root-protected adapter.
            module_path = real_path(str(pathlib.Path(__file__).with_name("lifecycle.py")), directory=False)
            info = module_path.stat()
            require(info.st_uid == 0 and not info.st_mode & 0o022, "LIFECYCLE_CODE_NOT_PROTECTED")
            spec = importlib.util.spec_from_file_location("scenara_native_lifecycle", module_path)
            module = importlib.util.module_from_spec(spec)
            spec.loader.exec_module(module)
            result = module.run(request, p, state, Commands(p, state, request["runId"]), sys.modules[__name__])
        else:
            result = run(request, p, state, Commands(p, state, request["runId"]))
    except Exception as error:
        result = {"runId": request.get("runId"), "status": "BLOCKED" if request.get("action") == "probe" else "RECOVERY_REQUIRED",
                  "stage": "PREFLIGHT", "errorCode": error.code if isinstance(error, Blocked) else "WORKER_CONFIGURATION_ERROR"}
    print(json.dumps(result))


if __name__ == "__main__":
    main()
