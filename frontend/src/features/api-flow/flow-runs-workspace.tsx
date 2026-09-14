'use client';

import { useId, useState } from 'react';
import { Alert, Badge, Button, Code, Group, Loader, Modal, NumberInput, Progress, Stack, Table, Tabs, Text, UnstyledButton } from '@mantine/core';
import { IconCheck, IconDownload, IconHistory, IconInfoCircle, IconPlayerPlay, IconRefresh, IconShieldCheck, IconX } from '@tabler/icons-react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { apiFetch, apiPost } from '@/lib/api';
import { isAiAgentStep, isHttpStep, type ApiFlow, type FlowRun, type Json } from './types';
import { FlowStepDrawer, pretty } from './flow-step-drawer';
import { FlowCanvas } from './flow-canvas';
import { FlowAgentLaunchDrawer } from './flow-agent-launch';
import { attachmentDefinition, workflowAgents } from './flow-attachments';
import { FlowCapabilityEditor } from './flow-capability-editor';
import { FlowReviewPanel } from './flow-review-panel';
import { FlowChildExtracts } from './flow-child-extracts';

export const runKeys = (flowId: string) => ['api-flows', flowId, 'runs'];
export const runKey = (id: string) => ['api-flow-runs', id];
export const statusColor = (status: string) => ['COMPLETED', 'SUCCEEDED', 'PASSED', 'SUCCESS'].includes(status) ? 'teal' : ['FAILED', 'UNKNOWN_OUTCOME', 'RECOVERY_REQUIRED'].includes(status) ? 'red' : ['APPROVED', 'RUNNING', 'PUBLISHED'].includes(status) ? 'blue' : 'orange';
const label = (value: string) => value.toLowerCase().replaceAll('_', ' ');
export const readableTime = (value?: string) => value ? new Date(value).toLocaleString() : '—';

