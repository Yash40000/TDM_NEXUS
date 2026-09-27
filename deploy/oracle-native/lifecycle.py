"""Experimental, quarantined Oracle 19c lifecycle. No source connection or destructive ZFS cleanup.

Every branch has a server-registered, unused SID/dataset. Refresh/rewind create new branches;
they do not switch application connections. Portable tests are not Oracle qualification.
"""
import contextlib
import json
import os
import pathlib
import re

OPERATIONS = {"OPEN", "BOOKMARK", "PROVISION", "REFRESH", "REWIND", "CAPTURE_IMAGE", "INCREMENTAL_REFRESH"}
BRANCHES = {"PROVISION", "REFRESH", "REWIND", "INCREMENTAL_REFRESH"}
SUCCESS = {"SNAPSHOT_CAPTURED", "OPEN_RESTRICTED", "BOOKMARK_CAPTURED", "IMAGE_CAPTURED"}
NUMBER = r"[1-9][0-9]{0,37}"
UUID = r"[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}"
FILE = r"(/[A-Za-z0-9_][A-Za-z0-9_.-]*){2,}"
LOCAL_LISTENER = "(ADDRESS=(PROTOCOL=TCP)(HOST=127.0.0.1)(PORT=1))"

INVENTORY_SQL = """
select 'DB|'||name||'|'||dbid||'|'||open_mode||'|'||cdb||'|'||resetlogs_change# from v$database;
select 'D|'||con_id||':'||file#||'|'||name from v$datafile;
select 'C|'||name from v$controlfile;
select 'R|'||member from v$logfile;
select 'T|'||con_id||':'||file#||'|'||name from v$tempfile;
select 'H|'||con_id||':'||file#||'|'||nvl(error,'OK')||'|'||fuzzy from v$datafile_header;
select 'SCN|'||checkpoint_change# from v$database;
select 'INSTANCE|'||instance_name||'|'||logins from v$instance;
select 'JOB|'||value from v$parameter where name='job_queue_processes';
select 'LISTENER|'||value from v$parameter where name='local_listener';
"""


def sql(c, text, w, code="ORACLE_COMMAND_FAILED"):
    status, output = c.sql(text)
    w.require(status == 0 and not re.search(r"(ORA|SP2)-[0-9]+", output), code)
    return output


def path(value, w):
    w.require(isinstance(value, str) and re.fullmatch(FILE, value), "UNSAFE_ORACLE_FILE")
    p = pathlib.Path(value)
    w.require(not any(x in (".", "..") for x in p.parts) and p.resolve() == p, "ORACLE_FILE_SYMLINK")
    return p


def inventory(text, p, w, expected_id, expected_name, mode, clean=True, check_headers=True):
    rows = [x.strip().split("|") for x in text.splitlines() if x.strip()]
    db = [r for r in rows if r[0] == "DB"]
    w.require(len(rows) <= 50_010 and len(db) == 1 and len(db[0]) == 6, "INVENTORY_SHAPE")
    _, name, dbid, open_mode, cdb, resetlogs = db[0]
    w.require(name == expected_name and dbid == expected_id and open_mode == mode
              and cdb == ("YES" if p["scope"] == "WHOLE_CDB_ALL_PDBS" else "NO")
              and re.fullmatch(NUMBER, resetlogs), "DATABASE_IDENTITY_CHANGED")
    root = path(p["stagingRoot"], w)
    files = [r for r in rows if r[0] in {"D", "T", "C", "R"}]
    for r in files:
        w.require(len(r) == (3 if r[0] in {"D", "T"} else 2), "INVENTORY_SHAPE")
        f = path(r[-1], w)
        w.require(w.inside(f, root), "FILE_OUTSIDE_DATASET")
    data = [r for r in files if r[0] == "D"]
    headers = [r for r in rows if r[0] == "H"]
    w.require(0 < len(data) <= 10_000 and len({r[1] for r in data}) == len(data)
              and all(re.fullmatch(r"[0-9]+:[1-9][0-9]*", r[1]) for r in data), "DATAFILE_COVERAGE")
    if check_headers:
        w.require(len(headers) == len(data) and {r[1] for r in headers} == {r[1] for r in data}
                  and all(len(r) == 4 and r[2] == "OK" and (not clean or r[3] == "NO") for r in headers), "UNCLEAN_DATAFILE_HEADERS")
    controls = [r[-1] for r in files if r[0] == "C"]
    w.require(controls == [str(root / "control" / "control01.ctl")] and any(r[0] == "R" for r in files), "CONTROL_REDO_LAYOUT")
    w.require(len({r[-1] for r in files}) == len(files), "DUPLICATE_FILE_PATH")
    scns = [r[1] for r in rows if r[0] == "SCN" and len(r) == 2]
    w.require(len(scns) == 1 and re.fullmatch(NUMBER, scns[0]), "CHECKPOINT_MISSING")
    instance = [r for r in rows if r[0] == "INSTANCE"]
    w.require(len(instance) == 1 and len(instance[0]) == 3
              and instance[0][1].upper() == p["stagingDatabaseName"], "INSTANCE_IDENTITY_CHANGED")
    if mode == "READ WRITE":
        w.require(instance[0][2] == "RESTRICTED" and ["JOB", "0"] in rows
                  and ["LISTENER", LOCAL_LISTENER] in rows, "QUARANTINE_SETTINGS_CHANGED")
    return {"dbid": dbid, "databaseName": name, "resetlogsScn": resetlogs, "checkpointScn": scns[0],
            "root": str(root), "files": files, "scope": p["scope"], "sourceDbid": p["sourceDbid"],
            "sourceResetlogsScn": p["sourceResetlogsScn"], "oracleVersion": p["oracleVersion"]}


