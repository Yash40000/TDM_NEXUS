"""Portable safety/command tests; NOT real Oracle, Linux flock or OpenZFS acceptance."""
import copy
import importlib.util
import json
import pathlib
import posixpath
import sys
import tempfile
import types
import unittest
from unittest.mock import Mock, patch
from test_worker import w, profile, request, RUN

spec = importlib.util.spec_from_file_location("lifecycle", pathlib.Path(__file__).with_name("lifecycle.py"))
l = importlib.util.module_from_spec(spec); spec.loader.exec_module(l)
PARENT = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"


def p():
    return {**profile(), "enabled": True, "oracleVersion": "19.24.0.0.0", "datasetGuid": "777", "minimumFreeBytes": 100,
            "lifecycleEnabled": True, "networkQuarantineAcknowledged": True, "allowSourceIdentityRecovery": True}


def r(op="OPEN"):
    return {**request(), "operation": op, "parentRunId": PARENT, "parentProfileId": "lab", "parentDbid": "456",
            "parentSnapshot": "tank/scenara/stage@scenara-" + PARENT, "parentSnapshotGuid": "888"}


def image(kind="CLEAN_DATABASE"):
    return {"dbid": "456", "databaseName": "STAGE1", "resetlogsScn": "200", "checkpointScn": "1000", "root": "/stage/native",
            "sourceDbid": "123", "sourceResetlogsScn": "100", "scope": "WHOLE_CDB_ALL_PDBS", "oracleVersion": "19.24.0.0.0", "kind": kind,
            "files": [["D", "1:1", "/stage/native/data/system.dbf"], ["C", "/stage/native/control/control01.ctl"], ["R", "/stage/native/redo/redo01.log"]]}


def parent(status="SNAPSHOT_CAPTURED"):
    return {"runId": PARENT, "profileId": "lab", "status": status, "auxiliaryDbid": "456", "datasetGuid": "777",
            "snapshot": r()["parentSnapshot"], "snapshotGuid": "888", "image": image()}


def branch(op="PROVISION"):
    pr = p(); pr.update(stagingRoot="/stage/branch", stagingDatabaseName="BRANCH1", zfsDataset="tank/scenara/branch")
    req = r(op); req.update(profileId="branch"); req["parameters"].update({k: pr[k] for k in w.PARAMETERS})
    return pr, req, parent("BOOKMARK_CAPTURED")


class EvidencePath(pathlib.PurePosixPath):
    visible_parent = False
    def resolve(self): return EvidencePath(posixpath.normpath(str(self)))
    def exists(self): return self.visible_parent and str(self).startswith('/stage/native/')
    def is_file(self): return str(self).startswith('/stage/branch/')
    def iterdir(self): return iter(())


def evidence(dbid="456", name="STAGE1", mode="MOUNTED", root="/stage/native"):
    return f"DB|{name}|{dbid}|{mode}|YES|200\nD|1:1|{root}/data/system.dbf\nC|{root}/control/control01.ctl\nR|{root}/redo/redo01.log\nH|1:1|OK|NO\nSCN|1000\nINSTANCE|{name}|RESTRICTED\nJOB|0\nLISTENER|{l.LOCAL_LISTENER}\n"


