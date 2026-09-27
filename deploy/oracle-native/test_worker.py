"""Portable contract tests. Oracle processes, mounts and POSIX flock are simulated here.
Run real Linux/RMAN/ZFS acceptance separately; these tests cannot qualify Oracle recovery.
"""
import copy
import importlib.util
import json
import pathlib
import posixpath
import sys
import tempfile
import types
import unittest
from unittest.mock import patch, Mock

spec = importlib.util.spec_from_file_location("native_worker", pathlib.Path(__file__).with_name("worker.py"))
w = importlib.util.module_from_spec(spec)
spec.loader.exec_module(w)
RUN = "12345678-1234-1234-1234-123456789abc"


def profile():
    return {"stagingHost": "stage.example.test", "sourceDatabaseName": "PROD", "stagingDatabaseName": "STAGE1",
            "sourceDbid": "123", "sourceResetlogsScn": "100", "scope": "WHOLE_CDB_ALL_PDBS",
            "stagingRoot": "/stage/native", "backupDirectory": "/backup/native", "oracleHome": "/oracle/home",
            "zfsDataset": "tank/scenara/stage", "memoryTargetMb": 768}


def request():
    p = profile()
    return {"runId": RUN, "profileId": "lab", "action": "execute", "expectedProfileDigest": "a" * 64,
            "sourceDatabaseName": "PROD", "parameters": {**{k: p[k] for k in w.PARAMETERS},
            "sourceDbid": "123", "sourceResetlogsScn": "100", "scope": "WHOLE_CDB_ALL_PDBS", "untilScnExclusive": "9007199254740993"}}


class PosixPathForEvidence(pathlib.PurePosixPath):
    def resolve(self):
        return PosixPathForEvidence(posixpath.normpath(str(self)))