def idle(c, w):
    code, text = c.sql("select instance_name from v$instance;")
    w.require(code != 0 and "ORA-01034" in text and "ORA-01031" not in text, "INSTANCE_NOT_IDLE")


def dataset(c, p, w, mounted=True):
    d = p["zfsDataset"]
    w.require(c.zfs("list", "-H", "-o", "name,mountpoint", "-r", d) == d + "\t" + p["stagingRoot"], "DATASET_LAYOUT_CHANGED")
    props = dict(r.split("\t", 1) for r in c.zfs("get", "-Hp", "-o", "property,value", "guid,mounted,readonly", d).splitlines())
    w.require(props.get("guid") == str(p["datasetGuid"]) and props.get("mounted") == ("yes" if mounted else "no"), "DATASET_IDENTITY_CHANGED")
    if mounted:
        code, result = c.run(["/usr/bin/findmnt", "-n", "-T", p["stagingRoot"], "-o", "SOURCE,FSTYPE,TARGET"])
        w.require(code == 0 and result.split() == [d, "zfs", p["stagingRoot"]], "MOUNT_IDENTITY_CHANGED")
    return props


def pfile(p, dbname, w):
    w.require(re.fullmatch(r"[A-Z][A-Z0-9]{0,7}", dbname), "UNSAFE_DATABASE_NAME")
    # A blank LOCAL_LISTENER uses Oracle's default local listener: do NOT use blank for opened clones.
    return w.pfile(p).replace("db_name='" + p["stagingDatabaseName"] + "'", "db_name='" + dbname + "'") \
        .replace("local_listener=''", "local_listener='" + LOCAL_LISTENER + "'")


def init_file(p, name, state, run_id, w):
    target = state / (run_id + "." + name + ".ora")
    fd = os.open(target, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600)
    with os.fdopen(fd, "w") as out:
        out.write(pfile(p, name, w)); out.flush(); os.fsync(out.fileno())
    return str(target)


def start_mount(c, p, name, state, run_id, w):
    init = init_file(p, name, state, run_id, w)
    sql(c, f"startup mount pfile='{init}';", w, "MOUNT_FAILED")
    return init


def close(c, w):
    output = sql(c, "shutdown immediate;", w, "CLOSE_FAILED")
    w.require("ORACLE instance shut down" in output, "CLOSE_UNCONFIRMED")
    idle(c, w)


def snapshot(c, p, request, image, w):
    name = p["zfsDataset"] + "@scenara-" + request["runId"]
    c.zfs("snapshot", name)
    guid = c.zfs("get", "-Hp", "-o", "value", "guid", name)
    w.require(re.fullmatch(NUMBER, guid), "SNAPSHOT_UNCONFIRMED")
    c.zfs("hold", "scenara:" + request["runId"], name)
    # A source image is closed, immutable and unavailable through the original file paths.
    # That also prevents OMF RENAME from deleting a parent file during child remapping.
    c.zfs("set", "readonly=on", p["zfsDataset"])
    c.zfs("unmount", p["zfsDataset"])
    q = dataset(c, p, w, mounted=False)
    w.require(q["readonly"] == "on", "IMAGE_NOT_SEALED")
    return {"snapshot": name, "snapshotGuid": guid, "datasetGuid": p["datasetGuid"],
            "auxiliaryDbid": image["dbid"], "datafileCount": sum(r[0] == "D" for r in image["files"]), "image": image}


