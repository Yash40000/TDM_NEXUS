import type { DriftReport, PiiCoverage } from '@/lib/types';
import { piiCoverageCount } from './utils';

export function scopeChecks(coverage?: PiiCoverage, drift?: DriftReport, loading = false, failed = false) {
  if (loading) return { label: 'Checking', color: 'blue', detail: 'Loading saved privacy and schema evidence.' };
  if (failed) return { label: 'Unavailable', color: 'red', detail: 'A check could not load. Retry before relying on these results.' };
  if (!coverage || !drift) return { label: 'Not checked', color: 'gray', detail: 'Privacy coverage and schema evidence are required.' };
  const gaps = Math.max(piiCoverageCount(coverage, 'unmasked'), coverage.gaps?.length || 0);
  if (drift.baselineRequired || !drift.baseline) return { label: 'Needs baseline', color: 'yellow', detail: 'Capture an accepted schema baseline in Checks.' };
  if (drift.blocking || (drift.blockingCount || 0) > 0 || drift.sourceReachable === false || drift.targetReachable === false || gaps > 0) {
    return { label: 'Needs attention', color: 'red', detail: gaps ? gaps + ' privacy gap(s) require review.' : 'Blocking schema issues or unreachable connections require review.' };
  }
  if (!drift.checkedAt && !drift.latestRunId) return { label: 'Not checked', color: 'gray', detail: 'Run a schema comparison against the accepted baseline.' };
  const issues = drift.issues?.length || drift.summary?.issueCount || (drift.missingTables?.length || 0) + (drift.missingColumns?.length || 0) + (drift.changedColumns?.length || 0);
  if (issues) return { label: 'Review changes', color: 'yellow', detail: issues + ' retained schema change(s) need review.' };
  if (drift.inSync !== true && !['IN_SYNC', 'PASSED', 'CLEAR', 'OK'].includes(drift.status || '')) return { label: 'Not checked', color: 'gray', detail: 'No successful schema comparison is recorded.' };
  return { label: 'Checks passed', color: 'green', detail: 'Saved privacy and schema checks passed. Launch still performs backend validation.' };
}
