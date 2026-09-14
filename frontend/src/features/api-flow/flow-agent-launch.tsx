'use client';

import { useState, type ReactNode } from 'react';
import { Alert, Badge, Button, Checkbox, Drawer, Group, PasswordInput, Stack, Text } from '@mantine/core';
import { IconLock, IconPlayerPlay } from '@tabler/icons-react';
import { ApiError, apiFetch } from '@/lib/api';
import { usePermissions } from '@/lib/use-permissions';
import { type FlowRun } from './types';
import { workflowAgents } from './flow-attachments';
import { useFlowTestingKeys } from './flow-testing-keys';

type LaunchPreview = Pick<FlowRun, 'id' | 'definition' | 'status' | 'approvalMode' | 'adminDirectRun' | 'flowName' | 'flowVersion'>;

// Never reflect arbitrary error bodies from a credential-bearing request into the UI.
function launchFailure(error: unknown) {
  if (!(error instanceof ApiError)) return 'The launch response could not be received.';
  const known: Record<string, string> = {
    'Enter a valid session API key for each agent node': 'The API key contains invalid characters. Paste only the key, without quotes, spaces or a PowerShell command.',
    'Provide launch-only session keys for exactly the frozen agent nodes': 'The supplied keys do not match the agents in this saved run. Close this panel and launch the saved run from Runs & output.',
    'Connection configuration changed after approval; create a new run': 'The connection changed after approval. Create a new run.',
    'Tool connection configuration changed after approval; create a new run': 'A tool connection changed after approval. Create a new run.',
    'This exact run must be approved before launch': 'This saved run is not approved for launch.',
    'This run request has expired; request a new run': 'This run request expired. Create a new run.',
    'API worker capacity is full. This approved run has not been sent; try Launch again later.': 'All execution workers are busy. This request was not started; try again later.'
  };
  return known[error.message] ?? (error.status === 401 ? 'Your login session expired.' : error.status === 403 ? 'The server denied launch permission.' : `The server rejected the launch request (HTTP ${error.status}).`);
}