def load_parent(request, state, config, w):
    parent_id = request.get("parentRunId")
    w.require(isinstance(parent_id, str) and re.fullmatch(UUID, parent_id), "PARENT_REQUIRED")
    file = w.real_path(str(state / (parent_id + ".json")), directory=False)
    w.require(file.stat().st_size <= 8_000_000, "PARENT_JOURNAL_LIMIT")
    parent = json.loads(file.read_text())
    w.require(parent.get("status") in SUCCESS and (not parent.get("supersededBy")
              or parent.get("supersededBy") == request["runId"]), "PARENT_NOT_CURRENT")
    parent_profile = config["profiles"].get(request.get("parentProfileId"))
    w.require(parent_profile and parent_profile.get("enabled") is True, "PARENT_PROFILE_DISABLED")
    # Old capture journals do not carry profileId: bind using their immutable digest/profile evidence.
    if parent.get("profileId"):
        w.require(parent["profileId"] == request["parentProfileId"], "PARENT_PROFILE_MISMATCH")
    else:
        w.require(parent.get("snapshot") == parent_profile["zfsDataset"] + "@scenara-" + parent_id, "PARENT_PROFILE_MISMATCH")
    w.require(parent.get("auxiliaryDbid") == request.get("parentDbid"), "PARENT_DATABASE_CHANGED")
    if parent.get("snapshot"):
        w.require(parent["snapshot"] == request.get("parentSnapshot") and parent.get("snapshotGuid") == request.get("parentSnapshotGuid"), "PARENT_SNAPSHOT_CHANGED")
    # Newly created branch GUIDs are journaled; configuration cannot supply/guess them in advance.
    p = dict(parent_profile)
    if parent.get("datasetGuid"):
        p["datasetGuid"] = parent["datasetGuid"]
    return parent, p


def backups(p, scn, w):
    root = w.real_path(p["backupDirectory"])
    w.require(os.statvfs(root).f_flag & os.ST_RDONLY, "BACKUPS_NOT_READONLY")
    file = w.real_path(str(root / "scenara-backup-manifest.json"), directory=False)
    w.require(file.stat().st_size <= 2_000_000, "MANIFEST_TOO_LARGE")
    m = json.loads(file.read_text())
    w.require(all(m.get(k) == p.get(k) for k in ("sourceDbid", "sourceResetlogsScn", "sourceDatabaseName", "scope", "oracleVersion")), "BACKUP_IDENTITY_MISMATCH")
    w.require(int(m["minUntilScnExclusive"]) <= int(scn) <= int(m["maxUntilScnExclusive"]), "BACKUP_RANGE")
    pieces = m.get("pieces", [])
    w.require(0 < len(pieces) <= 10_000, "BACKUP_INVENTORY")
    names, stats = set(), []
    for item in pieces:
        name = item.get("name", "")
        w.require(re.fullmatch(r"[A-Za-z0-9_][A-Za-z0-9_.-]{0,200}", name) and name not in names
                  and re.fullmatch(r"[a-f0-9]{64}", item.get("sha256", "")), "UNSAFE_BACKUP_PIECE")
        names.add(name)
        f = w.real_path(str(root / name), directory=False); info = f.stat()
        w.require(info.st_size == item["bytes"] and info.st_size > 0, "BACKUP_SIZE_CHANGED")
        stats.append([name, info.st_size, info.st_mtime_ns, info.st_ino])
    w.require({x.name for x in root.iterdir()} == names | {file.name}, "UNLISTED_BACKUP_FILES")
    return m, stats