class WorkerTests(unittest.TestCase):
    def test_request_and_high_precision_scn(self):
        w.validate_request(request(), profile())
        self.assertIn("9007199254740993", w.duplicate(request(), profile()))

    def test_generated_commands_never_target_or_open_or_overwrite_source(self):
        commands = w.duplicate(request(), profile())
        self.assertIn("NOOPEN;", commands)
        for forbidden in ("NOFILENAMECHECK", "OPEN RESETLOGS", "FROM ACTIVE", "CONNECT TARGET", "CATALOG"):
            self.assertNotIn(forbidden, commands)
        self.assertIn("job_queue_processes=0", w.pfile(profile()))
        self.assertIn("remote_listener=''", w.pfile(profile()))

    def test_injection_or_profile_mismatch_refused(self):
        cases = [("runId", "../../x"), ("profileId", "x;id"), ("action", "destroy"), ("sourceDatabaseName", "OTHER")]
        for key, value in cases:
            with self.subTest(key=key):
                r = request(); r[key] = value
                with self.assertRaises(w.Blocked): w.validate_request(r, profile())
        for key in w.PARAMETERS + ("sourceDbid", "sourceResetlogsScn", "scope", "untilScnExclusive"):
            with self.subTest(key=key):
                r = request(); r["parameters"][key] = "x'; shutdown;"
                with self.assertRaises(w.Blocked): w.validate_request(r, profile())

    def test_source_and_auxiliary_name_must_differ(self):
        p = profile(); p["stagingDatabaseName"] = "PROD"
        r = request(); r["parameters"]["stagingDatabaseName"] = "PROD"
        with self.assertRaises(w.Blocked): w.validate_request(r, p)

    def evidence(self):
        return "DB|STAGE1|456|MOUNTED|YES|100\nFILE|1:1|/stage/native/data/system.dbf\nPATH|/stage/native/control/control01.ctl\nHEADER|1:1|OK|NO\n"

    def test_mounted_identity_coverage_clean_headers_and_paths(self):
        with patch.object(w.pathlib, "Path", PosixPathForEvidence):
            result = w.verify_mounted(self.evidence(), profile(), {"datafiles": ["1:1"]})
            self.assertEqual({"auxiliaryDbid": "456", "datafileCount": 1}, result)
            cases = [self.evidence().replace("456", "123"), self.evidence().replace("MOUNTED", "READ WRITE"),
                     self.evidence().replace("STAGE1", "PROD"), self.evidence().replace("|OK|NO", "|OK|YES"), self.evidence().replace("|YES|100", "|YES|200"),
                     self.evidence().replace("/stage/native/data", "/source/data"), self.evidence().replace("/stage/native/data", "/stage/native/../other")]
            for text in cases:
                with self.subTest(text=text):
                    with self.assertRaises(w.Blocked): w.verify_mounted(text, profile(), {"datafiles": ["1:1"]})
            with self.assertRaises(w.Blocked): w.verify_mounted(self.evidence(), profile(), {"datafiles": ["1:1", "3:7"]})

    def test_backup_corruption_refused(self):
        import hashlib
        with tempfile.TemporaryDirectory() as temp:
            piece = pathlib.Path(temp) / "piece.bkp"; piece.write_bytes(b"fictional backup")
            p = profile(); p["backupDirectory"] = temp
            manifest = {"pieces": [{"name": "piece.bkp", "sha256": hashlib.sha256(piece.read_bytes()).hexdigest()}]}
            w.verify_backup_bytes(p, manifest)
            piece.write_bytes(b"corrupted")
            with self.assertRaises(w.Blocked): w.verify_backup_bytes(p, manifest)

    def test_preflight_empty_mount_readonly_inventory_and_idle_instance(self):
        import hashlib
        with tempfile.TemporaryDirectory() as temp:
            root = pathlib.Path(temp) / 'stage'; root.mkdir()
            backups = pathlib.Path(temp) / 'backups'; backups.mkdir()
            home = pathlib.Path(temp) / 'oracle'; (home / 'bin').mkdir(parents=True)
            for name in ('sqlplus', 'rman'): (home / 'bin' / name).touch()
            piece = backups / 'piece.bkp'; piece.write_bytes(b'backup')
            p = profile(); p.update(stagingRoot=str(root), backupDirectory=str(backups), oracleHome=str(home),
                                    oracleVersion='19.24.0.0.0', datasetGuid='888', minimumFreeBytes=100)
            r = request(); r['parameters'].update({k: p[k] for k in w.PARAMETERS})
            manifest = {k: p[k] for k in ('sourceDbid', 'sourceResetlogsScn', 'sourceDatabaseName', 'scope', 'oracleVersion')}
            manifest.update(minUntilScnExclusive='101', maxUntilScnExclusive='9007199254740999', datafiles=['1:1'],
                            pieces=[{'name': 'piece.bkp', 'bytes': 6, 'sha256': hashlib.sha256(b'backup').hexdigest()}])
            (backups / 'scenara-backup-manifest.json').write_text(json.dumps(manifest))
            commands = Mock()
            commands.run.side_effect = lambda args: (0, 'SQL*Plus Release 19.0 Version 19.24.0.0.0') if '-V' in args else (0, f"{p['zfsDataset']} zfs {root}")
            commands.sql.return_value = (1, 'ORA-01034: ORACLE not available')
            commands.zfs.side_effect = lambda action, *args: f"{p['zfsDataset']}\t{root}" if action == 'list' else 'guid\t888\nmounted\tyes\nreadonly\toff\navailable\t10000'
            def fs(path): return types.SimpleNamespace(f_flag=1 if path == backups else 0)
            with patch.object(w, 'real_path', side_effect=lambda value, directory=True: pathlib.Path(value)), \
                 patch.object(w.os, 'statvfs', side_effect=fs, create=True), patch.object(w.os, 'ST_RDONLY', 1, create=True), \
                 patch.object(w.os, 'access', return_value=True):
                first, _ = w.preflight(r, p, commands); self.assertEqual(64, len(first))
                (root / 'existing.dbf').touch()
                with self.assertRaisesRegex(w.Blocked, 'STAGING_NOT_EMPTY'): w.preflight(r, p, commands)
                (root / 'existing.dbf').unlink()
                with patch.object(w.os, 'statvfs', return_value=types.SimpleNamespace(f_flag=0)):
                    with self.assertRaisesRegex(w.Blocked, 'BACKUPS_NOT_READONLY'): w.preflight(r, p, commands)
                commands.sql.return_value = (0, 'PROD')
                with self.assertRaisesRegex(w.Blocked, 'AUXILIARY_NOT_IDLE'): w.preflight(r, p, commands)
                commands.sql.return_value = (1, 'ORA-01031 insufficient privileges')
                with self.assertRaisesRegex(w.Blocked, 'AUXILIARY_NOT_IDLE'): w.preflight(r, p, commands)
                commands.sql.return_value = (1, 'ORA-01034')
                (backups / 'unlisted.bkp').touch()
                with self.assertRaisesRegex(w.Blocked, 'UNLISTED_BACKUP_FILES'): w.preflight(r, p, commands)
                (backups / 'unlisted.bkp').unlink()
                p['datasetGuid'] = '999'
                with self.assertRaisesRegex(w.Blocked, 'DATASET_IDENTITY'): w.preflight(r, p, commands)
                p['datasetGuid'] = '888'
                manifest['sourceDbid'] = '666'; (backups / 'scenara-backup-manifest.json').write_text(json.dumps(manifest))
                with self.assertRaisesRegex(w.Blocked, 'BACKUP_IDENTITY_MISMATCH'): w.preflight(r, p, commands)

    def test_rman_failure_never_stops_unknown_instance_or_takes_snapshot(self):
        with tempfile.TemporaryDirectory() as temp:
            p = profile(); p['stagingRoot'] = temp
            commands = Mock(); commands.sql.return_value = (0, 'ORACLE instance started')
            commands.run.return_value = (1, 'RMAN-03002: recovery failed')
            stages = []
            with patch.object(w, 'verify_backup_bytes'):
                with self.assertRaisesRegex(w.Blocked, 'RMAN_RECOVERY_FAILED'):
                    w.perform(request(), p, commands, {}, lambda stage, **kwargs: stages.append(stage))
            commands.zfs.assert_not_called()
            self.assertEqual(1, commands.sql.call_count)
            self.assertEqual('RMAN_DUPLICATE', stages[-1])

    def test_snapshot_only_after_verified_mount_and_confirmed_shutdown(self):
        with tempfile.TemporaryDirectory() as temp:
            p = profile(); p['stagingRoot'] = temp
            commands = Mock()
            commands.sql.side_effect = [(0, 'started'), (0, 'verified'), (0, 'ORACLE instance shut down.'), (1, 'ORA-01034')]
            commands.run.return_value = (0, 'Finished Duplicate Db at 30-SEP-26')
            commands.zfs.side_effect = ['', '12345']
            stages = []
            with patch.object(w, 'verify_backup_bytes'), patch.object(w, 'verify_mounted', return_value={'auxiliaryDbid': '456', 'datafileCount': 1}):
                result = w.perform(request(), p, commands, {}, lambda stage, **kw: stages.append(stage))
            self.assertEqual('12345', result['snapshotGuid'])
            self.assertEqual(['BACKUP_VERIFY', 'AUXILIARY_START', 'RMAN_DUPLICATE', 'VERIFY_MOUNTED', 'AUXILIARY_STOP', 'ZFS_SNAPSHOT'], stages)
            self.assertEqual(('snapshot', 'tank/scenara/stage@scenara-' + RUN), commands.zfs.call_args_list[0].args)

    def simulated_run(self, temp, r=None, fail=False):
        state = pathlib.Path(temp)
        fake_fcntl = types.SimpleNamespace(LOCK_EX=1, LOCK_NB=2, flock=lambda *args: None)
        def save(path, value): path.write_text(json.dumps(value))
        def perform(req, p, cmd, manifest, record):
            record("RMAN_DUPLICATE")
            if fail: raise w.Blocked("COMMAND_TIMEOUT")
            return {"snapshot": "tank/scenara/stage@scenara-" + RUN, "snapshotGuid": "789", "auxiliaryDbid": "456", "datafileCount": 1}
        with patch.dict(sys.modules, {"fcntl": fake_fcntl}), patch.object(w.os, "O_NOFOLLOW", getattr(w.os, "O_NOFOLLOW", 0), create=True), \
                patch.object(w, "atomic_json", save), patch.object(w, "preflight", return_value=("a" * 64, {})), \
                patch.object(w, "perform", side_effect=perform) as executed:
            result = w.run(r or request(), profile(), state, None)
            return result, executed.call_count

    def test_execute_journals_success_and_repeated_request_does_not_replay(self):
        with tempfile.TemporaryDirectory() as temp:
            result, count = self.simulated_run(temp)
            self.assertEqual("SNAPSHOT_CAPTURED", result["status"]); self.assertEqual(1, count)
            again, count = self.simulated_run(temp)
            self.assertEqual("SNAPSHOT_CAPTURED", again["status"]); self.assertEqual(0, count)

    def test_uncertain_run_retains_claim_and_no_retry(self):
        with tempfile.TemporaryDirectory() as temp:
            result, count = self.simulated_run(temp, fail=True)
            self.assertEqual("RECOVERY_REQUIRED", result["status"])
            self.assertTrue(list(pathlib.Path(temp).glob("*.claim")))
            again, count = self.simulated_run(temp)
            self.assertEqual("RECOVERY_REQUIRED", again["status"]); self.assertEqual(0, count)

    def test_preview_change_blocks_before_restore(self):
        with tempfile.TemporaryDirectory() as temp:
            r = request(); r["expectedProfileDigest"] = "b" * 64
            with self.assertRaises(w.Blocked): self.simulated_run(temp, r)
            self.assertFalse(list(pathlib.Path(temp).glob("*.claim")))

    def test_changed_replay_payload_and_second_run_cannot_reuse_dataset(self):
        with tempfile.TemporaryDirectory() as temp:
            self.simulated_run(temp)
            r = request(); r["parameters"]["untilScnExclusive"] = "999"
            with self.assertRaises(w.Blocked): self.simulated_run(temp, r)
            r = request(); r["runId"] = "22345678-1234-1234-1234-123456789abc"
            with self.assertRaises(w.Blocked): self.simulated_run(temp, r)

    def test_interrupted_worker_becomes_recovery_required_on_status(self):
        with tempfile.TemporaryDirectory() as temp:
            self.simulated_run(temp)
            journal = pathlib.Path(temp) / (RUN + ".json"); content = json.loads(journal.read_text())
            content["status"] = "RUNNING"; journal.write_text(json.dumps(content))
            r = request(); r["action"] = "status"
            result, count = self.simulated_run(temp, r)
            self.assertEqual("RECOVERY_REQUIRED", result["status"]); self.assertEqual(0, count)

    def test_preview_only_has_no_claim_or_restore(self):
        with tempfile.TemporaryDirectory() as temp:
            r = request(); r["action"] = "probe"
            result, count = self.simulated_run(temp, r)
            self.assertEqual("READY", result["status"]); self.assertEqual(0, count)
            self.assertFalse(list(pathlib.Path(temp).glob("*.claim")))

    # ------------------------------------------------------------------ release and command log

    def release(self, temp, r=None, staging_empty=True, idle=True, locked=True):
        state = pathlib.Path(temp)
        root = state / "staging"; root.mkdir(exist_ok=True)
        leftover = root / "leftover.dbf"
        if staging_empty: leftover.unlink(missing_ok=True)
        else: leftover.touch()
        def flock(*args):
            if not locked: raise BlockingIOError()
        fake_fcntl = types.SimpleNamespace(LOCK_EX=1, LOCK_NB=2, flock=flock)
        commands = Mock()
        commands.sql.return_value = (1, "ORA-01034: ORACLE not available") if idle else (0, "STAGE1")
        p = profile()
        req = r or request(); req = dict(req, action="release")
        with patch.dict(sys.modules, {"fcntl": fake_fcntl}), patch.object(w.os, "O_NOFOLLOW", getattr(w.os, "O_NOFOLLOW", 0), create=True), \
                patch.object(w, "atomic_json", lambda path, value: path.write_text(json.dumps(value))), \
                patch.object(w, "real_path", side_effect=lambda value, directory=True: root if value == p["stagingRoot"] else pathlib.Path(value)), \
                patch.object(w, "validate_request"):
            return w.run(req, p, state, commands)

    def test_release_frees_slot_only_after_cleanup_and_keeps_evidence(self):
        with tempfile.TemporaryDirectory() as temp:
            self.simulated_run(temp)
            with self.assertRaisesRegex(w.Blocked, "STAGING_NOT_EMPTY"): self.release(temp, staging_empty=False)
            with self.assertRaisesRegex(w.Blocked, "AUXILIARY_NOT_IDLE"): self.release(temp, idle=False)
            with self.assertRaisesRegex(w.Blocked, "OPERATION_STILL_RUNNING"): self.release(temp, locked=False)
            self.assertTrue(list(pathlib.Path(temp).glob("*.claim")))
            self.assertEqual("RELEASED", self.release(temp)["status"])
            self.assertFalse(list(pathlib.Path(temp).glob("*.claim")))
            self.assertTrue(list(pathlib.Path(temp).glob("*.claim.released-" + RUN)))
            self.assertTrue(json.loads((pathlib.Path(temp) / (RUN + ".json")).read_text())["releasedAt"])
            self.assertEqual("RELEASED", self.release(temp)["status"])  # repeat is harmless
            # The dataset can be used by a new run after release.
            r = request(); r["runId"] = "22345678-1234-1234-1234-123456789abc"
            result, count = self.simulated_run(temp, r)
            self.assertEqual("SNAPSHOT_CAPTURED", result["status"]); self.assertEqual(1, count)

    def test_release_refuses_another_runs_claim_and_unknown_payload(self):
        with tempfile.TemporaryDirectory() as temp:
            self.simulated_run(temp)
            other = request(); other["runId"] = "22345678-1234-1234-1234-123456789abc"
            # The other run never reached this worker: nothing to free, and the real owner keeps its claim.
            self.assertEqual("RELEASED", self.release(temp, other)["status"])
            self.assertTrue(list(pathlib.Path(temp).glob("*.claim")))
            changed = request(); changed["parameters"]["untilScnExclusive"] = "999"
            with self.assertRaisesRegex(w.Blocked, "RUN_PAYLOAD_CHANGED"): self.release(temp, changed)

    def test_command_log_keeps_every_command(self):
        with tempfile.TemporaryDirectory() as temp:
            c = w.Commands({"oracleHome": "/nonexistent", "stagingDatabaseName": "STAGE1"}, pathlib.Path(temp), RUN)
            with patch.object(w.os, "O_NOFOLLOW", getattr(w.os, "O_NOFOLLOW", 0), create=True):
                code, out = c.run(["/bin/echo", "first-command"])
                self.assertEqual((0, "first-command\n"), (code, out))
                code, out = c.run(["/bin/echo", "second-command"])
                self.assertEqual("second-command\n", out)
            log = (pathlib.Path(temp) / (RUN + ".command.log")).read_text()
            self.assertIn("first-command", log); self.assertIn("second-command", log); self.assertIn("exit=0", log)


if __name__ == "__main__": unittest.main()