export function FlowRunsWorkspace({ flow, selectedRunId, onSelectRun, canRun, canApprove, canReadData, canGenerate, isAdmin, onNewRun }: {
  flow: ApiFlow;
  selectedRunId: string | null;
  onSelectRun: (id: string) => void;
  canRun: boolean;
  canApprove: boolean;
  canReadData: boolean;
  canGenerate: boolean;
  isAdmin: boolean;
  onNewRun: () => void;
}) {
  const client = useQueryClient();
  const [busy, setBusy] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [evidenceLimit, setEvidenceLimit] = useState(100);
  const [inspectKey, setInspectKey] = useState<string | null>(null);
  const [recordFilter, setRecordFilter] = useState<number | string>('');
  const [runView, setRunView] = useState<string | null>('visual');
  const [launchRunId, setLaunchRunId] = useState<string | null>(null);
  const [historyOpen, setHistoryOpen] = useState(false);
  const [detailsOpen, setDetailsOpen] = useState(false);
  const [hiddenMessage, setHiddenMessage] = useState('');
  const [followExecution, setFollowExecution] = useState(true);
  const historyId = useId();
  const runs = useQuery({ queryKey: runKeys(flow.id), queryFn: () => apiFetch<FlowRun[]>(`/api/api-flows/${flow.id}/runs`), refetchInterval: (query) => query.state.data?.some((run) => run.status === 'RUNNING') ? 2000 : false });
  const activeId = selectedRunId || runs.data?.[0]?.id;
  const detail = useQuery({ queryKey: runKey(activeId || ''), enabled: !!activeId, queryFn: () => apiFetch<FlowRun>(`/api/api-flows/runs/${activeId}`), refetchInterval: (query) => query.state.data?.status === 'RUNNING' ? 500 : false });
  const run = detail.data;
  const inspectedIndex = run?.definition?.steps.findIndex((step) => step.key === inspectKey) ?? -1;
  const visualEvidence = run?.steps?.filter((step) => recordFilter === '' || step.recordIndex < 0 || step.recordIndex === Number(recordFilter) - 1);
  const executing = run?.status === 'RUNNING' ? visualEvidence?.filter(step => ['INTENT', 'SENDING', 'REQUESTED', 'RUNNING'].includes(step.status)).at(-1) : undefined;
  const needsConnection = run?.kind !== 'AGENT' || run.definition?.steps.some(isHttpStep) || workflowAgents(run?.definition).some(agent => agent.tools.length > 0);
  const agentSteps = workflowAgents(run?.definition);
  const resource = run?.definition ? attachmentDefinition(run.definition).resources?.find(item => item.key === inspectKey) : undefined;
  const canLaunch = canRun && (!run || run.kind !== 'GENERATE' || canGenerate) && (!needsConnection || !run || run.demo !== false || isAdmin);
  const directRun = isAdmin && run?.adminDirectRun === true;
  const readyToLaunch = run?.status === 'APPROVED' || run?.status === 'PENDING_APPROVAL' && directRun;
  const launchApproved = () => { if (run && readyToLaunch && canLaunch) { if (agentSteps.length) setLaunchRunId(run.id); else void act('launch'); } };
  const act = async (action: 'approve' | 'launch' | 'cancel' | 'resume') => {
    if (!run) return;
    setBusy(action); setError(null);
    try {
      const updated = await apiPost<FlowRun>(`/api/api-flows/runs/${run.id}/${action}`, {});
      client.setQueryData(runKey(updated.id), updated);
      await client.invalidateQueries({ queryKey: runKeys(flow.id) });
    } catch (issue) { setError(issue instanceof Error ? issue.message : 'Unable to update run.'); }
    finally { setBusy(null); }
  };
  const download = async (format: 'json' | 'csv' | 'xlsx') => {
    if (!run || !run.outputAvailable || run.status !== 'COMPLETED') return;
    setBusy(format); setError(null);
    try {
      const response = await fetch(`/api/api-flows/runs/${run.id}/download?format=${format}`, { credentials: 'include' });
      if (!response.ok) {
        const payload = await response.json().catch(() => null) as { message?: string; error?: string } | null;
        throw new Error(payload?.message || payload?.error || `Download failed (${response.status}).`);
      }
      const url = URL.createObjectURL(await response.blob());
      const anchor = document.createElement('a');
      anchor.href = url; anchor.download = `${run.flowName.replace(/[^a-z0-9_-]+/gi, '-')}-${run.id}.${format}`;
      anchor.click();
      window.setTimeout(() => URL.revokeObjectURL(url), 3000);
    } catch (issue) { setError(issue instanceof Error ? issue.message : 'Unable to download output.'); }
    finally { setBusy(null); }
  };
  const columns = Array.from(new Set((run?.rows || []).flatMap((row) => Object.keys(row))));
  return <div className={`api-flow-runs${historyOpen ? ' is-history-open' : ''}`}>
    <aside id={historyId} className="api-flow-run-list" hidden={!historyOpen} aria-label="Run history">
      <Group justify="space-between" mb="sm"><Text fw={700} size="sm">Run history</Text><Button size="compact-xs" variant="subtle" aria-label="Close run history" onClick={() => setHistoryOpen(false)}><IconX size={14} /></Button></Group>
      {runs.isPending ? <Loader size="sm" /> : null}
      {runs.isError ? <Alert color="red">{runs.error.message}</Alert> : null}
      {!runs.isPending && !runs.data?.length ? <Text size="sm" c="dimmed">No runs yet. Request a run from a published version to begin.</Text> : null}
      {runs.data?.map((item) => <UnstyledButton key={item.id} className={`api-flow-run-choice ${item.id === activeId ? 'is-active' : ''}`} onClick={() => { onSelectRun(item.id); setEvidenceLimit(100); setError(null); setRunView('visual'); setRecordFilter(''); setInspectKey(null); }} aria-label={`Open run ${item.id}`} aria-pressed={item.id === activeId}>
        <Group justify="space-between" gap={4}><Badge color={statusColor(item.status)} variant="light" size="sm">{label(item.status)}</Badge><Text size="xs" c="dimmed">v{item.flowVersion}</Text></Group>
        <Text fw={650} size="sm" mt={5}>{item.completedRecords} / {item.count} {item.kind === 'AGENT' ? 'requests' : 'records'}</Text><Text size="xs" c="dimmed">{readableTime(item.createdAt)}</Text>
      </UnstyledButton>)}
    </aside>
    <div className="api-flow-run-detail">
      <div className="api-flow-run-overview" role="toolbar" aria-label="Run status and actions">
        <Button size="compact-xs" variant={historyOpen ? 'light' : 'subtle'} leftSection={<IconHistory size={14} />} aria-expanded={historyOpen} aria-controls={historyId} onClick={() => setHistoryOpen(!historyOpen)}>Run history{runs.data ? ` (${runs.data.length})` : ''}</Button>
        {run ? <><Badge color={statusColor(run.status)} variant="light" size="sm">{label(run.status)}</Badge><Text size="sm" fw={650}>{run.completedRecords} / {run.count} {run.kind === 'AGENT' ? 'requests' : 'records'}</Text><Text size="xs" c="dimmed">{run.steps?.length || 0} events · v{run.flowVersion}</Text></> : null}
        <div className="api-flow-run-overview-end"><Button size="compact-xs" variant="subtle" aria-label="Refresh runs" onClick={() => { void runs.refetch(); if (activeId) void detail.refetch(); }}><IconRefresh size={14} /></Button>{run ? <Button size="compact-xs" variant="subtle" leftSection={<IconInfoCircle size={14} />} onClick={() => setDetailsOpen(true)}>Run details</Button> : null}</div>
      </div>
      {error ? <Alert color="red" title="Run action could not complete" mb="md" withCloseButton onClose={() => setError(null)}>{error}</Alert> : null}
      {detail.isError ? <Alert color="red" title="Could not load run">{detail.error.message}</Alert> : null}
      {activeId && detail.isPending ? <Loader size="sm" /> : null}
      {!activeId ? <div className="api-flow-empty"><IconPlayerPlay size={35} stroke={1.3} /><h3>Every run starts with approval</h3><Text c="dimmed" size="sm">Publish a validated definition, review the record count and inputs, then request a run.</Text>{canRun && flow.status === 'PUBLISHED' ? <Button onClick={onNewRun} mt="md">Request a run</Button> : null}</div> : null}
      {run ? <>
        <Progress value={run.count ? Math.min(100, run.completedRecords / run.count * 100) : 0} color={statusColor(run.status)} size={2} radius={0} aria-label={run.kind === 'AGENT' ? 'Completed workflow requests' : 'Completed records'} />
        <div className="api-flow-run-notices">
        {run.message && !['COMPLETED', 'RUNNING', 'PENDING_APPROVAL', 'APPROVED'].includes(run.status) && hiddenMessage !== `${run.id}:${run.status}:${run.message}` ? <Alert color={statusColor(run.status)} withCloseButton closeButtonLabel="Hide run message" onClose={() => setHiddenMessage(`${run.id}:${run.status}:${run.message}`)}>{run.message}</Alert> : null}
        {run.status === 'COMPLETED' && !run.outputAvailable ? <Alert color="blue" mb="md">{canReadData ? 'This run completed, but its retained output is no longer available.' : 'Viewing or downloading output requires data delivery read access.'}</Alert> : null}
        {['UNKNOWN_OUTCOME', 'RECOVERY_REQUIRED'].includes(run.status) && !run.canResume ? <Alert color="red" title="Reconciliation required" mb="md">A request may have changed data without a confirmed response. Review the evidence and reconcile the target before starting another run. This run cannot be replayed here.</Alert> : null}
        {run.status === 'SHORTFALL' ? <Alert color="orange" title="Requested count was not reached" mb="md">The run found fewer matching records than requested. Review the request evidence; completed output is not available.</Alert> : null}
        {run.status === 'NEEDS_REVIEW' && !run.interrupt ? <Alert color="orange" title="AI needs human review" mb="md">{agentSteps.length ? 'The agent stopped downstream execution. Earlier tool calls may already have changed application data; inspect their evidence before requesting another run. Completed tools were not rolled back.' : 'No application calls were made after the AI requested review. Inspect its saved output, clarify the manual inputs, and submit a new run for approval. This run will not resume automatically.'}</Alert> : null}
        </div>
        <Group gap="xs" className="api-flow-run-actions">
          {run.canResume && canRun ? <Button variant="light" disabled={!!busy} onClick={() => void act('resume')}>Prepare safe continuation</Button> : null}
          {run.resumeReady ? <Text size="sm" c="teal">Continuation approved. Launch resumes the saved next node without repeating completed calls.</Text> : null}
          {run.status === 'PENDING_APPROVAL' && canApprove && !directRun ? <Button leftSection={<IconShieldCheck size={16} />} loading={busy === 'approve'} disabled={!!busy} onClick={() => void act('approve')}>Approve run</Button> : null}
          {readyToLaunch && canLaunch ? <Button leftSection={<IconPlayerPlay size={16} />} loading={busy === 'launch'} disabled={!!busy} onClick={launchApproved}>{directRun ? 'Run workflow' : 'Launch approved run'}</Button> : null}
          {['PENDING_APPROVAL', 'APPROVED'].includes(run.status) && canRun ? <Button variant="subtle" color="gray" leftSection={<IconX size={14} />} disabled={!!busy} onClick={() => void act('cancel')}>Cancel request</Button> : null}
          {run.status === 'PENDING_APPROVAL' && !directRun ? <Text size="xs" c="dimmed">Review frozen inputs before approving.</Text> : null}
        </Group>
        {run.status === 'NEEDS_REVIEW' && run.interrupt && canApprove && canReadData ? <FlowReviewPanel key={run.interrupt.id} run={run} onReviewed={updated => { client.setQueryData(runKey(updated.id), updated); void client.invalidateQueries({ queryKey: runKeys(flow.id) }); }} /> : null}
        <Tabs value={runView} onChange={setRunView} key={'run-tabs-' + run.id} className="api-flow-run-tabs" keepMounted={false}>
          <Tabs.List><Tabs.Tab value="visual">Visual run</Tabs.Tab><Tabs.Tab value="timeline">Request timeline ({run.steps?.length || 0})</Tabs.Tab><Tabs.Tab value="output">Output preview ({run.rows?.length || 0})</Tabs.Tab><Tabs.Tab value="children">Child extracts ({run.childRuns?.length || 0})</Tabs.Tab><Tabs.Tab value="inputs">Frozen inputs</Tabs.Tab></Tabs.List>
          <Tabs.Panel value="visual" className="api-flow-run-visual-panel">
            {run.definition && canReadData ? <div className="api-flow-live-canvas">
              <div className="api-flow-live-caption">
                <Text size="xs" c={executing ? 'blue' : 'dimmed'} role="status" aria-label="Live execution status" aria-live="polite">{executing ? `Running: ${executing.label || executing.stepKey}` : run.status === 'RUNNING' ? 'Live execution · waiting for next step' : run.status === 'PENDING_APPROVAL' ? 'Awaiting approval · no requests sent' : 'Recorded execution path · click a node for evidence'}</Text>
                <Group gap="xs"><Button size="compact-xs" variant={followExecution ? 'light' : 'subtle'} aria-pressed={followExecution} onClick={() => setFollowExecution(!followExecution)}>Follow execution</Button>{run.kind !== 'AGENT' ? <NumberInput aria-label="Record to follow" title="Follow one record or clear to show all records" placeholder="All records" size="xs" w={130} value={recordFilter} min={1} max={run.count} allowDecimal={false} onChange={setRecordFilter} /> : <Badge variant="light" size="xs">{agentSteps.length} agents · 1 request</Badge>}</Group>
              </div>
              <FlowCanvas key={run.id + '-' + recordFilter} definition={run.definition} kind={run.kind} readOnly fitOnOpen followExecution={followExecution} onChange={() => {}} onConfigure={(key) => { if (key === 'start') setRunView('inputs'); else if (key === 'output') setRunView('output'); else setInspectKey(key); }} evidence={visualEvidence} runStatus={run.status} onRun={readyToLaunch ? launchApproved : onNewRun} runLabel={readyToLaunch ? 'Launch run' : 'New run / Test'} runDisabledReason={run.status === 'PENDING_APPROVAL' && !directRun ? 'Approve this frozen run before launching.' : run.status === 'RUNNING' ? 'This run is already executing.' : !canLaunch ? 'Run permission is required.' : undefined} />
            </div> : <Text size="sm" c="dimmed">{canReadData ? 'The retained workflow definition is unavailable for this run.' : 'Viewing execution evidence requires provision.read access.'}</Text>}
          </Tabs.Panel>
          <Tabs.Panel value="children" pt="md"><FlowChildExtracts run={run} />{!run.childRuns?.length ? <Text size="sm" c="dimmed">No saved child flows have executed in this run.</Text> : null}</Tabs.Panel>
          <Tabs.Panel value="timeline" pt="md">
            {!canReadData ? <Alert color="blue">Viewing response evidence requires provision.read permission.</Alert> : !run.steps?.length ? <Text c="dimmed" size="sm">No steps have been recorded for this run.</Text> : <Stack gap="xs">{run.steps.slice(0, evidenceLimit).map((step, index) => <details className="api-flow-evidence" key={`${step.recordIndex}-${step.stepKey}-${index}`}><summary><span className="api-flow-evidence-icon">{['PASSED', 'SUCCEEDED', 'COMPLETED', 'SUCCESS'].includes(step.status) ? <IconCheck size={16} /> : <span>{index + 1}</span>}</span><span className="api-flow-evidence-name"><strong>{step.label || step.stepKey}</strong><small>{step.recordIndex === -2 ? 'Run preparation' : step.recordIndex < 0 ? 'Pagination' : `Record ${step.recordIndex + 1}`} · {step.stepKey} · attempt {step.attempt}</small></span><Badge size="sm" color={statusColor(step.status)} variant="light">{label(step.status)}</Badge><span className="api-flow-evidence-time">{step.httpStatus ? `HTTP ${step.httpStatus} · ` : ''}{step.durationMs} ms</span></summary>{step.message ? <Text size="sm" mt="sm">{step.message}</Text> : null}<Text size="xs" c="dimmed" mt="sm">Recorded response projection</Text><pre>{pretty(step.response)}</pre></details>)}</Stack>}
            {(run.steps?.length || 0) > evidenceLimit ? <Button variant="subtle" mt="sm" onClick={() => setEvidenceLimit((value) => value + 100)}>Show next 100 events</Button> : null}
          </Tabs.Panel>
          <Tabs.Panel value="output" pt="md">
            <FlowChildExtracts run={run} />
            <Group justify="space-between" align="flex-start" mb="sm"><div><Text fw={650}>Typed output rows</Text><Text size="xs" c="dimmed">{run.rows?.length > 50 ? `Showing the first 50 of ${run.rows.length} rows.` : 'Mapped response fields retain their JSON value types.'}</Text></div><Group gap="xs">{run.status === 'COMPLETED' && run.outputAvailable ? (['json', 'csv', 'xlsx'] as const).map((format) => <Button key={format} variant="default" size="xs" loading={busy === format} disabled={!!busy} leftSection={<IconDownload size={14} />} onClick={() => void download(format)}>Download {format.toUpperCase()}</Button>) : null}</Group></Group>
            {run.rows?.length ? <Table.ScrollContainer minWidth={500}><Table striped highlightOnHover className="api-flow-output-table"><Table.Thead><Table.Tr>{columns.map((column) => <Table.Th key={column}>{column}</Table.Th>)}</Table.Tr></Table.Thead><Table.Tbody>{run.rows.slice(0, 50).map((row, index) => <Table.Tr key={index}>{columns.map((column) => <Table.Td key={column}>{renderCell(row[column])}</Table.Td>)}</Table.Tr>)}</Table.Tbody></Table></Table.ScrollContainer> : <Text c="dimmed" size="sm">Output rows appear after requests complete.</Text>}
          </Tabs.Panel>
          <Tabs.Panel value="inputs" pt="md"><Text size="sm" c="dimmed" mb="sm">These inputs and the published definition were frozen when this run was requested. Later draft edits do not change them.</Text><Group mb="sm"><Badge variant="outline">{run.kind === 'AGENT' ? 'Agent' : run.kind === 'GENERATE' ? 'Generate' : 'Mine'}</Badge><Badge variant="outline">{run.count} {run.kind === 'AGENT' ? 'workflow request' : 'records'}</Badge><Badge variant="outline">Version {run.flowVersion}</Badge></Group><pre className="api-flow-json-preview">{pretty(run.inputs)}</pre>{run.definition ? <details className="api-flow-evidence"><summary>Inspect frozen request definition</summary><pre>{pretty(run.definition)}</pre></details> : null}<Text size="xs" c="dimmed" mt="sm">Created {readableTime(run.createdAt)}{run.finishedAt ? ` · Finished ${readableTime(run.finishedAt)}` : ''}{run.expiresAt ? ` · Evidence expires ${readableTime(run.expiresAt)}` : ''}</Text></Tabs.Panel>
        </Tabs>
        <Modal opened={detailsOpen} onClose={() => setDetailsOpen(false)} title="Run details" centered size="md">
          <Stack gap="sm"><Text fw={650}>{run.flowName}</Text><Code>{run.id}</Code><Group><Badge color={statusColor(run.status)}>{label(run.status)}</Badge><Text size="sm">Version {run.flowVersion} · {run.completedRecords} / {run.count} completed</Text></Group><Text size="sm">Approved by: {run.approvedBy || 'Pending'}</Text><Text size="sm">Created: {readableTime(run.createdAt)}</Text>{run.finishedAt ? <Text size="sm">Finished: {readableTime(run.finishedAt)}</Text> : null}{run.expiresAt ? <Text size="sm">Evidence expires: {readableTime(run.expiresAt)}</Text> : null}{run.message ? <Text size="sm">{run.message}</Text> : null}<Text size="sm" c="dimmed">{directRun ? 'Administrator direct run. Provider keys are supplied at launch when agents require them.' : 'Approval covers this saved version, count and frozen input values. Launch sends the configured requests.'}</Text></Stack>
        </Modal>
        {run.definition && inspectedIndex >= 0 ? <FlowStepDrawer key={run.id + '-' + inspectKey} step={run.definition.steps[inspectedIndex]} index={inspectedIndex} definition={run.definition} evidence={visualEvidence} readOnly onClose={() => setInspectKey(null)} onApply={() => {}} onRemove={() => {}} /> : null}
        {resource && run.definition ? <FlowCapabilityEditor key={resource.key} resource={resource} definition={attachmentDefinition(run.definition)} evidence={visualEvidence} readOnly onClose={() => setInspectKey(null)} onApply={() => {}} onRemove={() => {}} /> : null}
        {launchRunId === run.id && readyToLaunch ? <FlowAgentLaunchDrawer key={'agent-launch-' + run.id} run={run} onClose={() => setLaunchRunId(null)} onLaunched={(updated) => { client.setQueryData(runKey(updated.id), updated); void client.invalidateQueries({ queryKey: runKeys(flow.id) }); }} /> : null}
      </> : null}
    </div>
  </div>;
}

function renderCell(value: Json | undefined) {
  if (value === null || value === undefined) return <Text component="span" c="dimmed" size="xs">null</Text>;
  if (typeof value === 'boolean') return <Code>{String(value)}</Code>;
  if (typeof value === 'object') return <Code>{JSON.stringify(value)}</Code>;
  return String(value);
}