def validate(request, p, parent, pp, w):
    w.validate_request(request, p)
    op = request.get("operation")
    w.require(op in OPERATIONS and p.get("lifecycleEnabled") is True
              and p.get("networkQuarantineAcknowledged") is True, "LIFECYCLE_DISABLED")
    if op == "CAPTURE_IMAGE":
        w.require(p.get("allowSourceIdentityRecovery") is True, "SOURCE_IMAGE_DISABLED")
        return
    w.require(pp is not None and all(p.get(k) == pp.get(k) for k in ("sourceDbid", "sourceResetlogsScn", "scope", "oracleVersion", "oracleHome", "stagingHost")), "IMAGE_COMPATIBILITY")
    if op in BRANCHES:
        w.require(parent.get("status") in {"BOOKMARK_CAPTURED", "IMAGE_CAPTURED"} and parent.get("image"), "SEALED_IMAGE_REQUIRED")
        w.require(p["stagingDatabaseName"] != pp["stagingDatabaseName"] and p["zfsDataset"] != pp["zfsDataset"], "NEW_BRANCH_REQUIRED")
        a, b = pathlib.PurePosixPath(p["stagingRoot"]), pathlib.PurePosixPath(pp["stagingRoot"])
        w.require(a != b and not a.is_relative_to(b) and not b.is_relative_to(a), "BRANCH_PATH_OVERLAP")
        if op == "INCREMENTAL_REFRESH":
            image = parent["image"]
            w.require(p.get("allowSourceIdentityRecovery") is True and image["dbid"] == p["sourceDbid"]
                      and image["resetlogsScn"] == p["sourceResetlogsScn"] and image.get("kind") == "RECOVERY_IMAGE", "INCREMENTAL_SOURCE_IDENTITY_REQUIRED")
            w.require(int(request["parameters"]["untilScnExclusive"]) > int(image["checkpointScn"]) + 1, "NON_ADVANCING_SCN")
        else:
            w.require(parent["image"].get("kind") in {"CLEAN_DATABASE", "RECOVERY_IMAGE"}, "DATABASE_IMAGE_REQUIRED")
    else:
        w.require(request["profileId"] == request["parentProfileId"], "SAME_PROFILE_REQUIRED")
        allowed = {"SNAPSHOT_CAPTURED"} if op == "OPEN" else {"OPEN_RESTRICTED"}
        w.require(parent["status"] in allowed, "INVALID_LIFECYCLE_TRANSITION")


def preflight(request, p, parent, pp, c, w):
    validate(request, p, parent, pp, w)
    root = w.real_path(p["stagingRoot"])
    home = w.real_path(p["oracleHome"])
    for binary in ("sqlplus", "rman", "nid"):
        w.require(os.access(w.real_path(str(home / "bin" / binary), directory=False), os.X_OK), "ORACLE_BINARY_MISSING")
    code, banner = c.run([str(home / "bin/sqlplus"), "-V"])
    w.require(code == 0 and re.search(r"Release 19\.", banner) and p["oracleVersion"] in banner, "ORACLE_PATCH_MISMATCH")
    op = request["operation"]
    m = None
    if op in BRANCHES:
        idle(c, w)
        w.require(not list(root.iterdir()), "BRANCH_PATH_NOT_EMPTY")
        # Listing the pool must succeed; a permission/transport error must not be mistaken for absence.
        pool = p["zfsDataset"].split("/")[0]
        names = c.zfs("list", "-H", "-o", "name", "-r", pool).splitlines()
        w.require(p["zfsDataset"] not in names and p["zfsDataset"].rsplit("/", 1)[0] in names, "BRANCH_DATASET_NOT_NEW")
        parent_dataset = p["zfsDataset"].rsplit("/", 1)[0]
        parent_mount = c.zfs("get", "-H", "-o", "value", "mountpoint", parent_dataset)
        code, mount = c.run(["/usr/bin/findmnt", "-n", "-T", str(root), "-o", "SOURCE,FSTYPE,TARGET"])
        w.require(code == 0 and mount.split() == [parent_dataset, "zfs", parent_mount]
                  and str(root.parent) == parent_mount, "CLONE_PARENT_MOUNT_REQUIRED")
        w.require(int(c.zfs("get", "-Hp", "-o", "value", "available", p["zfsDataset"].rsplit("/", 1)[0])) >= int(p["minimumFreeBytes"]) > 0, "INSUFFICIENT_SPACE")
        props = dataset(c, pp, w, mounted=False)
        w.require(props["readonly"] == "on", "PARENT_NOT_SEALED")
        w.require(c.zfs("get", "-Hp", "-o", "value", "guid", parent["snapshot"]) == parent["snapshotGuid"], "SNAPSHOT_CHANGED")
        for row in parent["image"]["files"]:
            w.require(not path(row[-1], w).exists(), "PARENT_FILES_VISIBLE")
        if op == "INCREMENTAL_REFRESH":
            m, stats = backups(p, request["parameters"]["untilScnExclusive"], w)
            w.require(set(m["datafiles"]) == {r[1] for r in parent["image"]["files"] if r[0] == "D"}, "DATAFILE_TOPOLOGY_CHANGED")
        else:
            stats = []
    else:
        stats = []
        if parent and parent.get("datasetGuid"):
            p["datasetGuid"] = parent["datasetGuid"]
        props = dataset(c, p, w)
        w.require(props["readonly"] == "off", "DATASET_READONLY")
        if op == "OPEN":
            idle(c, w)
            w.require(c.zfs("get", "-Hp", "-o", "value", "guid", parent["snapshot"]) == parent["snapshotGuid"], "SNAPSHOT_CHANGED")
        elif op == "BOOKMARK":
            inventory(sql(c, INVENTORY_SQL, w), p, w, parent["auxiliaryDbid"], p["stagingDatabaseName"], "READ WRITE", clean=False)
        else:
            # DBA-prepared, closed source-identity recovery image, NOT a live source connection.
            image = inventory(sql(c, INVENTORY_SQL, w), p, w, p["sourceDbid"], p["sourceDatabaseName"], "MOUNTED")
            w.require(image["resetlogsScn"] == p["sourceResetlogsScn"], "SOURCE_INCARNATION_CHANGED")
            w.require(int(image["checkpointScn"]) == int(request["parameters"]["untilScnExclusive"]) - 1, "SEED_CHECKPOINT_MISMATCH")
    binding = {"profile": p, "parentProfile": pp, "parent": parent, "backups": m, "backupFiles": stats}
    return w.digest(binding), m


