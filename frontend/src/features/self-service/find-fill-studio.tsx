'use client';

import { useEffect, useMemo, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { Alert, Badge, Button, Checkbox, FileInput, Group, NumberInput, Paper, ScrollArea, Select, SimpleGrid, Stack, Text, Textarea, TextInput, Title } from '@mantine/core';
import { IconArrowRight, IconDownload, IconLock, IconPlus, IconRefresh, IconSearch, IconSparkles, IconTrash } from '@tabler/icons-react';
import { apiFetch, apiFormPost, apiPost } from '@/lib/api';
import { usePermissions } from '@/lib/use-permissions';
import type { FileRuleReview } from '@/features/unstructured/types';

type Architecture = { entityId: number; name: string; status: string; tableCount: number; applicationCount: number };
type Environment = { id: number; name: string; active: boolean; maxEntitiesPerTask: number; maxReservationDays: number; connections: { applicationKey: string; dataSourceId: number; schemaName: string }[] };
type Field = { memberId: number; column: string; label: string };
type Condition = { memberId: number; column: string; operator: 'EQ' | 'NE'; value: string };
type Preview = { id: string; entityId: number; environmentId: number; requestedCount: number; availableCount: number; shortfall: number; matchingCount: number; alreadyReservedCount: number; status: string; coverage: string; reservationId: number | null; generationId: string | null; expiresAt?: string | null; nearMatches: NearMatch[] };
type NearMatch = { id: string; rootKey: Record<string, string | number>; matchedConditions: number; totalConditions: number; unmetCriteria: string[] };
type CandidateRecord = { memberId: number; applicationId: string; tableName: string; key: Record<string, string | number>; reviewedValues: Record<string, string> };
type CandidateDetails = { candidateId: string; rootKey: Record<string, string | number>; records: CandidateRecord[] };
type CandidateBinding = { applicationId: string; table: string; column: string };
type IndexStatus = { snapshotId: string | null; entityId: number; environmentId: number; rootCount: number; rowCount: number; refreshedAt: string | null; current: boolean };
type Adjustment = { id: string; previewId: string; candidateId: string; flowId: string; runId: string; status: string; count: number };
type ProposedAdjustment = { candidateId: string; rootKey: Record<string, string | number>; flowId: string; inputs: Record<string, string | number | boolean>; reason: string };
type Fulfillment = { id: string; status: string; initialAvailable: number; available: number; remaining: number; proposals: ProposedAdjustment[]; selectedCandidateIds: string[]; generateRemaining: boolean; nextAdjustment: number; currentPreviewId: string | null; activeRunId: string | null; generationId: string | null; finalPreviewId: string | null; reservationId: number | null; message: string; request: { count: number; scenario: string } };
type FlowDetail = LinkedFlow & { definition: { inputs: Record<string, string | number | boolean | null>; candidateBindings?: Record<string, CandidateBinding> } };
type FlowRun = { id: string; status: string; message?: string; completedRecords?: number; outputAvailable?: boolean };
type TopUp = { id: string; previewId: string; plannedEntities: number; status: string; message: string; steps: { capsuleId: number; versionNo: number; previewRunId: number; executionRunId: number | null; status: string; message: string }[] };
type MaskProfile = { id: number; name: string; status: string; versionNo: number };
type MaskJob = { id: number; status: string; stage: string; progress: number; originalFilename: string; findingsCount: number; message?: string; errorMessage?: string };
type Suggestion = { entityId: number; count: number | null; conditions: Condition[]; minimumMatchingRows: Record<number, number>; unresolved: string[]; explanation: string };
type LinkedFlow = { id: string; name: string; description?: string; kind: string; entityId: number | null; status: string; version: number; publishedVersion: number | null };

const BASE = '/api/self-service/find-fill';
const errorText = (error: unknown) => error instanceof Error ? error.message : 'The request could not be completed.';

export function FindFillStudio({ onOpenGeneration }: { onOpenGeneration: (id: string) => void }) {
  const { can, isAdmin } = usePermissions();
  const architectures = useQuery({ queryKey: ['find-fill-architectures'], queryFn: () => apiFetch<Architecture[]>('/api/self-service/architecture-generation/architectures') });
  const environments = useQuery({ queryKey: ['find-fill-environments'], queryFn: () => apiFetch<Environment[]>('/api/environments') });
  const history = useQuery({ queryKey: ['find-fill-history'], queryFn: () => apiFetch<Preview[]>(BASE) });
  const [entityId, setEntityId] = useState<string | null>(null);
  const [environmentId, setEnvironmentId] = useState<string | null>(null);
  const [count, setCount] = useState<number | string>(10);
  const [holdHours, setHoldHours] = useState<number | string>(72);
  const [scenario, setScenario] = useState('Find matching customers for QA testing');
  const [provider, setProvider] = useState<string | null>(null);
  const [modelId, setModelId] = useState('openai/gpt-oss-20b');
  const [apiKey, setApiKey] = useState('');
  const [hostedConsent, setHostedConsent] = useState(false);
  const [suggestion, setSuggestion] = useState<Suggestion | null>(null);
  const [unresolved, setUnresolved] = useState<string[]>([]);
  const [unresolvedAcknowledged, setUnresolvedAcknowledged] = useState(false);
  const [conditions, setConditions] = useState<Condition[]>([]);
  const [minimum, setMinimum] = useState<Record<number, number>>({});
  const [preview, setPreview] = useState<Preview | null>(null);
  const [topUp, setTopUp] = useState<TopUp | null>(null);
  const [busy, setBusy] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [maskProfileId, setMaskProfileId] = useState<string | null>(null);
  const [maskFile, setMaskFile] = useState<File | null>(null);
  const [maskReview, setMaskReview] = useState<{ value: FileRuleReview; file: File; profileId: string } | null>(null);
  const [maskApprovedRules, setMaskApprovedRules] = useState<number[]>([]);
  const [maskJobId, setMaskJobId] = useState<number | null>(null);
  const [maskBusy, setMaskBusy] = useState(false);
  const [maskError, setMaskError] = useState<string | null>(null);
  const [adjustmentFlowId, setAdjustmentFlowId] = useState<string | null>(null);
  const [adjustmentCandidateId, setAdjustmentCandidateId] = useState<string | null>(null);
  const [adjustmentInputs, setAdjustmentInputs] = useState<Record<string, string | number | boolean | null>>({});
  const [candidateSelections, setCandidateSelections] = useState<Record<string, string>>({});
  const [adjustment, setAdjustment] = useState<Adjustment | null>(null);
  const [fulfillment, setFulfillment] = useState<Fulfillment | null>(null);
  const [fulfillmentFlowId, setFulfillmentFlowId] = useState<string | null>(null);
  const [plannedCandidates, setPlannedCandidates] = useState<string[]>([]);
  const [generateRemaining, setGenerateRemaining] = useState(true);
  const fields = useQuery({ queryKey: ['find-fill-fields', entityId], queryFn: () => apiFetch<Field[]>(`${BASE}/fields/${entityId}`), enabled: Boolean(entityId) });
  const qaIndex = useQuery({ queryKey: ['find-fill-index', entityId, environmentId], queryFn: () => apiFetch<IndexStatus>(`${BASE}/index/${entityId}/${environmentId}`), enabled: Boolean(entityId && environmentId) });
  const flows = useQuery({ queryKey: ['find-fill-linked-flows', preview?.entityId], queryFn: () => apiFetch<LinkedFlow[]>('/api/api-flows'), enabled: Boolean(preview && preview.shortfall > 0 && can('datascope.read')) });
  const flowDetail = useQuery({ queryKey: ['find-fill-flow', adjustmentFlowId], queryFn: () => apiFetch<FlowDetail>(`/api/api-flows/${adjustmentFlowId}`), enabled: Boolean(adjustmentFlowId) });
  const candidateDetail = useQuery({ queryKey: ['find-fill-candidate', preview?.id, adjustmentCandidateId], queryFn: () => apiFetch<CandidateDetails>(`${BASE}/${preview?.id}/candidates/${adjustmentCandidateId}`), enabled: Boolean(preview?.id && adjustmentCandidateId) });
  const adjustmentRun = useQuery({ queryKey: ['find-fill-adjustment-run', adjustment?.runId], queryFn: () => apiFetch<FlowRun>(`/api/api-flows/runs/${adjustment?.runId}`), enabled: Boolean(adjustment?.runId), refetchInterval: (query) => ['RUNNING', 'APPROVED', 'PENDING_APPROVAL'].includes((query.state.data as FlowRun | undefined)?.status || '') ? 2000 : false });
  const fulfillmentRun = useQuery({ queryKey: ['find-fill-fulfillment-run', fulfillment?.activeRunId], queryFn: () => apiFetch<FlowRun>(`/api/api-flows/runs/${fulfillment?.activeRunId}`), enabled: Boolean(fulfillment?.activeRunId), refetchInterval: (query) => ['RUNNING', 'APPROVED', 'PENDING_APPROVAL'].includes((query.state.data as FlowRun | undefined)?.status || '') ? 2000 : false });
  const fulfillmentHistory = useQuery({ queryKey: ['find-fill-fulfillment-history'], queryFn: () => apiFetch<Fulfillment[]>(`${BASE}/fulfillments`) });
  const maskProfiles = useQuery({ queryKey: ['find-fill-mask-profiles'], queryFn: () => apiFetch<MaskProfile[]>('/api/unstructured/profiles'), enabled: can('unstructured.read') });
  const maskJob = useQuery({ queryKey: ['find-fill-mask-job', maskJobId], queryFn: () => apiFetch<MaskJob>(`/api/unstructured/jobs/${maskJobId}`), enabled: Boolean(maskJobId), refetchInterval: (query) => ['QUEUED', 'RUNNING'].includes((query.state.data as MaskJob | undefined)?.status || '') ? 2000 : false });
  const fieldOptions = useMemo(() => (fields.data || []).map((field) => ({ value: `${field.memberId}:${field.column}`, label: `${field.label} · ${field.column}` })), [fields.data]);
  const selectedEnvironment = environments.data?.find((item) => String(item.id) === environmentId);
  const linkedFlows = (flows.data || []).filter((flow) => flow.entityId === preview?.entityId && flow.kind === 'GENERATE' && flow.status === 'PUBLISHED' && flow.version === flow.publishedVersion);
  const selectedCandidate = (preview?.nearMatches || []).find((item) => item.id === adjustmentCandidateId);
  const declaredInputs = flowDetail.data?.definition?.inputs || {};
  const candidateBindings = flowDetail.data?.definition?.candidateBindings || {};
  const boundOptions = (binding: CandidateBinding) => Array.from(new Set((candidateDetail.data?.records || [])
    .filter((record) => record.applicationId === binding.applicationId && record.tableName === binding.table)
    .flatMap((record) => Object.entries(record.key).filter(([column]) => canonical(column) === canonical(binding.column)).map(([, value]) => String(value)))));
  const boundValue = (name: string, binding: CandidateBinding) => {
    const options = boundOptions(binding);
    return options.includes(candidateSelections[name]) ? candidateSelections[name] : options.length === 1 ? options[0] : null;
  };
  const bindingNames = new Set<string>();
  if ('environmentId' in declaredInputs) bindingNames.add('environmentId');
  if (selectedCandidate) for (const key of Object.keys(selectedCandidate.rootKey)) {
    const name = Object.keys(declaredInputs).find((input) => canonical(input) === canonical(key))
      || (Object.keys(selectedCandidate.rootKey).length === 1 && 'id' in declaredInputs ? 'id' : undefined);
    if (name) bindingNames.add(name);
  }
  Object.keys(candidateBindings).forEach((name) => bindingNames.add(name));
  const unboundIdInputs = Object.keys(declaredInputs).filter((name) => name.endsWith('Id') && !bindingNames.has(name));
  const flowCanBind = Boolean(selectedCandidate && 'environmentId' in declaredInputs
    && Object.keys(selectedCandidate.rootKey).every((key) => Object.keys(declaredInputs).some((input) => canonical(input) === canonical(key))
      || (Object.keys(selectedCandidate.rootKey).length === 1 && 'id' in declaredInputs))
    && !unboundIdInputs.length && Object.entries(candidateBindings).every(([name, binding]) => name in declaredInputs && Boolean(boundValue(name, binding))));

  useEffect(() => {
    if (!flowDetail.data || !selectedCandidate || !preview) return;
    const next = { ...flowDetail.data.definition.inputs };
    if ('environmentId' in next) next.environmentId = preview.environmentId;
    for (const [key, value] of Object.entries(selectedCandidate.rootKey)) {
      const name = Object.keys(next).find((input) => canonical(input) === canonical(key))
        || (Object.keys(selectedCandidate.rootKey).length === 1 && 'id' in next ? 'id' : undefined);
      if (name) next[name] = typeof next[name] === 'string' ? String(value) : value;
    }
    setAdjustmentInputs(next);
  }, [flowDetail.data, selectedCandidate?.id, preview?.id]);

  useEffect(() => { setCandidateSelections({}); }, [selectedCandidate?.id, adjustmentFlowId, preview?.id]);

  const interpret = async () => {
    setError(null); setBusy('interpret'); setSuggestion(null);
    try {
      setSuggestion(await apiPost<Suggestion>(`${BASE}/interpret`, {
        requirement: scenario.trim(), entityId: entityId ? Number(entityId) : null,
        providerId: provider, modelId, apiKey, hostedConsent,
      }));
    } catch (failure) { setError(errorText(failure)); }
    finally { setApiKey(''); setBusy(null); }
  };

  const applySuggestion = () => {
    if (!suggestion) return;
    setEntityId(String(suggestion.entityId));
    setCount(suggestion.count ?? '');
    setConditions(suggestion.conditions);
    setMinimum(suggestion.minimumMatchingRows);
    setUnresolved(suggestion.unresolved);
    setUnresolvedAcknowledged(false);
    setPreview(null);
    setSuggestion(null);
  };

  const search = async () => {
    setError(null); setBusy('search'); setPreview(null); setTopUp(null); setAdjustment(null); setFulfillment(null);
    try {
      const result = await apiPost<Preview>(`${BASE}/search`, {
        entityId: Number(entityId), environmentId: Number(environmentId), count: Number(count),
        holdHours: Number(holdHours), scenario: scenario.trim(),
        selection: { conditions: conditions.filter((item) => item.value.trim()).map((item) => ({ ...item, value: item.value.trim() })), minimumMatchingRows: minimum },
      });
      setPreview(result); void history.refetch();
    } catch (failure) { setError(errorText(failure)); }
    finally { setBusy(null); }
  };

  const refreshQaIndex = async () => {
    if (!entityId || !environmentId) return;
    setError(null); setBusy('refresh-index');
    try {
      await apiPost<IndexStatus>(`${BASE}/index/${entityId}/${environmentId}/refresh`, {});
      setPreview(null);
      await qaIndex.refetch();
    } catch (failure) { setError(errorText(failure)); }
    finally { setBusy(null); }
  };

  const installDemo = async () => {
    setError(null); setBusy('install-demo');
    try {
      const demo = await apiPost<{ entityId: number; environmentId: number; statusFieldMemberId: number; suggestedCount: number }>(
        '/api/api-flows/demo/architecture/find-fill', {});
      await Promise.all([architectures.refetch(), environments.refetch()]);
      setEntityId(String(demo.entityId));
      setEnvironmentId(String(demo.environmentId));
      setScenario(`Find ${demo.suggestedCount} active cards in the fictional banking QA environment`);
      setCount(demo.suggestedCount);
      setConditions([{ memberId: demo.statusFieldMemberId, column: 'status', operator: 'EQ', value: 'ACTIVE' }]);
      setPreview(null);
    } catch (failure) { setError(errorText(failure)); }
    finally { setBusy(null); }
  };

  const act = async (action: 'reserve' | 'release' | 'extend' | 'generation') => {
    if (!preview) return;
    setError(null); setBusy(action);
    try {
      if (action === 'generation') {
        const result = await apiPost<{ generationId: string }>(`${BASE}/${preview.id}/generation`, {});
        setPreview({ ...preview, generationId: result.generationId });
        onOpenGeneration(result.generationId);
      } else {
        setPreview(await apiPost<Preview>(`${BASE}/${preview.id}/${action}`,
          action === 'extend' ? { hours: Number(holdHours) } : {}));
      }
      void history.refetch();
    } catch (failure) { setError(errorText(failure)); }
    finally { setBusy(null); }
  };

  const open = async (id: string) => {
    setError(null);
    try {
      setPreview(await apiFetch<Preview>(`${BASE}/${id}`));
      try { setTopUp(await apiFetch<TopUp>(`${BASE}/${id}/top-up`)); }
      catch { setTopUp(null); }
      try { setAdjustment(await apiFetch<Adjustment>(`${BASE}/${id}/adjustment`)); }
      catch { setAdjustment(null); }
    }
    catch (failure) { setError(errorText(failure)); }
  };

  const golden = async (execute: boolean) => {
    if (!preview) return;
    setError(null); setBusy(execute ? 'top-up-run' : 'top-up-plan');
    try { setTopUp(await apiPost<TopUp>(`${BASE}/${preview.id}/top-up${execute ? '/execute' : ''}`, {})); }
    catch (failure) { setError(errorText(failure)); }
    finally { setBusy(null); }
  };

  const requestAdjustment = async () => {
    if (!preview || !adjustmentCandidateId || !adjustmentFlowId || !flowCanBind) return;
    setError(null); setBusy('adjustment');
    try {
      const created = await apiPost<Adjustment>(`${BASE}/${preview.id}/adjustment`, {
        candidateId: adjustmentCandidateId, flowId: adjustmentFlowId,
        inputs: { ...adjustmentInputs, ...Object.fromEntries(Object.entries(candidateBindings)
          .map(([name, binding]) => [name, boundValue(name, binding)])) },
      });
      setAdjustment(created);
    } catch (failure) { setError(errorText(failure)); }
    finally { setBusy(null); }
  };

  const buildFulfillment = async () => {
    if (!preview) return;
    setError(null); setBusy('fulfillment-create');
    try {
      const plan = await apiPost<Fulfillment>(`${BASE}/fulfillments`, { previewId: preview.id, adjustmentFlowId: fulfillmentFlowId });
      setFulfillment(plan); setPlannedCandidates(plan.proposals.map((item) => item.candidateId));
      setGenerateRemaining(true); void fulfillmentHistory.refetch();
    } catch (failure) { setError(errorText(failure)); }
    finally { setBusy(null); }
  };

  const reviewFulfillment = async () => {
    if (!fulfillment) return;
    setError(null); setBusy('fulfillment-review');
    try {
      const plan = await apiPost<Fulfillment>(`${BASE}/fulfillments/${fulfillment.id}/review`, {
        selectedCandidateIds: plannedCandidates, generateRemaining,
      });
      setFulfillment(plan); void fulfillmentHistory.refetch();
    } catch (failure) { setError(errorText(failure)); }
    finally { setBusy(null); }
  };

  const advanceFulfillment = async () => {
    if (!fulfillment) return;
    setError(null); setBusy('fulfillment-advance');
    try {
      setFulfillment(await apiPost<Fulfillment>(`${BASE}/fulfillments/${fulfillment.id}/advance`, {}));
      void fulfillmentHistory.refetch();
    } catch (failure) { setError(errorText(failure)); }
    finally { setBusy(null); }
  };

  const advanceFulfillmentRun = async (action: 'approve' | 'launch') => {
    if (!fulfillment?.activeRunId) return;
    setError(null); setBusy(`fulfillment-${action}`);
    try {
      await apiPost<FlowRun>(`/api/api-flows/runs/${fulfillment.activeRunId}/${action}`, {});
      await fulfillmentRun.refetch();
    } catch (failure) { setError(errorText(failure)); }
    finally { setBusy(null); }
  };

  const openFulfillment = async (id: string) => {
    setError(null); setBusy('fulfillment-open');
    try {
      const plan = await apiFetch<Fulfillment>(`${BASE}/fulfillments/${id}`);
      setFulfillment(plan);
      setPlannedCandidates(plan.status === 'DRAFT' ? plan.proposals.map((item) => item.candidateId) : plan.selectedCandidateIds);
      setGenerateRemaining(plan.generateRemaining);
      if (plan.currentPreviewId) setPreview(await apiFetch<Preview>(`${BASE}/${plan.currentPreviewId}`));
    } catch (failure) { setError(errorText(failure)); }
    finally { setBusy(null); }
  };

  const advanceAdjustment = async (action: 'approve' | 'launch') => {
    if (!adjustment) return;
    setError(null); setBusy(`adjustment-${action}`);
    try {
      await apiPost<FlowRun>(`/api/api-flows/runs/${adjustment.runId}/${action}`, {});
      await adjustmentRun.refetch();
    } catch (failure) { setError(errorText(failure)); }
    finally { setBusy(null); }
  };

  const maskFileNow = async () => {
    if (!maskFile || !maskProfileId || maskReview?.file !== maskFile || maskReview.profileId !== maskProfileId
      || maskApprovedRules.length !== maskReview.value.rules.length) return;
    setMaskError(null); setMaskBusy(true);
    try {
      const form = new FormData(); form.append('file', maskFile); form.append('profileId', maskProfileId);
      form.append('reviewId', maskReview.value.id); form.append('approvedRules', maskApprovedRules.join(','));
      const job = await apiFormPost<MaskJob>('/api/unstructured/jobs', form);
      setMaskJobId(job.id); setMaskFile(null); setMaskReview(null); setMaskApprovedRules([]);
    } catch (failure) { setMaskError(errorText(failure)); }
    finally { setMaskBusy(false); }
  };
  const reviewMaskFile = async () => {
    if (!maskFile || !maskProfileId) return;
    setMaskError(null); setMaskBusy(true); setMaskReview(null); setMaskApprovedRules([]);
    try {
      const form = new FormData(); form.append('file', maskFile); form.append('profileId', maskProfileId);
      const value = await apiFormPost<FileRuleReview>('/api/unstructured/reviews', form);
      setMaskReview({ value, file: maskFile, profileId: maskProfileId });
    } catch (failure) { setMaskError(errorText(failure)); }
    finally { setMaskBusy(false); }
  };

  return <Stack gap="md" maw={1220}>
    <Paper withBorder radius="lg" p="lg">
      <Group justify="space-between" align="flex-start"><div><Text fw={850} size="lg">Ask for test data in one line</Text><Text size="sm" c="dimmed">An AI assistant can suggest a published architecture, count and reviewed business criteria. You confirm them before any search or write.</Text></div><Badge variant="light">Optional AI assistant</Badge></Group>
      <Textarea label="QA requirement" mt="md" autosize minRows={2} maxRows={4} value={scenario} onChange={(event) => { setScenario(event.currentTarget.value); setSuggestion(null); }} placeholder="Find 50 customers in NY with at least 2 active accounts" />
      <SimpleGrid cols={{ base: 1, md: 3 }} mt="md">
        <Select label="Model provider" placeholder="Choose provider" data={[{ value: 'groq', label: 'Groq' }, { value: 'openai', label: 'OpenAI' }]} value={provider} onChange={(value) => { setProvider(value); setModelId(value === 'openai' ? 'gpt-4.1-mini' : 'openai/gpt-oss-20b'); setSuggestion(null); }} />
        <TextInput label="Model ID" placeholder="Provider model ID" value={modelId} onChange={(event) => setModelId(event.currentTarget.value)} />
        <TextInput label="Session API key" type="password" autoComplete="off" value={apiKey} onChange={(event) => setApiKey(event.currentTarget.value)} placeholder="Used once, then cleared" />
      </SimpleGrid>
      <Group justify="space-between" mt="md"><Checkbox label="I agree to send this requirement and reviewed field names to the selected hosted model" checked={hostedConsent} onChange={(event) => setHostedConsent(event.currentTarget.checked)} /><Button variant="light" leftSection={<IconSparkles size={16} />} loading={busy === 'interpret'} disabled={!provider || !apiKey || !hostedConsent || scenario.trim().length < 12} onClick={() => void interpret()}>Suggest search criteria</Button></Group>
      {suggestion ? <Alert color="blue" mt="md" title="Review AI suggestions before searching">
        <Text size="sm">Architecture #{suggestion.entityId} · {suggestion.count ?? 'Count needs input'} records · {suggestion.conditions.length} conditions</Text>
        {suggestion.explanation ? <Text size="sm" mt={4}>{suggestion.explanation}</Text> : null}
        {suggestion.unresolved.length ? <Text size="sm" mt={4}>Needs your input: {suggestion.unresolved.join('; ')}</Text> : null}
        <Button size="xs" mt="sm" onClick={applySuggestion}>Apply to form for review</Button>
      </Alert> : null}
    </Paper>
    <Paper withBorder radius="lg" p="lg">
      <Group justify="space-between" align="flex-start" mb="md">
        <div><Title order={2}>Find data already in QA</Title><Text size="sm" c="dimmed">Search a registered test environment by reviewed business fields. Review the connected records before holding them.</Text></div>
        <Group gap="xs"><Badge variant="light" color="teal">Find → reserve → fill shortfall</Badge>
          {isAdmin ? <Button size="xs" variant="light" loading={busy === 'install-demo'} onClick={() => void installDemo()}>Install fictional QA demo</Button> : null}
        </Group>
      </Group>
      <SimpleGrid cols={{ base: 1, md: 2 }}>
        <Select searchable label="Entity Architecture" placeholder="Search published architectures" data={(architectures.data || []).map((item) => ({ value: String(item.entityId), label: `${item.name} · ${item.applicationCount} apps` }))} value={entityId} onChange={(value) => { setEntityId(value); setConditions([]); setMinimum({}); setUnresolved([]); setUnresolvedAcknowledged(false); setPreview(null); }} />
        <Select searchable label="QA environment" placeholder="Search registered environments" data={(environments.data || []).filter((item) => item.active).map((item) => ({ value: String(item.id), label: item.name }))} value={environmentId} onChange={(value) => { setEnvironmentId(value); setPreview(null); }} />
      </SimpleGrid>
      {selectedEnvironment ? <Text size="xs" c="dimmed" mt={6}>{selectedEnvironment.connections.length} application routes · max {selectedEnvironment.maxEntitiesPerTask} entities · hold up to {selectedEnvironment.maxReservationDays} days</Text> : null}
      {entityId && environmentId ? <Group justify="space-between" align="center" mt="sm">
        <Text size="xs" c="dimmed">{qaIndex.data?.current
          ? `QA search snapshot · ${qaIndex.data.rootCount} connected roots · refreshed ${new Date(qaIndex.data.refreshedAt!).toLocaleString()}`
          : 'No current QA snapshot. Search reads the live target within its bounded limit.'}</Text>
        {can('datascope.manage') ? <Button size="compact-sm" variant="subtle" leftSection={<IconRefresh size={14} />} loading={busy === 'refresh-index'} onClick={() => void refreshQaIndex()}>Refresh QA index</Button> : null}
      </Group> : null}
      <SimpleGrid cols={{ base: 1, sm: 2 }} mt="md">
        <NumberInput label="Entities needed" min={1} max={1000} value={count} onChange={setCount} />
        <NumberInput label="Hold for hours" min={1} max={(selectedEnvironment?.maxReservationDays || 7) * 24} value={holdHours} onChange={setHoldHours} />
      </SimpleGrid>
    </Paper>

    <Paper withBorder radius="lg" p="lg">
      <Group justify="space-between"><div><Text fw={800}>Business criteria</Text><Text size="sm" c="dimmed">Only steward-reviewed non-PII columns are searchable. Related-table conditions can require several matching rows.</Text></div><Button variant="light" leftSection={<IconPlus size={15} />} disabled={!fieldOptions.length || conditions.length >= 30} onClick={() => { const first = fields.data?.[0]; if (first) setConditions((items) => [...items, { memberId: first.memberId, column: first.column, operator: 'EQ', value: '' }]); }}>Add condition</Button></Group>
      {!fieldOptions.length ? <Alert color="blue" mt="md" title="No reviewed parameters">An Entity Architecture owner can review and configure safe business fields in the parameter index. You can still search without conditions.</Alert> : null}
      <Stack gap="xs" mt="md">
        {conditions.map((item, index) => <SimpleGrid key={index} cols={{ base: 1, md: 4 }}>
          <Select searchable aria-label={`Field ${index + 1}`} data={fieldOptions} value={`${item.memberId}:${item.column}`} onChange={(value) => { const field = fields.data?.find((entry) => `${entry.memberId}:${entry.column}` === value); if (field) setConditions((items) => items.map((entry, i) => i === index ? { ...entry, memberId: field.memberId, column: field.column } : entry)); }} />
          <Select aria-label={`Operator ${index + 1}`} data={[{ value: 'EQ', label: 'Equals' }, { value: 'NE', label: 'Does not equal' }]} value={item.operator} onChange={(value) => setConditions((items) => items.map((entry, i) => i === index ? { ...entry, operator: value === 'NE' ? 'NE' : 'EQ' } : entry))} />
          <TextInput aria-label={`Value ${index + 1}`} value={item.value} onChange={(event) => setConditions((items) => items.map((entry, i) => i === index ? { ...entry, value: event.currentTarget.value } : entry))} placeholder="Value" />
          <Group wrap="nowrap"><NumberInput aria-label={`Minimum related rows ${index + 1}`} min={1} max={500} value={minimum[item.memberId] || 1} onChange={(value) => setMinimum((current) => ({ ...current, [item.memberId]: Number(value) || 1 }))} flex={1} /><Button variant="subtle" color="red" aria-label={`Remove condition ${index + 1}`} onClick={() => setConditions((items) => items.filter((_, i) => i !== index))}><IconTrash size={16} /></Button></Group>
        </SimpleGrid>)}
      </Stack>
      {unresolved.length ? <Alert color="yellow" mt="md" title="Parts of the requirement were not mapped">
        <Text size="sm">{unresolved.join('; ')}</Text>
        <Checkbox mt="sm" label="I reviewed these gaps and accept that the search may be broader than the original request" checked={unresolvedAcknowledged} onChange={(event) => setUnresolvedAcknowledged(event.currentTarget.checked)} />
      </Alert> : null}
      <Group justify="flex-end" mt="lg"><Button leftSection={<IconSearch size={17} />} loading={busy === 'search'} disabled={!entityId || !environmentId || !scenario.trim() || Number(count) < 1 || Number(holdHours) < 1 || conditions.some((item) => !item.value.trim()) || (unresolved.length > 0 && !unresolvedAcknowledged)} onClick={() => void search()}>Search QA records</Button></Group>
    </Paper>

    {error ? <Alert color="red" title="Request needs attention" withCloseButton onClose={() => setError(null)}>{error}</Alert> : null}
    {preview ? <Paper withBorder radius="lg" p="lg">
      <Group justify="space-between"><div><Text fw={850} size="lg">Review the result</Text><Text size="xs" c="dimmed">Search {preview.id.slice(0, 8)} · {preview.coverage}</Text></div><Badge color={preview.status === 'RESERVED' ? 'green' : preview.status === 'RELEASED' ? 'gray' : 'blue'}>{preview.status}</Badge></Group>
      <SimpleGrid cols={{ base: 2, sm: 4 }} mt="md">
        <Result value={preview.requestedCount} label="Needed" />
        <Result value={preview.availableCount} label="Available to hold" />
        <Result value={preview.alreadyReservedCount} label="Held by others" />
        <Result value={preview.shortfall} label="Still needed" />
      </SimpleGrid>
      <Paper withBorder radius="md" p="md" mt="md">
        <Group justify="space-between" align="flex-start"><div><Text fw={800}>Fulfill this QA request</Text><Text size="sm" c="dimmed">One reviewed plan finds current data, adjusts eligible near matches, generates only the gap that still exists, then reserves the complete result.</Text></div><Badge variant="light" color="teal">Live count before each step</Badge></Group>
        {!fulfillment ? <>
          {preview.shortfall > 0 ? <Select searchable clearable mt="sm" label="Approved adjustment flow (optional)" description="Choose a linked flow to propose exact near-match changes. Leave empty to generate the missing records." placeholder="Search published flows" data={linkedFlows.map((flow) => ({ value: flow.id, label: `${flow.name} · v${flow.version}` }))} value={fulfillmentFlowId} onChange={setFulfillmentFlowId} /> : null}
          <Group justify="flex-end" mt="sm"><Button loading={busy === 'fulfillment-create'} onClick={() => void buildFulfillment()}>Build one fulfillment plan</Button></Group>
        </> : <Stack gap="sm" mt="sm">
          <Group gap="xs"><Badge color={fulfillment.status === 'COMPLETED' ? 'green' : ['NEEDS_ATTENTION', 'INCOMPLETE'].includes(fulfillment.status) ? 'red' : 'blue'}>{fulfillment.status.replaceAll('_', ' ')}</Badge><Text size="sm">{fulfillment.available} available · {fulfillment.remaining} still needed of {fulfillment.request.count}</Text></Group>
          <Text size="sm">{fulfillment.message}</Text>
          {fulfillment.status === 'DRAFT' ? <>
            {fulfillment.proposals.length ? <Stack gap={5}><Text size="sm" fw={700}>Proposed application adjustments</Text>{fulfillment.proposals.map((proposal) => <Checkbox key={proposal.candidateId} checked={plannedCandidates.includes(proposal.candidateId)} onChange={(event) => setPlannedCandidates((current) => event.currentTarget.checked ? [...current, proposal.candidateId] : current.filter((id) => id !== proposal.candidateId))} label={`${Object.entries(proposal.rootKey).map(([key, value]) => `${key} ${value}`).join(' · ')} · ${proposal.reason} · ${Object.entries(proposal.inputs).map(([key, value]) => `${key}=${value}`).join(', ')}`} />)}</Stack> : <Text size="sm" c="dimmed">No unambiguous adjustment was proposed. You can still use the separate manual adjustment option below.</Text>}
            {fulfillment.remaining > 0 ? <Checkbox label="Generate only the gap left after adjustments" checked={generateRemaining} onChange={(event) => setGenerateRemaining(event.currentTarget.checked)} /> : null}
            <Group justify="flex-end"><Button loading={busy === 'fulfillment-review'} onClick={() => void reviewFulfillment()}>Accept reviewed plan</Button></Group>
          </> : null}
          {fulfillment.activeRunId ? <Paper withBorder p="sm"><Text size="sm" fw={700}>Application adjustment · {fulfillmentRun.data?.status || 'Checking run'}</Text><Group gap="xs" mt="xs">
            {fulfillmentRun.data?.status === 'PENDING_APPROVAL' && can('provision.approve') ? <Button size="sm" loading={busy === 'fulfillment-approve'} onClick={() => void advanceFulfillmentRun('approve')}>Approve frozen run</Button> : null}
            {fulfillmentRun.data?.status === 'APPROVED' ? <Button size="sm" loading={busy === 'fulfillment-launch'} onClick={() => void advanceFulfillmentRun('launch')}>Launch approved run</Button> : null}
            <Button component="a" href={`/flow-studio?flowId=${encodeURIComponent(fulfillment.proposals.find((item) => item.candidateId === fulfillment.selectedCandidateIds[fulfillment.nextAdjustment])?.flowId || '')}`} size="sm" variant="subtle">Inspect flow and run</Button>
          </Group></Paper> : null}
          {fulfillment.generationId ? <Button size="sm" variant="light" onClick={() => onOpenGeneration(fulfillment.generationId!)}>Review generation design and run</Button> : null}
          {fulfillment.status === 'COMPLETED' && fulfillment.finalPreviewId ? <Button component="a" href={`${BASE}/${fulfillment.finalPreviewId}/manifest.csv`} leftSection={<IconDownload size={15} />}>Download reserved record manifest</Button> : null}
          {!['DRAFT', 'COMPLETED', 'NEEDS_ATTENTION', 'INCOMPLETE'].includes(fulfillment.status) ? <Group justify="flex-end"><Button variant="light" loading={busy === 'fulfillment-advance'} onClick={() => void advanceFulfillment()}>{fulfillment.activeRunId || fulfillment.generationId ? 'Check run and continue' : 'Continue fulfillment'}</Button></Group> : null}
        </Stack>}
      </Paper>
      <details style={{ marginTop: 16 }}><summary style={{ cursor: 'pointer', fontWeight: 650 }}>Individual reserve, adjust, generate and golden-copy actions</summary>
      <Group mt="lg" gap="sm">
        {preview.status === 'PREVIEW' && preview.availableCount > 0 ? <Button leftSection={<IconLock size={16} />} loading={busy === 'reserve'} onClick={() => void act('reserve')}>Reserve {preview.availableCount} connected entities</Button> : null}
        {preview.status === 'RESERVED' ? <Button variant="light" color="gray" loading={busy === 'release'} onClick={() => void act('release')}>Release reservation #{preview.reservationId}</Button> : null}
        {preview.status === 'RESERVED' ? <Button variant="light" loading={busy === 'extend'} onClick={() => void act('extend')}>Extend hold to {holdHours} hours from now</Button> : null}
        {preview.status === 'RESERVED' && preview.expiresAt ? <Text size="sm" c="dimmed">Held until {new Date(preview.expiresAt).toLocaleString()}</Text> : null}
        {preview.reservationId ? <Button component="a" href={`${BASE}/${preview.id}/manifest.csv`} variant="light" leftSection={<IconDownload size={16} />}>Download record IDs</Button> : null}
        {preview.shortfall > 0 ? <Button variant="light" leftSection={<IconSparkles size={16} />} loading={busy === 'generation'} onClick={() => preview.generationId ? onOpenGeneration(preview.generationId) : void act('generation')}>{preview.generationId ? 'Review generation proposal' : `Propose generation for ${preview.shortfall}`}</Button> : null}
        {preview.shortfall > 0 && can('datascope.manage') && !topUp ? <Button variant="light" leftSection={<IconRefresh size={16} />} loading={busy === 'top-up-plan'} onClick={() => void golden(false)}>Preview masked golden-copy top-up</Button> : null}
      </Group>
      {preview.shortfall > 0 ? <Text size="sm" c="dimmed" mt="sm">Generation remains a separate reviewed plan. It will not launch or change QA data from this search.</Text> : null}
      {preview.shortfall > 0 ? <Paper withBorder radius="md" p="md" mt="md">
        <Text fw={750} size="sm">Adjust a near match through an approved application flow</Text>
        <Text size="xs" c="dimmed" mb="sm">Choose an unreserved record and a published flow linked to this architecture. The flow must accept the QA environment and record key as inputs. Review the remaining inputs before requesting approval.</Text>
        {preview.nearMatches?.length ? <SimpleGrid cols={{ base: 1, md: 2 }}>
          <Select searchable label="Near-match record" placeholder="Choose a record to adjust" data={preview.nearMatches.map((item) => ({ value: item.id, label: `${Object.entries(item.rootKey).map(([key, value]) => `${key} ${value}`).join(' · ')} · ${item.matchedConditions}/${item.totalConditions} conditions` }))} value={adjustmentCandidateId} onChange={setAdjustmentCandidateId} disabled={Boolean(adjustment)} />
          <Select searchable clearable label="Published application flow" placeholder={linkedFlows.length ? 'Search linked flows' : 'No linked published generation flow'} data={linkedFlows.map((flow) => ({ value: flow.id, label: `${flow.name} · v${flow.version}` }))} value={linkedFlows.some((flow) => flow.id === adjustmentFlowId) ? adjustmentFlowId : null} onChange={setAdjustmentFlowId} disabled={Boolean(adjustment)} />
        </SimpleGrid> : <Text size="sm" c="dimmed">No eligible near match was found. Review generation or a masked golden-copy top-up.</Text>}
        {selectedCandidate ? <Text size="xs" c="dimmed" mt="xs">Needs: {selectedCandidate.unmetCriteria.join('; ')}</Text> : null}
        {candidateDetail.isLoading ? <Text size="sm" c="dimmed" mt="sm">Checking connected QA record keys…</Text> : null}
        {candidateDetail.isError ? <Alert color="red" mt="sm">{errorText(candidateDetail.error)}</Alert> : null}
        {candidateDetail.data ? <Paper withBorder p="sm" mt="sm"><Text size="xs" fw={700}>Connected records to review</Text>
          <ScrollArea h={Math.min(180, Math.max(40, candidateDetail.data.records.length * 24))}>{candidateDetail.data.records.map((record, index) => <Text key={`${record.memberId}-${index}`} size="xs" c="dimmed">{record.applicationId} / {record.tableName} · {Object.entries(record.key).map(([key, value]) => `${key}: ${value}`).join(', ')}{Object.entries(record.reviewedValues).length ? ` · ${Object.entries(record.reviewedValues).map(([key, value]) => `${key}: ${value}`).join(', ')}` : ''}</Text>)}</ScrollArea>
        </Paper> : null}
        {flowDetail.data && selectedCandidate && !flowCanBind ? <Alert color="yellow" mt="sm">This flow needs the QA environment, selected entity key and explicit connected-record bindings. Select a connected record if more than one is available.</Alert> : null}
        {flowDetail.data && selectedCandidate && Object.entries(candidateBindings).map(([name, binding]) => {
          const options = boundOptions(binding);
          return <Select key={name} searchable mt="sm" label={`${name} · ${binding.table}.${binding.column}`} description="Choose one connected record from the reviewed QA entity" data={options.map((value) => ({ value, label: value }))} value={boundValue(name, binding)} onChange={(value) => setCandidateSelections((current) => ({ ...current, [name]: value || '' }))} disabled={Boolean(adjustment) || options.length < 2} />;
        })}
        {flowDetail.data && selectedCandidate && flowCanBind && !adjustment ? <Stack gap="xs" mt="md">
          {Object.entries(declaredInputs).filter(([name]) => !candidateBindings[name]).map(([name, defaultValue]) => {
            const locked = bindingNames.has(name);
            const value = candidateBindings[name] ? boundValue(name, candidateBindings[name]) : adjustmentInputs[name] ?? defaultValue;
            if (typeof defaultValue === 'boolean') return <Checkbox key={name} label={name} checked={Boolean(value)} disabled={locked} onChange={(event) => setAdjustmentInputs((current) => ({ ...current, [name]: event.currentTarget.checked }))} />;
            if (typeof defaultValue === 'number') return <NumberInput key={name} label={name} value={typeof value === 'number' || typeof value === 'string' ? value : ''} readOnly={locked} onChange={(next) => setAdjustmentInputs((current) => ({ ...current, [name]: Number(next) }))} />;
            return <TextInput key={name} label={name} value={value == null ? '' : String(value)} readOnly={locked} onChange={(event) => setAdjustmentInputs((current) => ({ ...current, [name]: event.currentTarget.value }))} />;
          })}
          <Group justify="flex-end"><Button loading={busy === 'adjustment'} onClick={() => void requestAdjustment()}>Request reviewed adjustment</Button></Group>
        </Stack> : null}
        {adjustment ? <Group mt="md" gap="sm"><Badge color={['FAILED', 'CANCELLED', 'UNKNOWN_OUTCOME'].includes(adjustmentRun.data?.status || adjustment.status) ? 'red' : 'blue'}>{adjustmentRun.data?.status || adjustment.status}</Badge>
          {adjustmentRun.data?.status === 'PENDING_APPROVAL' && can('provision.approve') ? <Button size="sm" loading={busy === 'adjustment-approve'} onClick={() => void advanceAdjustment('approve')}>Approve frozen run</Button> : null}
          {adjustmentRun.data?.status === 'APPROVED' && can('provision.run') ? <Button size="sm" loading={busy === 'adjustment-launch'} onClick={() => void advanceAdjustment('launch')}>Launch approved run</Button> : null}
          {adjustmentRun.data?.outputAvailable ? <Button component="a" href={`/api/api-flows/runs/${adjustment.runId}/download?format=xlsx`} size="sm" variant="light" leftSection={<IconDownload size={15} />}>Download result</Button> : null}
          <Button component="a" href={`/flow-studio?flowId=${encodeURIComponent(adjustment.flowId)}`} size="sm" variant="subtle">Inspect run evidence</Button>
        </Group> : null}
        {!adjustment && adjustmentFlowId ? <Button component="a" href={`/flow-studio?flowId=${encodeURIComponent(adjustmentFlowId)}`} mt="sm" size="xs" variant="subtle" leftSection={<IconArrowRight size={14} />}>Open flow design</Button> : null}
        {adjustmentRun.data?.status === 'COMPLETED' ? <Alert color="green" mt="sm">The application flow completed. Search QA again to verify the changed record before reserving it.</Alert> : null}
        {adjustmentRun.data?.message && ['FAILED', 'UNKNOWN_OUTCOME', 'RECOVERY_REQUIRED'].includes(adjustmentRun.data.status) ? <Alert color="yellow" mt="sm">{adjustmentRun.data.message}</Alert> : null}
      </Paper> : null}
      {preview.reservationId ? <Text size="sm" c="dimmed" mt="xs">The CSV is a reservation manifest of record IDs and tables. Request a governed extract when the tester needs row data.</Text> : null}
      {topUp ? <Paper withBorder radius="md" p="md" mt="md">
        <Group justify="space-between"><div><Text fw={800}>Golden-copy top-up · {topUp.plannedEntities} entities</Text><Text size="sm" c="dimmed">{topUp.message}</Text></div><Badge color={topUp.status === 'PREVIEW' ? 'blue' : topUp.status === 'SUCCEEDED' ? 'green' : 'yellow'}>{topUp.status}</Badge></Group>
        <Stack gap={4} mt="sm">{topUp.steps.map((step) => <Group key={`${step.capsuleId}-${step.versionNo}`} justify="space-between"><Text size="sm">Masked capsule #{step.capsuleId} · version {step.versionNo}</Text><Badge size="sm" variant="light">{step.status}</Badge></Group>)}</Stack>
        {topUp.status === 'PREVIEW' ? <Group justify="flex-end" mt="md"><Button color="teal" loading={busy === 'top-up-run'} onClick={() => void golden(true)}>Execute reviewed top-up</Button></Group> : null}
        {['SUCCEEDED', 'COMMITTED'].includes(topUp.status) ? <Alert color="green" mt="md" title="QA rows created">Search again to verify and reserve the new records. The original result remains an audit record.</Alert> : null}
        {['PARTIAL', 'UNCERTAIN', 'FAILED', 'BLOCKED'].includes(topUp.status) ? <Alert color="yellow" mt="md" title="Inspect before retrying">Review the recorded lifecycle run status. This plan will not replay uncertain writes.</Alert> : null}
      </Paper> : null}
      </details>
    </Paper> : null}

    {fulfillmentHistory.data?.length ? <Paper withBorder radius="lg" p="md"><Text fw={800} mb="sm">Recent fulfillment requests</Text><Stack gap="xs">{fulfillmentHistory.data.slice(0, 5).map((item) => <Group key={item.id} justify="space-between"><Text size="sm">{item.request.scenario.slice(0, 70)} · {item.available}/{item.request.count} · {item.status.toLowerCase().replaceAll('_', ' ')}</Text><Button size="xs" variant="subtle" loading={busy === 'fulfillment-open'} onClick={() => void openFulfillment(item.id)}>Open plan</Button></Group>)}</Stack></Paper> : null}
    {history.data?.length ? <Paper withBorder radius="lg" p="md"><Text fw={800} mb="sm">Recent searches</Text><Stack gap="xs">{history.data.slice(0, 8).map((item) => <Group key={item.id} justify="space-between"><Text size="sm">{item.availableCount} available · {item.shortfall} short · {item.status.toLowerCase()}</Text><Button size="xs" variant="subtle" leftSection={<IconArrowRight size={14} />} onClick={() => void open(item.id)}>Open</Button></Group>)}</Stack></Paper> : null}
    {can('unstructured.run') ? <Paper withBorder radius="lg" p="lg">
      <Group justify="space-between" align="flex-start"><div><Text fw={800}>Need a masked file instead?</Text><Text size="sm" c="dimmed">Use an active, approved masking profile. The file is handled by the governed file masking worker.</Text></div><Badge variant="light">File delivery</Badge></Group>
      <SimpleGrid cols={{ base: 1, md: 2 }} mt="md">
        <Select searchable label="Masking profile" placeholder="Search active profiles" data={(maskProfiles.data || []).filter((item) => item.status === 'ACTIVE').map((item) => ({ value: String(item.id), label: `${item.name} · v${item.versionNo}` }))} value={maskProfileId} onChange={(value) => { setMaskProfileId(value); setMaskReview(null); setMaskApprovedRules([]); }} />
        <FileInput label="File to mask" placeholder="Choose a file" value={maskFile} onChange={(value) => { setMaskFile(value); setMaskReview(null); setMaskApprovedRules([]); }} clearable />
      </SimpleGrid>
      <Group justify="flex-end" mt="md"><Button variant="light" loading={maskBusy} disabled={!maskFile || !maskProfileId} onClick={() => void reviewMaskFile()}>Review file &amp; rules</Button><Button loading={maskBusy} disabled={!maskReview || maskReview.file !== maskFile || maskReview.profileId !== maskProfileId || maskApprovedRules.length !== maskReview.value.rules.length} onClick={() => void maskFileNow()}>Mask and prepare download</Button></Group>
      {maskReview && maskReview.file === maskFile && maskReview.profileId === maskProfileId ? <Paper withBorder p="sm" mt="sm"><Text fw={700}>Approve each enabled rule</Text><Text size="sm">{maskReview.value.mediaType} → {maskReview.value.outputStrategy} (.{maskReview.value.outputExtension}). This review does not prove complete PII detection.</Text>{maskReview.value.rules.map((rule) => <Checkbox mt="xs" key={rule.index} checked={maskApprovedRules.includes(rule.index)} onChange={(event) => { const checked = event.currentTarget.checked; setMaskApprovedRules((current) => checked ? [...current, rule.index] : current.filter((index) => index !== rule.index)); }} label={`${rule.name} · ${rule.piiType} → ${rule.function} · ${rule.selector || 'All content'}`} />)}</Paper> : null}
      {maskError ? <Alert color="red" mt="md" title="File masking failed" withCloseButton onClose={() => setMaskError(null)}>{maskError}</Alert> : null}
      {maskJob.data ? <Group justify="space-between" mt="md"><Text size="sm">{maskJob.data.originalFilename} · {maskJob.data.status} · {maskJob.data.progress}% · {maskJob.data.findingsCount} findings</Text>{maskJob.data.status === 'COMPLETED' ? <Button component="a" href={`/api/unstructured/jobs/${maskJob.data.id}/download`} size="sm" leftSection={<IconDownload size={15} />}>Download masked file</Button> : null}</Group> : null}
      {maskJob.data?.errorMessage ? <Alert color="red" mt="xs">{maskJob.data.errorMessage}</Alert> : null}
    </Paper> : null}
    {(architectures.error || environments.error || fields.error || history.error || fulfillmentHistory.error) ? <Alert color="red" title="Search options could not load" icon={<IconRefresh size={16} />}>{errorText(architectures.error || environments.error || fields.error || history.error || fulfillmentHistory.error)}</Alert> : null}
  </Stack>;
}

function Result({ value, label }: { value: number; label: string }) {
  return <Paper withBorder radius="md" p="md"><Text size="xl" fw={850}>{value}</Text><Text size="xs" c="dimmed">{label}</Text></Paper>;
}

function canonical(value: string) { return value.replace(/[^a-z0-9]/gi, '').toLowerCase(); }