class LifecycleTests(unittest.TestCase):
    def test_disabled_and_quarantine_ack_fail_closed(self):
        for key in ("lifecycleEnabled", "networkQuarantineAcknowledged"):
            profile = p(); profile[key] = False
            with self.assertRaisesRegex(w.Blocked, "LIFECYCLE_DISABLED"): l.validate(r(), profile, parent(), p(), w)

    def test_open_and_bookmark_are_explicit_state_transitions(self):
        l.validate(r(), p(), parent(), p(), w)
        l.validate(r("BOOKMARK"), p(), parent("OPEN_RESTRICTED"), p(), w)
        for op, status in (("OPEN", "OPEN_RESTRICTED"), ("BOOKMARK", "SNAPSHOT_CAPTURED")):
            with self.assertRaises(w.Blocked): l.validate(r(op), p(), parent(status), p(), w)

    def test_new_branch_must_not_share_sid_dataset_or_overlap_path(self):
        pr, req, par = branch()
        l.validate(req, pr, par, p(), w)
        for key in ("stagingRoot", "stagingDatabaseName", "zfsDataset"):
            bad = copy.deepcopy(pr); bad[key] = p()[key]
            rq = copy.deepcopy(req); rq["parameters"][key] = bad[key]
            with self.subTest(key=key), self.assertRaises(w.Blocked): l.validate(rq, bad, par, p(), w)
        pr["stagingRoot"] = '/stage/native/child'; req["parameters"]["stagingRoot"] = pr["stagingRoot"]
        with self.assertRaises(w.Blocked): l.validate(req, pr, par, p(), w)

    def test_patch_scope_source_identity_must_match(self):
        pr, req, par = branch()
        for key in ("sourceDbid", "sourceResetlogsScn", "scope", "oracleVersion", "oracleHome", "stagingHost"):
            bad = copy.deepcopy(p()); bad[key] = 'changed'
            with self.subTest(key=key), self.assertRaisesRegex(w.Blocked, 'IMAGE_COMPATIBILITY'): l.validate(req, pr, par, bad, w)

    def test_incremental_never_targets_changed_dbid_or_incarnation(self):
        pr, req, par = branch('INCREMENTAL_REFRESH')
        with self.assertRaisesRegex(w.Blocked, 'INCREMENTAL_SOURCE_IDENTITY_REQUIRED'): l.validate(req, pr, par, p(), w)
        par['image'].update(dbid='123', resetlogsScn='100', kind='RECOVERY_IMAGE')
        l.validate(req, pr, par, p(), w)
        req['parameters']['untilScnExclusive'] = '1001'
        with self.assertRaisesRegex(w.Blocked, 'NON_ADVANCING_SCN'): l.validate(req, pr, par, p(), w)
        req['parameters']['untilScnExclusive'] = '2000'; par['image']['resetlogsScn'] = '99'
        with self.assertRaises(w.Blocked): l.validate(req, pr, par, p(), w)

    def test_inventory_checks_paths_headers_dbid_scope_and_restricted_open(self):
        with patch.object(l, 'path', side_effect=lambda value, worker: EvidencePath(value)):
            found = l.inventory(evidence(), p(), w, '456', 'STAGE1', 'MOUNTED')
            self.assertEqual(3, len(found['files']))
            for text in (evidence().replace('OK|NO', 'OK|YES'), evidence().replace('/stage/native/data', '/prod/data'),
                         evidence().replace('|YES|200', '|NO|200'), evidence().replace('DB|STAGE1|456', 'DB|STAGE1|123')):
                with self.assertRaises(w.Blocked): l.inventory(text, p(), w, '456', 'STAGE1', 'MOUNTED')
            opened = evidence(mode='READ WRITE')
            l.inventory(opened, p(), w, '456', 'STAGE1', 'READ WRITE')
            for text in (opened.replace('RESTRICTED', 'ALLOWED'), opened.replace('JOB|0', 'JOB|1000'), opened.replace(l.LOCAL_LISTENER, '')):
                with self.assertRaisesRegex(w.Blocked, 'QUARANTINE_SETTINGS_CHANGED'): l.inventory(text, p(), w, '456', 'STAGE1', 'READ WRITE')

    def test_pfile_never_uses_blank_local_listener_for_opened_database(self):
        text = l.pfile(p(), 'STAGE1', w)
        self.assertIn(l.LOCAL_LISTENER, text); self.assertIn('job_queue_processes=0', text)
        self.assertNotIn("local_listener=''", text)
        with self.assertRaises(w.Blocked): l.pfile(p(), "X';alter", w)

    def test_remap_uses_local_rman_switch_and_refuses_visible_parent_omf_files(self):
        pr, _, _ = branch()
        with patch.object(l, 'path', side_effect=lambda value, worker: EvidencePath(value)):
            script, redo, files = l.remap(image(), pr, w)
            self.assertIn("SET NEWNAME FOR DATAFILE 1 TO '/stage/branch/data/system.dbf'", script)
            self.assertIn('SWITCH DATAFILE ALL', script)
            self.assertIn("ALTER DATABASE RENAME FILE '/stage/native/redo/redo01.log' TO '/stage/branch/redo/redo01.log'", redo)
            self.assertTrue(all('/stage/branch/' in f[-1] for f in files))
            EvidencePath.visible_parent = True
            try:
                with self.assertRaisesRegex(w.Blocked, 'PARENT_FILES_VISIBLE'): l.remap(image(), pr, w)
            finally: EvidencePath.visible_parent = False

    def test_ambiguous_pdb_file_numbers_blocked(self):
        pr, _, _ = branch(); img = image()
        img['files'] += [['T', '2:1', '/stage/native/data/temp1.dbf'], ['T', '3:1', '/stage/native/data/temp2.dbf']]
        with patch.object(l, 'path', side_effect=lambda value, worker: EvidencePath(value)), self.assertRaisesRegex(w.Blocked, 'AMBIGUOUS_CONTAINER_FILE_NUMBERS'):
            l.remap(img, pr, w)

    def test_branch_preflight_checks_parent_mount_origin_visibility_and_active_sid(self):
        pr, req, par = branch(); c = Mock()
        c.sql.return_value = (1, 'ORA-01034: ORACLE not available')
        c.run.side_effect = lambda args: (0, 'SQL*Plus Release 19.0 Version 19.24.0.0.0') if '-V' in args else (0, 'tank/scenara zfs /stage')
        def zfs(*args):
            if args[0] == 'list': return 'tank\ntank/scenara\ntank/scenara/stage'
            if 'mountpoint' in args: return '/stage'
            if 'available' in args: return '10000'
            return '888'
        c.zfs.side_effect = zfs
        with patch.object(w, 'real_path', side_effect=lambda value, directory=True: EvidencePath(value)), \
             patch.object(l, 'path', side_effect=lambda value, worker: EvidencePath(value)), \
             patch.object(l.os, 'access', return_value=True), patch.object(l, 'dataset', return_value={'readonly': 'on'}):
            fingerprint, _ = l.preflight(req, pr, par, p(), c, w); self.assertEqual(64, len(fingerprint))
            c.run.side_effect = lambda args: (0, 'SQL*Plus Release 19.0 Version 19.24.0.0.0') if '-V' in args else (0, 'another/dataset zfs /stage/branch')
            with self.assertRaisesRegex(w.Blocked, 'CLONE_PARENT_MOUNT_REQUIRED'): l.preflight(req, pr, par, p(), c, w)
            c.run.side_effect = lambda args: (0, 'SQL*Plus Release 19.0 Version 19.24.0.0.0') if '-V' in args else (0, 'tank/scenara zfs /stage')
            c.sql.return_value = (0, 'existing instance')
            with self.assertRaisesRegex(w.Blocked, 'INSTANCE_NOT_IDLE'): l.preflight(req, pr, par, p(), c, w)
            c.sql.return_value = (1, 'ORA-01034')
            EvidencePath.visible_parent = True
            try:
                with self.assertRaisesRegex(w.Blocked, 'PARENT_FILES_VISIBLE'): l.preflight(req, pr, par, p(), c, w)
            finally: EvidencePath.visible_parent = False

    def test_sealing_holds_snapshot_before_unmount_and_never_rolls_back_or_destroys(self):
        c = Mock(); c.zfs.side_effect = lambda *args: '888' if args[0] == 'get' else ''
        with patch.object(l, 'dataset', return_value={'readonly': 'on'}): result = l.snapshot(c, p(), r(), image(), w)
        calls = [call.args for call in c.zfs.call_args_list]
        self.assertEqual(['snapshot', 'get', 'hold', 'set', 'unmount'], [x[0] for x in calls])
        self.assertEqual('888', result['snapshotGuid'])
        self.assertFalse(any(x[0] in {'destroy', 'rollback', 'promote'} for x in calls))

    def test_open_identity_failure_stops_before_open(self):
        c = Mock()
        with tempfile.TemporaryDirectory() as td, patch.object(l, 'start_mount'), patch.object(l, 'inventory', side_effect=w.Blocked('DATABASE_IDENTITY_CHANGED')), patch.object(l, 'opened') as opened:
            c.sql.return_value = (0, '')
            with self.assertRaises(w.Blocked): l.perform(r(), p(), parent(), p(), pathlib.Path(td), c, w, None, Mock())
            opened.assert_not_called()

    def test_bookmark_downtime_and_closed_snapshot_order(self):
        c = Mock(); c.sql.return_value = (0, '')
        order = []
        with tempfile.TemporaryDirectory() as td, patch.object(l, 'inventory', return_value=image()), patch.object(l, 'close', side_effect=lambda *_: order.append('close')), \
             patch.object(l, 'start_mount', side_effect=lambda *_: order.append('mount')), patch.object(l, 'snapshot', side_effect=lambda *_: (order.append('snapshot') or {})):
            result = l.perform(r('BOOKMARK'), p(), parent('OPEN_RESTRICTED'), p(), pathlib.Path(td), c, w, None, lambda stage, **kw: order.append(stage))
            self.assertEqual('BOOKMARK_CAPTURED', result['status'])
            self.assertEqual(2, order.count('close'))
            self.assertLess(order.index('mount'), order.index('snapshot'))
            self.assertEqual('snapshot', order[-1])

    def test_parent_payload_binding_and_supersession(self):
        with tempfile.TemporaryDirectory() as td:
            state = pathlib.Path(td); par = parent(); file = state / (PARENT + '.json'); file.write_text(json.dumps(par))
            config = {'profiles': {'lab': p()}}
            with patch.object(w, 'real_path', side_effect=lambda value, directory=False: pathlib.Path(value)):
                l.load_parent(r(), state, config, w)
                bad = r(); bad['parentDbid'] = '666'
                with self.assertRaises(w.Blocked): l.load_parent(bad, state, config, w)
                par['supersededBy'] = RUN; file.write_text(json.dumps(par))
                l.load_parent(r(), state, config, w)  # own reconciliation remains readable
                bad = r(); bad['runId'] = 'bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb'
                with self.assertRaises(w.Blocked): l.load_parent(bad, state, config, w)

    def harness(self, state, req):
        config = state / 'config.json'; config.write_text(json.dumps({'profiles': {'lab': p()}}))
        par = parent(); (state / (PARENT + '.json')).write_text(json.dumps(par))
        fake_fcntl = types.SimpleNamespace(LOCK_EX=2, LOCK_NB=4, flock=lambda *args: None)
        stack = __import__('contextlib').ExitStack()
        stack.enter_context(patch.dict(sys.modules, {'fcntl': fake_fcntl}))
        stack.enter_context(patch.object(w, 'CONFIG', config))
        stack.enter_context(patch.object(w.os, 'O_NOFOLLOW', 0, create=True))
        stack.enter_context(patch.object(w, 'real_path', side_effect=lambda value, directory=False: pathlib.Path(value)))
        stack.enter_context(patch.object(w, 'atomic_json', side_effect=lambda file, data: file.write_text(json.dumps(data))))
        stack.enter_context(patch.object(l, 'preflight', return_value=('a' * 64, None)))
        return stack

    def test_preview_never_executes_or_fences(self):
        with tempfile.TemporaryDirectory() as td:
            state = pathlib.Path(td); req = r(); req['action'] = 'probe'
            with self.harness(state, req), patch.object(l, 'perform') as perform:
                result = l.run(req, p(), state, Mock(), w)
                self.assertEqual('READY', result['status']); perform.assert_not_called()
                self.assertFalse(list(state.glob('*.lifecycle-fence')))

    def test_single_execution_replay_and_changed_payload_refused(self):
        with tempfile.TemporaryDirectory() as td:
            state = pathlib.Path(td); req = r()
            with self.harness(state, req), patch.object(l, 'perform', return_value={'status': 'OPEN_RESTRICTED', 'auxiliaryDbid': '456'}) as perform:
                first = l.run(req, p(), state, Mock(), w)
                self.assertEqual('OPEN_RESTRICTED', first['status'])
                self.assertNotIn('requestDigest', first)
                l.run(req, p(), state, Mock(), w); perform.assert_called_once()
                bad = copy.deepcopy(req); bad['parameters']['untilScnExclusive'] = '4000'
                with self.assertRaisesRegex(w.Blocked, 'RUN_PAYLOAD_CHANGED'): l.run(bad, p(), state, Mock(), w)

    def test_uncertain_failure_fences_parent_and_target_and_cannot_replay(self):
        with tempfile.TemporaryDirectory() as td:
            state = pathlib.Path(td); req = r()
            with self.harness(state, req), patch.object(l, 'perform', side_effect=w.Blocked('COMMAND_TIMEOUT')) as perform:
                result = l.run(req, p(), state, Mock(), w)
                self.assertEqual('RECOVERY_REQUIRED', result['status']); self.assertTrue(list(state.glob('*.lifecycle-fence')))
                l.run(req, p(), state, Mock(), w); perform.assert_called_once()
                bad = copy.deepcopy(req); bad['runId'] = 'bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb'
                with self.assertRaisesRegex(w.Blocked, 'LIFECYCLE_RECONCILIATION_REQUIRED'): l.run(bad, p(), state, Mock(), w)

    def test_unknown_sql_and_rman_errors_stop(self):
        c = Mock(); c.sql.return_value = (0, 'ORA-01031: insufficient privileges')
        with self.assertRaises(w.Blocked): l.sql(c, 'select 1;', w)
        c.run.return_value = (0, 'RMAN-03002: failure')
        with self.assertRaises(w.Blocked): l.rman(c, p(), 'RECOVER DATABASE;', w)

    def test_private_image_paths_not_returned(self):
        public = w.public({'image': image(), 'history': [], 'requestDigest': 'x', 'supersededBy': RUN, 'status': 'OPEN_RESTRICTED'})
        self.assertEqual('SUPERSEDED', public['status']); self.assertNotIn('image', public)

    def branch_execution(self, op, recovery=False, fail_recovery=False):
        pr, req, par = branch(op)
        original = par['image']
        if recovery: original.update(dbid='123', databaseName='PROD', resetlogsScn='100', kind='RECOVERY_IMAGE')
        cloned = copy.deepcopy(original); cloned['root'] = pr['stagingRoot']
        cloned['files'] = [[*row[:-1], row[-1].replace('/stage/native/', '/stage/branch/')] for row in original['files']]
        recovered = copy.deepcopy(cloned); recovered['checkpointScn'] = str(int(req['parameters']['untilScnExclusive']) - 1)
        renamed = copy.deepcopy(cloned); renamed.update(dbid='789', databaseName='BRANCH1')
        order = []
        with tempfile.TemporaryDirectory() as td:
            state = pathlib.Path(td); c = Mock()
            c.zfs.side_effect = lambda *args: par['snapshot'] if 'origin' in args else '888' if args[0] == 'get' and args[-1] == par['snapshot'] else '999'
            c.sql.side_effect = lambda text: (order.append(('sql', text)) or (0, 'DB|BRANCH1|789|MOUNTED|YES|200'))
            def run_command(args, text='', timeout=120):
                order.append(('command', args, text))
                if args[0].endswith('/nid'):
                    (state / (RUN + '.nid.log')).write_text('DBNEWID - Completed successfully')
                return (0, 'RMAN-03002: failure') if fail_recovery and 'RECOVER DATABASE' in text else (0, 'media recovery complete')
            c.run.side_effect = run_command
            inv = [original, cloned, recovered] if op == 'INCREMENTAL_REFRESH' else [original, cloned] + ([cloned] if recovery else []) + [renamed]
            with patch.object(l, 'dataset'), patch.object(l, 'start_mount', return_value='/private/init.ora'), \
                 patch.object(l, 'inventory', side_effect=inv), patch.object(l, 'remap', return_value=('SWITCH DATAFILE ALL;', '', cloned['files'])), \
                 patch.object(l, 'idle'), patch.object(l, 'close', side_effect=lambda *_: order.append(('close',))), \
                 patch.object(w, 'verify_backup_bytes', side_effect=lambda *_: order.append(('verify-backups',))), \
                 patch.object(l, 'opened', side_effect=lambda *args: (order.append(('open', args[2])) or renamed)), \
                 patch.object(l, 'snapshot', side_effect=lambda *args: (order.append(('snapshot',)) or {'snapshotGuid': '999'})):
                try: result = l.perform(req, pr, par, p(), state, c, w, {}, lambda stage, **kw: order.append(('stage', stage)))
                except w.Blocked:
                    if not fail_recovery: raise
                    return None, order
            return result, order

    def test_thin_clone_changes_identity_before_open_and_uses_pdb_all(self):
        result, order = self.branch_execution('PROVISION')
        self.assertEqual('OPEN_RESTRICTED', result['status']); self.assertEqual('789', result['auxiliaryDbid'])
        nid = [entry for entry in order if entry[0] == 'command' and entry[1][0].endswith('/nid')]
        self.assertEqual(1, len(nid)); self.assertIn('PDB=ALL', nid[0][1])
        self.assertIn('TARGET=/', nid[0][1]); self.assertIn('DBNAME=BRANCH1', nid[0][1])
        self.assertLess(order.index(nid[0]), order.index(('open', '789')))

    def test_incremental_recovers_to_exact_string_scn_without_open_or_nid(self):
        result, order = self.branch_execution('INCREMENTAL_REFRESH', recovery=True)
        self.assertEqual('IMAGE_CAPTURED', result['status']); self.assertEqual('9007199254740993', result['recoveryScnExclusive'])
        commands = [entry for entry in order if entry[0] == 'command']
        self.assertTrue(any('SET UNTIL SCN 9007199254740993' in entry[2] for entry in commands))
        self.assertFalse(any(entry[1][0].endswith('/nid') for entry in commands)); self.assertFalse(any(entry[0] == 'open' for entry in order))
        self.assertLess(order.index(('verify-backups',)), order.index(('stage', 'CLONE_DATASET')))
        self.assertLess(order.index(('close',)), order.index(('snapshot',)))

    def test_recovery_image_branch_is_opened_then_cleanly_closed_before_nid(self):
        result, order = self.branch_execution('REFRESH', recovery=True)
        nid = next(entry for entry in order if entry[0] == 'command' and entry[1][0].endswith('/nid'))
        self.assertLess(order.index(('open', '123')), order.index(('close',)))
        self.assertLess(order.index(('close',)), order.index(nid)); self.assertLess(order.index(nid), order.index(('open', '789')))
        self.assertEqual('OPEN_RESTRICTED', result['status'])

    def test_failed_incremental_does_not_open_nid_or_snapshot(self):
        _, order = self.branch_execution('INCREMENTAL_REFRESH', recovery=True, fail_recovery=True)
        self.assertFalse(any(entry[0] in {'open', 'snapshot'} for entry in order))
        self.assertFalse(any(entry[0] == 'command' and entry[1][0].endswith('/nid') for entry in order))


if __name__ == '__main__': unittest.main()