def remap(image, p, w):
    root = path(image["root"], w); target = path(p["stagingRoot"], w)
    rman, redo, catalog = [], [], []
    files = []
    for row in image["files"]:
        old = path(row[-1], w)
        w.require(w.inside(old, root) and not old.exists(), "PARENT_FILES_VISIBLE")
        new = target / old.relative_to(root)
        w.require(new.resolve() == new and new.is_file(), "CLONE_FILE_MISSING_OR_LINKED")
        files.append([*row[:-1], str(new)])
        if row[0] in {"D", "T"}:
            w.require(re.fullmatch(r"[0-9]+:[1-9][0-9]*", row[1]), "INVALID_FILE_NUMBER")
            kind = "DATAFILE" if row[0] == "D" else "TEMPFILE"
            if kind == "DATAFILE": catalog.append(f"CATALOG DATAFILECOPY '{new}';")
            rman.append(f"SET NEWNAME FOR {kind} {int(row[1].split(':')[1])} TO '{new}';")
        elif row[0] == "R":
            redo.append(f"ALTER DATABASE RENAME FILE '{old}' TO '{new}';")
    # File numbers are not assumed globally unique across PDBs for tempfiles. Until qualified,
    # reject ambiguous inventory rather than switching a file in the wrong container.
    for kind in ("D", "T"):
        numbers = [r[1].split(":")[1] for r in image["files"] if r[0] == kind]
        w.require(len(numbers) == len(set(numbers)), "AMBIGUOUS_CONTAINER_FILE_NUMBERS")
    if any(r[0] == "D" for r in files): rman.append("SWITCH DATAFILE ALL;")
    if any(r[0] == "T" for r in files): rman.append("SWITCH TEMPFILE ALL;")
    return "\n".join(catalog) + "\nRUN {\n" + "\n".join(rman) + "\n}\nEXIT;\n", "\n".join(redo), files


def rman(c, p, script, w):
    # TARGET here is exclusively the local quarantined worker SID; there is no remote connection string.
    code, text = c.run([p["oracleHome"] + "/bin/rman", "target", "/", "nocatalog"], script, timeout=12_600)
    w.require(code == 0 and not re.search(r"(RMAN-00569|RMAN-03002|ORA-[0-9]+)", text), "RMAN_LIFECYCLE_FAILED")
    return text


