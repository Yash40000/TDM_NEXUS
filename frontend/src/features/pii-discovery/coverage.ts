import type { DiscoveryGraphNode } from './types';

// Count classification records, not physical columns or XML/JSON leaf fields.
// Legacy piiCount includes rejected findings, so never use it as a PII total.
export function coverageCounts(node: DiscoveryGraphNode) {
  const counts = { approved: 0, review: 0, rejected: 0 };
  for (const column of node.piiColumns || []) {
    const status = String(column.status || '').toUpperCase();
    if (status === 'REJECTED') counts.rejected++;
    else if (status === 'APPROVED') counts.approved++;
    else counts.review++;
  }
  return counts;
}

export function coverageColumns(node: DiscoveryGraphNode) {
  return (node.piiColumns || []).filter(column => String(column.status || '').toUpperCase() !== 'REJECTED');
}

export function coverageLabel(node: DiscoveryGraphNode, policy = false) {
  if (policy) return `${(node.piiColumns || []).length} saved rules`;
  const counts = coverageCounts(node);
  return `${counts.approved} approved · ${counts.review} to review`;
}

export function catalogCycleLabel(mode?: string | null) {
  return mode === 'CYCLE_GUARDED' ? 'Catalog cycles detected' : mode === 'ACYCLIC' ? 'No catalog cycles reported' : 'Cycle status unavailable';
}