export function FlowAgentLaunchDrawer({ run, onClose, onLaunched, onPrepare, children, disabled = false }: {
  run: LaunchPreview; onClose: () => void; onLaunched: (run: FlowRun) => void;
  onPrepare?: () => Promise<FlowRun>; children?: ReactNode; disabled?: boolean;
}) {
  const { isAdmin } = usePermissions();
  const session = useFlowTestingKeys();
  const [keys, setKeys] = useState<Record<string, string>>({});
  const [remember, setRemember] = useState(true);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [preparedRun, setPreparedRun] = useState<LaunchPreview | null>(null);
  const [checkedStatus, setCheckedStatus] = useState<string | null>(null);
  const [uncertain, setUncertain] = useState(false);
  const agents = workflowAgents(run.definition);
  const directRun = run.approvalMode === 'ADMIN_DIRECT' || run.adminDirectRun === true;
  const testing = isAdmin && directRun;
  const fieldKey = (agent: typeof agents[number]) => testing ? agent.providerId : agent.key;
  const value = (agent: typeof agents[number]) => keys[fieldKey(agent)] ?? (testing && remember ? session.values[agent.providerId] : undefined) ?? '';
  const fields = agents.filter((agent, index) => agents.findIndex(other => fieldKey(other) === fieldKey(agent)) === index);
  const close = () => { if (!busy) { setKeys({}); onClose(); } };
  const refresh = async (id: string) => {
    try {
      const current = await apiFetch<FlowRun>(`/api/api-flows/runs/${encodeURIComponent(id)}`, { cache: 'no-store' });
      setPreparedRun(current); setCheckedStatus(current.status); setUncertain(false);
      onLaunched(current);
      return current;
    } catch { setUncertain(true); setCheckedStatus(null); return null; }
  };
  const launchBlocked = uncertain || (checkedStatus !== null && checkedStatus !== 'APPROVED' && checkedStatus !== 'PENDING_APPROVAL');
  const launch = async () => {
    if (busy || disabled || launchBlocked || !(run.status === 'APPROVED' || run.status === 'PENDING_APPROVAL' && run.adminDirectRun === true) || !agents.length || agents.some(agent => !value(agent).trim())) return;
    const modelKeys = Object.fromEntries(agents.map(agent => [agent.key, value(agent).trim()]));
    if (Object.values(modelKeys).some(key => key.length > 8192 || /[^\x21-\x7e]/.test(key) || /["']/.test(key))) {
      setError('Paste only the API key, without quotes, spaces, line breaks or a PowerShell command. No run was submitted.');
      return;
    }
    setBusy(true); setError(null);
    let prepared: LaunchPreview | null = preparedRun ?? (run.id ? run : null);
    try {
      // Freeze and authorize a new admin run only when the user actually launches.
      prepared = prepared ?? (onPrepare ? await onPrepare() : run);
      setPreparedRun(prepared);
      if (testing && remember) session.remember(Object.fromEntries(agents.map(agent => [agent.providerId, modelKeys[agent.key]])));
      setKeys({});
      const updated = await apiFetch<FlowRun>(`/api/api-flows/runs/${encodeURIComponent(prepared.id)}/launch`, { method: 'POST', cache: 'no-store', body: JSON.stringify({ modelKeys }) });
      onLaunched(updated); onClose();
    } catch (failure) {
      if (testing) session.clear();
      setKeys({});
      setError(`${launchFailure(failure)} Keys have been cleared.`);
      if (prepared?.id) await refresh(prepared.id);
      else { setUncertain(true); setCheckedStatus(null); }
    } finally {
      for (const key of Object.keys(modelKeys)) delete modelKeys[key];
      setBusy(false);
    }
  };
  return <Drawer opened onClose={close} closeOnClickOutside={!busy} closeOnEscape={!busy} withCloseButton={!busy} position="right" size="lg" className="flow-node-editor" title={<Group gap="xs"><IconLock size={20} /><Text fw={750}>{directRun ? 'Run agent workflow' : 'Launch approved agent run'}</Text></Group>}>
    <Stack gap="md">
      <Group gap="xs"><Text fw={700}>{run.flowName}</Text><Badge>{directRun ? 'Admin direct run' : 'Approved'} · v{run.flowVersion}</Badge></Group>
      {directRun ? <Text size="sm" c="dimmed">No separate approval is needed. Inputs and workflow version are recorded with this run.</Text> : null}
      {children ? <fieldset disabled={busy || !!preparedRun} style={{ border: 0, padding: 0, margin: 0 }}><Stack gap="sm">{children}</Stack></fieldset> : null}
      {error ? <Alert color="red">{error}</Alert> : null}
      {error && (preparedRun?.id || run.id) ? <Stack gap={4}><Text size="sm">Saved run: {(preparedRun?.id || run.id).slice(0, 8)} · {checkedStatus || 'Status not confirmed'}</Text><Text size="xs" c="dimmed">{uncertain ? 'Do not retry until status is confirmed.' : checkedStatus === 'APPROVED' ? 'Launch did not start. Enter your key again to retry this same saved request.' : 'This run cannot be replayed here. Inspect its recorded status in Runs & output.'}</Text><Button variant="subtle" size="xs" disabled={busy} onClick={async () => { setBusy(true); try { await refresh(preparedRun?.id || run.id); } finally { setBusy(false); } }}>Refresh run status</Button></Stack> : null}
      {error && uncertain && !preparedRun?.id && !run.id ? <Text size="sm">Request status could not be confirmed. Close this panel and inspect Runs & output before submitting again.</Text> : null}
      {testing ? <Group justify="space-between"><Checkbox checked={remember} disabled={busy} label="Reuse provider keys while this Studio page is open" onChange={event => { const checked = event.currentTarget.checked; setRemember(checked); if (!checked) { session.clear(); setKeys({}); } }} /><Button variant="subtle" size="xs" disabled={busy} onClick={() => { session.clear(); setKeys({}); }}>Clear keys</Button></Group> : null}
      {fields.map(agent => <section className="flow-field-section" key={fieldKey(agent)}><Text fw={650} size="sm">{testing ? agent.providerId : agent.label}</Text><Text size="xs" c="dimmed" mb="sm">{testing ? agents.filter(other => other.providerId === agent.providerId).map(other => other.label).join(', ') : `${agent.providerId} · ${agent.model}`}</Text><PasswordInput label={`API key for ${agent.label}`} description={testing ? 'One key for all agents using this provider.' : 'Use a key for this exact provider.'} autoComplete="new-password" data-lpignore="true" data-1p-ignore="true" value={value(agent)} disabled={busy} onChange={event => { const next = event.currentTarget.value; setKeys(current => ({ ...current, [fieldKey(agent)]: next })); }} /></section>)}
      <Text size="xs" c="dimmed">{testing ? 'Keys stay only in this page’s memory, never browser storage or saved flows. Refreshing, leaving Studio, signing out, or Clear keys forgets them.' : 'Keys are cleared on close or submission and never saved.'}</Text>
      <Group justify="flex-end"><Button variant="default" disabled={busy} onClick={close}>Cancel</Button><Button leftSection={<IconPlayerPlay size={16} />} loading={busy} disabled={disabled || launchBlocked || !agents.length || agents.some(agent => !value(agent).trim())} onClick={() => void launch()}>{directRun ? 'Run workflow' : 'Launch with provided keys'}</Button></Group>
    </Stack>
  </Drawer>;
}