def opened(c, p, dbid, name, w, resetlogs):
    sql(c, "ALTER SYSTEM ENABLE RESTRICTED SESSION;\nALTER DATABASE OPEN" + (" RESETLOGS" if resetlogs else "") + ";", w, "OPEN_FAILED")
    # CDB root only: PDB services stay closed until a separately qualified application-release policy exists.
    return inventory(sql(c, INVENTORY_SQL, w), p, w, dbid, name, "READ WRITE", clean=False)


def perform(request, p, parent, pp, state, c, w, manifest, record):
    op = request["operation"]
    if op == "OPEN":
        record("MOUNT")
        start_mount(c, p, p["stagingDatabaseName"], state, request["runId"], w)
        image = inventory(sql(c, INVENTORY_SQL, w), p, w, parent["auxiliaryDbid"], p["stagingDatabaseName"], "MOUNTED")
        w.require(image["resetlogsScn"] == p["sourceResetlogsScn"], "SOURCE_INCARNATION_CHANGED")
        record("OPEN_RESTRICTED")
        image = opened(c, p, image["dbid"], image["databaseName"], w, True)
        return {"status": "OPEN_RESTRICTED", "auxiliaryDbid": image["dbid"], "datasetGuid": p["datasetGuid"], "image": image}
    if op in {"BOOKMARK", "CAPTURE_IMAGE"}:
        record("VERIFY_DATABASE")
        if op == "BOOKMARK":
            inventory(sql(c, INVENTORY_SQL, w), p, w, parent["auxiliaryDbid"], p["stagingDatabaseName"], "READ WRITE", clean=False)
            record("CLOSE_DATABASE"); close(c, w)
            record("MOUNT")
            start_mount(c, p, p["stagingDatabaseName"], state, request["runId"], w)
            image = inventory(sql(c, INVENTORY_SQL, w), p, w, parent["auxiliaryDbid"], p["stagingDatabaseName"], "MOUNTED")
            image["kind"] = "CLEAN_DATABASE"
        else:
            image = inventory(sql(c, INVENTORY_SQL, w), p, w, p["sourceDbid"], p["sourceDatabaseName"], "MOUNTED")
            w.require(image["resetlogsScn"] == p["sourceResetlogsScn"], "SOURCE_INCARNATION_CHANGED")
            image["kind"] = "RECOVERY_IMAGE"
        record("CLOSE_DATABASE"); close(c, w)
        record("SEAL_SNAPSHOT")
        return {"status": "BOOKMARK_CAPTURED" if op == "BOOKMARK" else "IMAGE_CAPTURED", **snapshot(c, p, request, image, w)}
    image = parent["image"]
    if op == "INCREMENTAL_REFRESH":
        record("BACKUP_VERIFY"); w.verify_backup_bytes(p, manifest)
    record("CLONE_DATASET")
    c.zfs("hold", "scenara:" + request["runId"], parent["snapshot"])
    w.require(c.zfs("get", "-Hp", "-o", "value", "guid", parent["snapshot"]) == parent["snapshotGuid"], "SNAPSHOT_CHANGED")
    c.zfs("clone", "-o", "mountpoint=" + p["stagingRoot"], "-o", "readonly=off", parent["snapshot"], p["zfsDataset"])
    p["datasetGuid"] = c.zfs("get", "-Hp", "-o", "value", "guid", p["zfsDataset"])
    w.require(re.fullmatch(NUMBER, p["datasetGuid"]), "CLONE_GUID_MISSING")
    w.require(c.zfs("get", "-H", "-o", "value", "origin", p["zfsDataset"]) == parent["snapshot"], "WRONG_CLONE_ORIGIN")
    dataset(c, p, w)
    record("MOUNT", datasetGuid=p["datasetGuid"])
    old_init = start_mount(c, p, image["databaseName"], state, request["runId"], w)
    # Validate controlfile identity and old file map BEFORE any remapping SQL can run.
    current = sql(c, INVENTORY_SQL, w)
    old = dict(p, stagingRoot=image["root"])
    # The mounted controlfile moved with the clone; other paths still point to the unmounted parent.
    current_for_check = current.replace("C|" + p["stagingRoot"] + "/control/control01.ctl", "C|" + image["root"] + "/control/control01.ctl")
    # Headers cannot be read until SWITCH. Check controlfile identity/map now; actual header
    # checks are mandatory immediately after remapping, before recovery, NID or opening.
    before = inventory(current_for_check, old, w, image["dbid"], image["databaseName"], "MOUNTED", check_headers=False)
    w.require(sorted(before["files"]) == sorted(image["files"]) and before["resetlogsScn"] == image["resetlogsScn"], "CLONE_CONTROLFILE_CHANGED")
    record("REMAP_FILES")
    script, redo, expected_files = remap(image, p, w)
    rman(c, p, script, w)
    if redo: sql(c, redo, w, "REDO_REMAP_FAILED")
    mounted = inventory(sql(c, INVENTORY_SQL, w), p, w, image["dbid"], image["databaseName"], "MOUNTED")
    w.require(sorted(mounted["files"]) == sorted(expected_files), "CLONE_FILE_MAP_MISMATCH")
    if op == "INCREMENTAL_REFRESH":
        record("INCREMENTAL_RECOVERY")
        scn = request["parameters"]["untilScnExclusive"]
        text = rman(c, p, f"CATALOG START WITH '{p['backupDirectory']}/' NOPROMPT;\nRUN {{ SET UNTIL SCN {scn}; RECOVER DATABASE; }}\nEXIT;\n", w)
        w.require("media recovery complete" in text.lower(), "RECOVERY_COMPLETION_MISSING")
        recovered = inventory(sql(c, INVENTORY_SQL, w), p, w, p["sourceDbid"], p["sourceDatabaseName"], "MOUNTED")
        w.require(recovered["resetlogsScn"] == p["sourceResetlogsScn"] and sorted(recovered["files"]) == sorted(expected_files)
                  and int(scn) - 1 <= int(recovered["checkpointScn"]) <= int(scn), "RECOVERY_BOUNDARY_UNCONFIRMED")
        recovered["kind"] = "RECOVERY_IMAGE"
        record("CLOSE_DATABASE"); close(c, w)
        record("SEAL_SNAPSHOT")
        return {"status": "IMAGE_CAPTURED", "recoveryScnExclusive": scn, **snapshot(c, p, request, recovered, w)}
    if image.get("kind") == "RECOVERY_IMAGE":
        # Finish incomplete recovery on this writable branch ONLY, then cleanly close/mount it
        # before NID. The immutable source-DBID image remains available for future incrementals.
        record("OPEN_RECOVERED_BRANCH")
        opened(c, p, image["dbid"], image["databaseName"], w, True)
        close(c, w)
        sql(c, f"startup mount pfile='{old_init}';", w, "MOUNT_FAILED")
        inventory(sql(c, INVENTORY_SQL, w), p, w, image["dbid"], image["databaseName"], "MOUNTED")
    # NID is only reached for a clean, previously opened/closed database.
    record("CHANGE_DATABASE_ID")
    args = [p["oracleHome"] + "/bin/nid", "TARGET=/", "DBNAME=" + p["stagingDatabaseName"],
            "LOGFILE=" + str(state / (request["runId"] + ".nid.log"))]
    if p["scope"] == "WHOLE_CDB_ALL_PDBS": args.append("PDB=ALL")
    code, text = c.run(args, timeout=3600)
    log = state / (request["runId"] + ".nid.log")
    w.require(code == 0 and log.is_file() and not log.is_symlink() and log.stat().st_size <= 8_000_000, "NID_FAILED")
    content = log.read_text(errors="replace")
    w.require("DBNEWID - Completed successfully" in content and not re.search(r"NID-[0-9]+", content), "NID_UNCONFIRMED")
    idle(c, w)
    record("MOUNT_NEW_IDENTITY")
    start_mount(c, p, p["stagingDatabaseName"], state, request["runId"], w)
    text = sql(c, INVENTORY_SQL, w)
    identities = re.findall(r"(?m)^\s*DB\|[^|]+\|([0-9]+)\|", text)
    w.require(len(identities) == 1 and identities[0] not in {image["dbid"], p["sourceDbid"]}, "DATABASE_ID_NOT_CHANGED")
    mounted = inventory(text, p, w, identities[0], p["stagingDatabaseName"], "MOUNTED")
    record("OPEN_RESTRICTED", auxiliaryDbid=mounted["dbid"])
    result = opened(c, p, mounted["dbid"], p["stagingDatabaseName"], w, True)
    return {"status": "OPEN_RESTRICTED", "datasetGuid": p["datasetGuid"], "auxiliaryDbid": result["dbid"],
            "originSnapshot": parent["snapshot"], "image": result}


