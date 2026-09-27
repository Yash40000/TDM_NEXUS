// Read-only acceptance against a running local Scenara backend. No backups, database writes or service operations.
// Logs in for readiness checks; default mode inspects one already-registered LOCAL Oracle source only.
import assert from 'node:assert/strict';
const base = process.env.SCENARA_TEST_BASE_URL || 'http://127.0.0.1:8088';
if (!/^http:\/\/(127\.0\.0\.1|localhost):\d+$/.test(base)) throw new Error('Local backend URL required');
let cookie = '';
async function api(path, body) {
  const response = await fetch(base + path, { method: body === undefined ? 'GET' : 'POST',
    headers: { 'Content-Type': 'application/json', Cookie: cookie },
    body: body === undefined ? undefined : JSON.stringify(body), signal: AbortSignal.timeout(65000) });
  if (path === '/api/auth/login' && response.ok) cookie = response.headers.get('set-cookie')?.split(';')[0] || '';
  if (!response.ok) throw new Error(`HTTP ${response.status} at ${path}`);
  return response.json();
}
try {
  await api('/api/auth/login', { username: process.env.SCENARA_TEST_USER || 'admin', password: process.env.SCENARA_TEST_PASSWORD });
  if (process.argv.includes('--postgres-check')) {
    const configuration = await api('/api/virtualization/zfs');
    assert.equal(configuration.postgresNativeEnabled, false, 'No unqualified physical execution may be enabled locally');
    assert.equal(configuration.postgresNativeVersion, 17);
    assert.equal(configuration.postgresPitrReady, false);
    assert.equal(configuration.postgresNativeStatus, 'EXPERIMENTAL_REQUIRES_LINUX_ZFS_ACCEPTANCE');
    console.log(JSON.stringify({ postgresNativeEnabled: configuration.postgresNativeEnabled,
      postgresMajor: configuration.postgresNativeVersion, timestampPitrReady: configuration.postgresPitrReady,
      qualification: configuration.postgresNativeStatus }));
  } else if (process.argv.includes('--executor-check')) {
    const configuration = await api('/api/virtualization/oracle-native/execution/configuration');
    const runs = await api('/api/virtualization/oracle-native/execution/runs');
    assert.equal(configuration.enabled, false, 'Local smoke must not enable an unqualified native worker');
    if (process.argv.includes('--lifecycle-check')) {
      assert.equal(configuration.lifecycleEnabled, false);
      assert.equal(configuration.labQualified, false);
      assert.equal(configuration.applicationCutoverEnabled, false);
      assert.deepEqual([...configuration.lifecycleOperations].sort(), ['BOOKMARK', 'CAPTURE_IMAGE', 'INCREMENTAL_REFRESH', 'OPEN', 'PROVISION', 'REFRESH', 'REWIND']);
      const refused = await fetch(base + '/api/virtualization/oracle-native/execution/lifecycle-previews', {
        method: 'POST', headers: { 'Content-Type': 'application/json', Cookie: cookie },
        body: JSON.stringify({ workerId: 'unconfigured-lab', operation: 'OPEN', untilScn: '100', isolatedLifecycleAcknowledged: true }),
        signal: AbortSignal.timeout(15000),
      });
      assert.equal(refused.status, 400, 'Disabled lifecycle must refuse before any worker dispatch or preview write');
      assert.equal((await api('/api/virtualization/oracle-native/execution/runs')).length, runs.length);
    }
    assert.deepEqual(configuration.workers, []);
    assert.ok(Array.isArray(runs));
    console.log(JSON.stringify({ nativeExecutorEnabled: configuration.enabled, nativeLifecycleEnabled: configuration.lifecycleEnabled,
      labQualified: configuration.labQualified, applicationCutoverEnabled: configuration.applicationCutoverEnabled,
      visibleWorkers: configuration.workers.length, savedRunCount: runs.length }));
  } else {
  const operations = await api('/api/virtualization/operations');
  const tasks = await api('/api/tasks');
  if (process.argv.includes('--idle-check')) {
    const running = operations.filter(op => op.status === 'RUNNING').length;
    const busyTasks = tasks.filter(task => task.busy_run_id).length;
    console.log(JSON.stringify({ virtualizationOperationsRunning: running, tasksBusy: busyTasks }));
    assert.equal(running + busyTasks, 0, 'Do not restart while work is active');
  } else {
    const sources = await api('/api/datasources');
    const source = sources.find(s => s.kind === 'ORACLE' && s.role !== 'TARGET'
      && /^jdbc:oracle:thin:@(?:\/\/)?(?:localhost|127\.0\.0\.1):1521[/:]/i.test(s.jdbcUrl || ''));
    assert.ok(source, 'No visible registered local Oracle source; no remote inspection attempted');
    const result = await api(`/api/virtualization/oracle-native/sources/${source.id}/inspect`, {});
    assert.equal(result.executionEnabled, false);
    assert.ok(result.checks.some(check => check.code === 'EXECUTION' && check.status === 'BLOCKED'));
    if (result.inventory?.majorVersion !== 19) assert.equal(result.sourceEligible, false);
    assert.ok(!JSON.stringify(result).includes('jdbc:'));
    console.log(JSON.stringify({ sourceId: source.id, status: result.status, executionEnabled: result.executionEnabled,
      observedOracleMajor: result.inventory?.majorVersion ?? null,
      checks: result.checks.map(check => ({ code: check.code, status: check.status })) }, null, 2));
  }
  }
} catch (failure) { console.error(failure.message); process.exitCode = 1; }
