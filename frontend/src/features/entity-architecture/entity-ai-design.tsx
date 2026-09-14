'use client';
import { useEffect, useState } from 'react';
import { Alert, Autocomplete, Badge, Button, Checkbox, Group, Loader, Modal, MultiSelect, PasswordInput, ScrollArea, Select, SegmentedControl, SimpleGrid, Stack, Stepper, Table, Text, Textarea } from '@mantine/core';
import { IconSparkles } from '@tabler/icons-react';
import { apiFetch, apiPost } from '@/lib/api';
import type { ArchitectureFieldRule, EntityArchitectureWorkspace, EntityTablePlan } from './types';

type Mode = 'MASK' | 'SUBSET' | 'GENERATE';
type ModelOption = { id: string; label: string; connectionMode: 'SESSION' | 'CONFIGURED'; providerId: string; models: string[]; hosted: boolean; available: boolean; reason: string };
type Change = { id: string; sliceId: string; table: string; column: string; status: 'READY' | 'REVIEW' | 'PRESERVED'; message: string; rule?: ArchitectureFieldRule | null; tablePlan?: EntityTablePlan | null };
type Preview = { mode: Mode; version: number; updatedAt: string; evidence: { id: string; table: string; column: string; dataType: string; sampled: number; nulls: number; distinct: number; emailSignals: number; key: boolean; structured: boolean }[]; changes: Change[]; warnings: string[] };
export function EntityAiDesign({ workspace, onClose, onApply }: { workspace: EntityArchitectureWorkspace; onClose: () => void; onApply: (mode: Mode, rules: ArchitectureFieldRule[], plans: EntityTablePlan[]) => void }) {
  const [mode, setMode] = useState<Mode>('MASK');
  const [requirement, setRequirement] = useState('Identify PII fields and recommend compatible masking functions for the selected tables. Preserve all linked business keys.');
  const choices = workspace.applications.flatMap(app => app.tables.map(table => ({ value: JSON.stringify([app.id, table]), label: `${app.label} / ${app.schema} / ${table}` })));
  const [tables, setTables] = useState<string[]>(choices.slice(0, 1).map(item => item.value));
  const [key, setKey] = useState(''), [consent, setConsent] = useState(false), [busy, setBusy] = useState(false), [error, setError] = useState('');
  const [preview, setPreview] = useState<Preview | null>(null), [selected, setSelected] = useState<string[]>([]);
  const [models, setModels] = useState<ModelOption[]>([]), [modelsLoading, setModelsLoading] = useState(true);
  const [connection, setConnection] = useState<string | null>(null), [modelId, setModelId] = useState('');
  const option = models.find(item => item.id === connection);
  useEffect(() => {
    let cancelled = false;
    void apiFetch<ModelOption[]>(`/api/entity-architectures/${workspace.entityId}/ai-design/models`).then(result => {
      if (!cancelled) setModels(result);
    }).catch(issue => { if (!cancelled) setError(issue instanceof Error ? issue.message : 'Could not load AI connections'); })
      .finally(() => { if (!cancelled) setModelsLoading(false); });
    return () => { cancelled = true; };
  }, [workspace.entityId]);
  const invalidate = () => { setPreview(null); setSelected([]); setError(''); };
  const analyze = async () => {
    setBusy(true); invalidate();
    try {
      const result = await apiPost<Preview>(`/api/entity-architectures/${workspace.entityId}/ai-design/preview`, {
        mode, requirement, tables: tables.map(value => { const [sliceId, table] = JSON.parse(value) as string[]; return { sliceId, table }; }),
        version: workspace.currentVersionNo, updatedAt: workspace.updatedAt, consent,
        connectionMode: option?.connectionMode, providerId: option?.providerId, modelId,
        ...(option?.connectionMode === 'SESSION' ? { apiKey: key } : {}),
      });
      setPreview(result); setSelected(result.changes.filter(change => change.status === 'READY').map(change => change.id));
    } catch (issue) { setError(issue instanceof Error ? issue.message : 'AI preview could not complete. No draft changes applied.'); }
    finally { setKey(''); setBusy(false); }
  };
  const apply = async () => {
    if (!preview) return;
    setBusy(true); setError('');
    try {
      const current = await apiFetch<EntityArchitectureWorkspace>(`/api/entity-architectures/${workspace.entityId}`);
      if (current.updatedAt !== preview.updatedAt || current.currentVersionNo !== preview.version || current.status !== 'DRAFT') throw new Error('The architecture changed after analysis. Reload the saved draft and build a new preview.');
      const accepted = preview.changes.filter(change => change.status === 'READY' && selected.includes(change.id));
      const rules = accepted.flatMap(change => change.rule ? [{ ...change.rule, ...(change.rule.executionAction === 'MASK' ? { piiStatus: 'APPROVED' } : {}) }] : []);
      onApply(preview.mode, rules, accepted.flatMap(change => change.tablePlan ? [change.tablePlan] : []));
      onClose();
    } catch (issue) { setError(issue instanceof Error ? issue.message : 'Could not apply preview'); }
    finally { setBusy(false); }
  };
  return <Modal opened onClose={() => { if (!busy) { setKey(''); onClose(); } }} closeOnClickOutside={!busy} closeOnEscape={!busy} withCloseButton={!busy} title={<Group gap="xs"><IconSparkles size={20} /><Text fw={700}>AI architecture design</Text></Group>} size="xl">
    <Stack gap="md">
      <Text size="sm" c="dimmed">One design mode at a time. Preview validated recommendations, then apply selected changes to your draft. No data execution or publishing.</Text>
      <SegmentedControl fullWidth value={mode} disabled={busy} data={[{ value: 'MASK', label: 'PII masking' }, { value: 'SUBSET', label: 'Subset' }, { value: 'GENERATE', label: 'Generation' }]} onChange={value => { setMode(value as Mode); invalidate(); setRequirement(value === 'MASK' ? 'Identify PII fields and recommend compatible masking functions. Preserve linked business keys.' : value === 'GENERATE' ? 'Recommend fictional data generators compatible with each column. Preserve coordinated business identities.' : ''); }} />
      <MultiSelect label="Tables to analyze" description="Search applications, schemas and tables. Up to 6 tables / 60 columns per preview." searchable clearable hidePickedOptions maxValues={6} data={choices} value={tables} disabled={busy} onChange={values => { setTables(values); invalidate(); }} />
      <Textarea label="Data requirement" placeholder={mode === 'SUBSET' ? 'Example: Select rows where status is FAILED and created_at is on or after 2026-09-01. Use exact dates and literal values.' : 'Describe required semantics, formats and constraints.'} autosize minRows={2} maxRows={5} maxLength={3000} value={requirement} disabled={busy} onChange={event => { setRequirement(event.currentTarget.value); invalidate(); }} />
      {!preview ? <>
        <SimpleGrid cols={{ base: 1, sm: 2 }}>
          <Select label="AI connection" placeholder={modelsLoading ? 'Loading connections...' : 'Search providers and configured models'} searchable clearable disabled={busy || modelsLoading} value={connection} data={models.map(item => ({ value: item.id, label: item.label + (item.available ? '' : ' (unavailable)'), disabled: !item.available }))} onChange={value => {
            setConnection(value); setModelId(''); setKey(''); setConsent(false); invalidate();
          }} nothingFoundMessage="No supported connections found" />
          {option?.connectionMode === 'CONFIGURED' ? <Select label="AI model" placeholder="Search configured models" searchable value={modelId || null} data={option.models} disabled={busy} onChange={value => { setModelId(value || ''); setConsent(false); invalidate(); }} /> : <Autocomplete label="AI model" placeholder="Search suggestions or enter an exact model ID" data={option?.models || []} value={modelId} disabled={busy || !option} maxLength={160} onChange={value => { setModelId(value); setConsent(false); invalidate(); }} />}
        </SimpleGrid>
        {option ? <Text size="xs" c="dimmed">{option.reason} No automatic model fallback.</Text> : null}
        {option?.connectionMode === 'SESSION' ? <PasswordInput label="Session API key" description={`Used only with ${option.label.replace(' · session key', '')}. Not saved in architecture or browser storage; cleared after the request or when you change connections.`} autoComplete="off" value={key} disabled={busy} onChange={event => setKey(event.currentTarget.value)} /> : option ? <Text size="sm">Uses the selected server-configured connection. No session key required.</Text> : null}
        {option?.hosted ? <Checkbox checked={consent} disabled={busy} onChange={event => setConsent(event.currentTarget.checked)} label={`I allow the requirement, column metadata and aggregate profile signals to be sent to ${option.label}. Raw source values stay local.`} /> : option ? <Text size="xs" c="dimmed">This connection is configured as local. The model receives metadata and aggregate signals, never raw sampled values.</Text> : null}
      </> : null}
      {error ? <Alert color="red" withCloseButton onClose={() => setError('')}>{error}</Alert> : null}
      {busy ? <Group><Loader size="sm" /><Text size="sm">{preview ? 'Checking the draft version…' : 'Reading bounded local samples, designing rules and validating recommendations…'} No source records are being changed.</Text></Group> : null}
      {preview ? <>
        <Text size="xs" c="dimmed">Preview from {option?.label} / {modelId}</Text>
        <Stepper active={3} size="xs"><Stepper.Step label="Metadata" /><Stepper.Step label="Local profile" /><Stepper.Step label="AI + validation" /><Stepper.Step label="Review & apply" /></Stepper>
        <Group gap="xs"><Badge color="green">{preview.changes.filter(c => c.status === 'READY').length} ready</Badge><Badge color="orange">{preview.changes.filter(c => c.status === 'REVIEW').length} need review</Badge><Badge color="gray">{preview.changes.filter(c => c.status === 'PRESERVED').length} preserved</Badge></Group>
        <ScrollArea.Autosize mah={330}><Table striped highlightOnHover><Table.Thead><Table.Tr><Table.Th>Apply</Table.Th><Table.Th>Field / table</Table.Th><Table.Th>Proposal</Table.Th><Table.Th>Validation</Table.Th></Table.Tr></Table.Thead><Table.Tbody>{preview.changes.map(change => <Table.Tr key={change.id}>
          <Table.Td><Checkbox aria-label={`Apply ${change.table}.${change.column || 'criteria'}`} disabled={busy || change.status !== 'READY'} checked={selected.includes(change.id)} onChange={event => { const checked = event.currentTarget.checked; setSelected(current => checked ? [...current, change.id] : current.filter(id => id !== change.id)); }} /></Table.Td>
          <Table.Td><Text size="sm" fw={600}>{change.table}{change.column ? `.${change.column}` : ''}</Text></Table.Td>
          <Table.Td><Text size="sm">{change.rule ? [change.rule.maskFunction || change.rule.generator, change.rule.maskParam1 || change.rule.generatorParam1, change.rule.maskParam2 || change.rule.generatorParam2].filter(Boolean).join(' · ') : change.tablePlan?.criteria.map(c => `${c.column} ${c.operator} ${c.value || ''} ${c.secondValue || ''}`).join(' AND ') || '—'}</Text>{change.rule?.piiType ? <Badge size="xs">PII: {change.rule.piiType}</Badge> : null}</Table.Td>
          <Table.Td><Badge size="xs" color={change.status === 'READY' ? 'green' : change.status === 'REVIEW' ? 'orange' : 'gray'}>{change.status}</Badge><Text size="xs" c="dimmed">{change.message}</Text></Table.Td>
        </Table.Tr>)}</Table.Tbody></Table></ScrollArea.Autosize>
        <details><summary>Local evidence and limits</summary><Stack gap={5} mt="xs">{preview.evidence.map(c => <Text size="xs" key={c.id}>{c.table}.{c.column}: {c.dataType}, {c.sampled} sampled rows, {c.nulls} nulls, {c.distinct} observed distinct values{c.key ? ', linked/key column' : ''}{c.structured ? ', structured/unsupported' : ''}</Text>)}{preview.warnings.map(w => <Text size="xs" c="dimmed" key={w}>{w}</Text>)}</Stack></details>
        <Text size="xs" c="dimmed">Applying masking recommendations also approves their PII classification in this architecture draft. Items marked Review are not applied. Save draft and validate the execution plan separately.</Text>
      </> : null}
      <Group justify="space-between"><Button variant="subtle" disabled={busy} onClick={onClose}>Cancel</Button><Group>{preview ? <Button variant="default" disabled={busy} onClick={invalidate}>New preview</Button> : null}{preview ? <Button disabled={busy || !selected.length} onClick={() => void apply()}>Apply {selected.length} selected to draft</Button> : <Button leftSection={<IconSparkles size={16} />} disabled={busy || !option?.available || !modelId.trim() || (option?.connectionMode === 'SESSION' && !key.trim()) || (option?.hosted && !consent) || !tables.length || !requirement.trim()} onClick={() => void analyze()}>Analyze & preview</Button>}</Group></Group>
    </Stack>
  </Modal>;
}