def run(request, profile, state, c, w):
    import fcntl
    p = dict(profile)
    w.validate_request(request, p)
    w.require(request.get("operation") in OPERATIONS, "UNSUPPORTED_OPERATION")
    config = json.loads(w.CONFIG.read_text())  # load_profile already checked root ownership/machine ID.
    parent, pp = (None, None) if request["operation"] == "CAPTURE_IMAGE" else load_parent(request, state, config, w)
    # Bind requests to the target + parent dataset AND SID, not just a profile alias.
    slots = {w.digest({"dataset": q["zfsDataset"], "root": q["stagingRoot"]}) for q in (p, pp) if q}
    slots |= {w.digest({"sid": q["stagingDatabaseName"]}) for q in (p, pp) if q}
    journal = state / (request["runId"] + ".json")
    binding = w.digest({k: v for k, v in request.items() if k != "action"})
    with contextlib.ExitStack() as stack:
        locked = True
        for slot in sorted(slots):
            handle = stack.enter_context(os.fdopen(os.open(state / (slot + ".lock"), os.O_RDWR | os.O_CREAT | os.O_NOFOLLOW, 0o600), "a+"))
            try: fcntl.flock(handle, fcntl.LOCK_EX | fcntl.LOCK_NB)
            except BlockingIOError: locked = False
        if journal.exists() or request["action"] == "status":
            w.require(journal.is_file() and not journal.is_symlink(), "JOURNAL_NOT_FOUND")
            result = json.loads(journal.read_text())
            w.require(result.get("requestDigest") == binding, "RUN_PAYLOAD_CHANGED")
            if locked and result["status"] == "RUNNING":
                result.update(status="RECOVERY_REQUIRED", errorCode="WORKER_INTERRUPTED")
                w.atomic_json(journal, result)
            return w.public(result)
        w.require(locked, "LIFECYCLE_BUSY")
        # Re-read parent under the locks: no stale preview after a simultaneous bookmark/open.
        if parent is not None: parent, pp = load_parent(request, state, config, w)
        fences = [state / (slot + ".lifecycle-fence") for slot in slots]
        w.require(not any(x.exists() for x in fences), "LIFECYCLE_RECONCILIATION_REQUIRED")
        if request["operation"] == "CAPTURE_IMAGE":
            slot = w.digest({"dataset": p["zfsDataset"], "root": p["stagingRoot"]})
            w.require(not (state / (slot + ".claim")).exists(), "SEED_DATASET_ALREADY_CLAIMED")
        fingerprint, manifest = preflight(request, p, parent, pp, c, w)
        if request["action"] == "probe":
            return {"runId": request["runId"], "status": "READY", "stage": "PREFLIGHT", "profileDigest": fingerprint}
        w.require(fingerprint == request.get("expectedProfileDigest"), "PREVIEW_STALE")
        for fence in fences:
            fd = os.open(fence, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600)
            with os.fdopen(fd, "w") as out:
                out.write(request["runId"]); out.flush(); os.fsync(out.fileno())
        result = {"runId": request["runId"], "profileId": request["profileId"], "operation": request["operation"],
                  "status": "RUNNING", "stage": "PREFLIGHT", "requestDigest": binding, "history": []}
        def record(stage, **evidence):
            result.update(stage=stage, **evidence)
            result["history"].append({"stage": stage, "status": result["status"]})
            w.atomic_json(journal, result)
        try:
            record("PREFLIGHT")
            result.update(perform(request, p, parent, pp, state, c, w, manifest, record))
            # Consuming the live state invalidates its former OPEN/CAPTURE journal. Immutable
            # source snapshots remain reusable for new branches, provided their dataset is sealed.
            if parent is not None and request["operation"] in {"OPEN", "BOOKMARK"}:
                parent["supersededBy"] = request["runId"]
                w.atomic_json(state / (request["parentRunId"] + ".json"), parent)
            record("COMPLETE")
            for fence in fences:
                w.require(fence.read_text() == request["runId"], "FENCE_OWNERSHIP_CHANGED")
                fence.unlink()  # Only our exact tiny lock record; never Oracle files/datasets.
        except Exception as error:
            result.update(status="RECOVERY_REQUIRED", errorCode=error.code if isinstance(error, w.Blocked) else "LIFECYCLE_ERROR")
            w.atomic_json(journal, result)
        return w.public(result)
