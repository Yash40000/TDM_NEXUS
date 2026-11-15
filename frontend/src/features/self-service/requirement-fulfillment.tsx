'use client';

import { useMemo, useState } from 'react';
import {
  Accordion, Alert, Badge, Button, Code, Group, Loader, Paper, Progress, Select,
  SimpleGrid, Stack, Text, ThemeIcon, Title
} from '@mantine/core';
import { notifications } from '@mantine/notifications';
import {
  IconAlertTriangle, IconDatabase, IconDownload, IconExternalLink,
  IconFileSpreadsheet, IconPlayerPlay, IconRefresh, IconShieldCheck
} from '@tabler/icons-react';

import { QueryErrorBanner } from '@/components/query-error-banner';
import {
  useRequirementFulfillment,
  useRequirementFulfillmentActions,
  useRequirementFulfillmentArtifacts,
  useRequirementFulfillments
} from './requirement-hooks';
import type {
  JsonMap,
  RequirementDetail,
  RequirementFulfillment,
  RequirementFulfillmentArtifact,
  RequirementRevision,
  TestCaseDataRequirement
} from './requirement-types';

type Props = {
  detail: RequirementDetail;
  revision: RequirementRevision;
  canRun: boolean;
  canDownload: boolean;
  canGenerate: boolean;
  onReview: () => void;
};

const LIVE_STATUSES = new Set(['SUBMITTED', 'RUNNING']);
const SUCCESS_STATUSES = new Set(['COMPLETED']);
const FAILURE_STATUSES = new Set(['FAILED']);

export function RequirementFulfillmentPanel({ detail, revision, canRun, canDownload, canGenerate, onReview }: Props) {
  const contracts = useMemo(() => revision.dataRequirements, [revision.dataRequirements]);
  const [selectedDataRequirementId, setSelectedDataRequirementId] = useState<string | null>(null);
  const [selectedFulfillmentId, setSelectedFulfillmentId] = useState<string | number | null>(null);
  const selectedContract = contracts.find((item) => item.id === selectedDataRequirementId)
    || contracts[0]
    || null;
  const listQuery = useRequirementFulfillments(detail.id, true);
  const fulfillments = Array.isArray(listQuery.data) ? listQuery.data : [];
  const matchingFulfillments = [...fulfillments]
    .filter((item) => item.revisionNo === detail.activeRevisionNo && item.revisionFingerprint === revision.fingerprint)
    .filter((item) => !selectedContract || item.dataRequirementId === selectedContract.id)
    .sort((left, right) => attemptNumber(right) - attemptNumber(left)
      || dateValue(right.createdAt) - dateValue(left.createdAt));
  const selectedSavedFulfillment = matchingFulfillments.find((item) => String(item.id) === String(selectedFulfillmentId));
  const effectiveFulfillmentId = selectedSavedFulfillment?.id ?? matchingFulfillments[0]?.id ?? null;
  const detailQuery = useRequirementFulfillment(detail.id, effectiveFulfillmentId, effectiveFulfillmentId != null);
  const fulfillment = detailQuery.data
    || matchingFulfillments.find((item) => String(item.id) === String(effectiveFulfillmentId))
    || null;
  const artifactsQuery = useRequirementFulfillmentArtifacts(
    detail.id,
    effectiveFulfillmentId,
    canDownload && effectiveFulfillmentId != null
      && String(fulfillment?.status || '').toUpperCase() === 'COMPLETED',
    fulfillment?.status
  );
  const actions = useRequirementFulfillmentActions();
  const artifacts = canDownload
    ? mergeArtifacts(fulfillment?.artifacts || [], artifactsQuery.data || [])
    : [];
  const status = String(fulfillment?.status || '').toUpperCase();
  const approved = String(detail.status).toUpperCase() === 'APPROVED';
  const contractEligible = selectedContract ? dataContractEligible(selectedContract) : false;
  const generation = selectedContract?.mode === 'GENERATE';
  const canExecuteSelectedCase = canRun && (!generation || canGenerate);
  const previousRevisionCount = fulfillments.filter((item) => item.revisionNo !== detail.activeRevisionNo || item.revisionFingerprint !== revision.fingerprint).length;
  const selectedMatch = selectedContract
    ? revision.entityMatches.find((match) => match.dataRequirementId === selectedContract.id)
    : undefined;

  const selectContract = (id: string | null) => {
    setSelectedDataRequirementId(id);
    setSelectedFulfillmentId(null);
  };

  const create = async () => {
    if (!selectedContract || !approved || !contractEligible || !canExecuteSelectedCase) return;
    const retrying = status === 'FAILED';
    try {
      const created = await actions.create.mutateAsync({
        requirementId: detail.id,
        body: {
          expectedRevisionNo: detail.activeRevisionNo,
          dataRequirementId: selectedContract.id
        }
      });
      setSelectedFulfillmentId(created.id);
      notifications.show({
        color: 'green',
        title: retrying ? 'New governed attempt compiled' : 'Governed data plan compiled',
        message: `${attemptLabel(created)} is pinned to ${created.entityName || `Entity ${created.entityId}`} revision ${created.revisionNo}${created.parentFulfillmentId != null ? `; prior fulfillment ${created.parentFulfillmentId} remains immutable.` : '.'}`
      });
    } catch (error) {
      notifyError('Data plan could not be compiled', error);
    }
  };

  const launch = async () => {
    if (!fulfillment || !canExecuteSelectedCase || !approved || status !== 'READY'
      || fulfillment.revisionNo !== detail.activeRevisionNo || fulfillment.revisionFingerprint !== revision.fingerprint) return;
    try {
      const launched = await actions.launch.mutateAsync({
        requirementId: detail.id,
        fulfillmentId: fulfillment.id
      });
      setSelectedFulfillmentId(launched.id);
      const launchedStatus = String(launched.status || '').toUpperCase();
      const confirmationPending = launchedStatus === 'SUBMITTED' && Boolean(launched.error);
      notifications.show({
        color: confirmationPending ? 'orange' : launchedStatus === 'FAILED' ? 'red' : launchedStatus === 'COMPLETED' ? 'green' : 'blue',
        title: confirmationPending ? 'Launch confirmation pending' : launchedStatus === 'FAILED' ? 'Data run failed' : launchedStatus === 'COMPLETED' ? 'Data run completed' : 'Data run submitted',
        message: confirmationPending || launchedStatus === 'FAILED'
          ? launched.error || 'Review the existing run for details.'
          : 'Review the execution status and available output below.'
      });
    } catch (error) {
      notifications.show({ color: 'orange', title: 'Launch status needs verification', message: `The launch response was not confirmed. Refresh this existing run before taking another action. ${error instanceof Error ? error.message : ''}`.trim() });
      await Promise.allSettled([detailQuery.refetch(), listQuery.refetch()]);
    }
  };

  const runPanel = fulfillment ? <FulfillmentRun
    fulfillment={fulfillment}
    artifacts={artifacts}
    artifactsLoading={artifactsQuery.isFetching}
    canDownload={canDownload}
    canRun={canExecuteSelectedCase && approved && fulfillment.revisionNo === detail.activeRevisionNo && fulfillment.revisionFingerprint === revision.fingerprint}
    generation={generation}
    launchBusy={actions.launch.isPending}
    onLaunch={launch}
    onRefresh={() => Promise.all([
      detailQuery.refetch(),
      canDownload && status === 'COMPLETED' ? artifactsQuery.refetch() : Promise.resolve()
    ])}
  /> : null;

  return <Stack gap="md">
    <QueryErrorBanner
      errors={[listQuery.error, detailQuery.error, artifactsQuery.error]}
      onRetry={() => Promise.all([
        listQuery.refetch(),
        effectiveFulfillmentId != null ? detailQuery.refetch() : Promise.resolve(),
        canDownload && effectiveFulfillmentId != null && status === 'COMPLETED'
          ? artifactsQuery.refetch()
          : Promise.resolve()
      ])}
      title="Data fulfillment could not be loaded"
    />

    {contracts.length > 1 ? <Paper withBorder p="md"><Select label="Test case data contract" description="Each case keeps its own strategy, approved volume and result." searchable allowDeselect={false} data={contracts.map((item) => ({ value: item.id, label: contractLabel(item, revision) }))} value={selectedContract?.id || null} onChange={selectContract} nothingFoundMessage="No approved data contract found" /></Paper> : null}
    {generation && !canGenerate ? <Alert color="yellow" title="Generation permission required">This approved case requires synthetic.run in addition to the usual request-run permission. You can review the contract, but cannot compile or launch its generation.</Alert> : null}
    {fulfillment ? runPanel : null}
    {previousRevisionCount ? <Text size="sm" c="dimmed">{previousRevisionCount} run{previousRevisionCount === 1 ? '' : 's'} belong to earlier requirement revisions. This revision requires its own approved plan; earlier results are not reused.</Text> : null}
    <Accordion variant="contained" defaultValue={fulfillment ? undefined : 'scope'} key={fulfillment ? 'with-run' : 'without-run'}>
      <Accordion.Item value="scope"><Accordion.Control>Data scope and delivery · {generation ? 'Generation' : 'Subset extraction'} · {selectedContract ? formatRootCount(selectedContract.rootRecordCount) : 'Unresolved'} {generation ? 'rows per table' : 'roots'}</Accordion.Control><Accordion.Panel>
    <Paper className="forge-card reqx-stage reqx-fulfillment" p="lg">
      <Group justify="space-between" align="flex-start" wrap="wrap">
        <Group gap="sm" wrap="nowrap">
          <ThemeIcon size={42} variant="light" color="teal"><IconDownload size={21} /></ThemeIcon>
          <div>
            <Title order={3}>{generation ? 'Generate and download the approved data' : 'Extract and download the approved data'}</Title>
            <Text size="sm" c="dimmed">{generation ? 'Use the published Entity Architecture rules to generate the approved case and package its related data.' : 'Mine the pinned Entity Architecture from existing databases, preserve its governed relationships and policies, and package the result.'}</Text>
          </div>
        </Group>
        <Group gap="xs">
          <Badge color={generation ? 'violet' : 'teal'} variant="light">{generation ? 'Published generators' : 'Existing data only'}</Badge>
          <Badge color="blue" variant="light">Approved case scope</Badge>
        </Group>
      </Group>

      <Alert mt="lg" color="blue" icon={<IconShieldCheck size={17} />} title="Publisher controls remain locked">
        {generation ? 'Generation uses the pinned publisher-approved column rules and relationships. Missing rules or incompatible destinations block plan compilation; this request cannot redefine generators.' : 'The requester can launch only the approved subset. Published privacy actions remain active. Generator and masking design are controlled by the publisher.'}
      </Alert>

      <SimpleGrid cols={{ base: 1, lg: 2 }} mt="lg" spacing="lg">
        <Paper withBorder p="md">
          <Text fw={850}>Approved test-data contract</Text>
          <Text size="sm" c="dimmed">{selectedContract ? contractLabel(selectedContract, revision) : 'No case selected'}. Entity, count, rules, and output stay fixed after approval.</Text>
          {selectedContract ? <Stack gap="xs" mt="md">
            <ContractLine label="Operation" value={generation ? 'Generate from published rules' : 'Extract governed subset'} />
            <ContractLine label={generation ? 'Rows per table' : 'Root business objects'} value={formatRootCount(selectedContract.rootRecordCount)} />
            <ContractLine label="Entity Architecture" value={selectedMatch?.entityName || 'No resolved entity'} />
            <ContractLine label="Architecture version" value={selectedMatch?.architectureVersion != null ? String(selectedMatch.architectureVersion) : 'Not pinned'} />
            <ContractLine label="Output" value={approvedOutputLabel(selectedContract, revision)} />
            <ContractLine label="Delivery" value={approvedDestinationLabel(selectedContract, revision)} />
            {selectedMatch?.entityId ? <Button
              component="a"
              href={`/entity-architecture?entityId=${encodeURIComponent(String(selectedMatch.entityId))}`}
              variant="subtle"
              size="xs"
              leftSection={<IconExternalLink size={14} />}
            >Open matched Entity Architecture</Button> : null}
          </Stack> : <Alert color="yellow" mt="md">The approved revision has no data contract to fulfill.</Alert>}
        </Paper>

        <Paper withBorder p="md">
          <Group justify="space-between"><Text fw={850}>{generation ? 'Approved case constraints' : 'Frozen subset criteria'}</Text><Badge color={selectedContract?.criteriaOverlay.baseCriteriaPreserved ? 'green' : 'red'} variant="light">{selectedContract?.criteriaOverlay.baseCriteriaPreserved ? 'Published base preserved' : 'Base criteria unresolved'}</Badge></Group>
          <Text size="xs" c="dimmed" mt={4}>{generation ? 'Published generators must satisfy this case. Unsupported constraints require review before execution.' : 'These typed conditions are added to the published architecture; they never replace its base filters.'}</Text>
          <Stack gap={7} mt="md">
            {(selectedContract?.criteriaOverlay.criteria || []).map((criterion, index) => <Paper withBorder p="xs" key={`${selectedContract?.id}-criterion-${index}`}>
              <Text size="sm"><b>{criterion.field}</b> {criterionOperatorLabel(criterion.operator, criterion.negative)} {criterion.values?.length ? criterion.values.join(', ') : display(criterion.value)}</Text>
            </Paper>)}
            {!selectedContract?.criteriaOverlay.criteria.length ? <Alert color="gray">{generation ? 'No extra case constraints. Published generation rules remain authoritative.' : 'No request-specific overlay. The published Entity Architecture criteria remain authoritative.'}</Alert> : null}
          </Stack>
        </Paper>
      </SimpleGrid>

      {!approved ? <Alert color="yellow" mt="lg" title="Independent approval required">
        <Text size="sm">A different account with approval permission must approve this frozen revision before a plan can be compiled. The requester or revision author cannot approve it, including when signed in as an admin.</Text>
        <Button size="xs" variant="light" color="yellow" mt="sm" onClick={onReview}>Open review</Button>
      </Alert>
        : !contractEligible ? <Alert color="red" mt="lg" title="This contract is not ready for fulfillment">Choose an approved EXTRACT or GENERATE case with an exact positive count. Mixed or unsupported strategies require a new reviewed contract.</Alert>
          : !fulfillment ? <Group justify="flex-end" mt="lg"><Button
            leftSection={<IconDatabase size={16} />}
            loading={actions.create.isPending}
            disabled={!canExecuteSelectedCase || !selectedMatch?.entityId}
            onClick={() => void create()}
          >{generation ? 'Compile governed generation plan' : 'Compile governed extraction plan'}</Button></Group> : null}
    </Paper>
      </Accordion.Panel></Accordion.Item>
    </Accordion>

    {fulfillment && status === 'FAILED' && approved && contractEligible ? <Paper className="forge-card" p="md">
      <Group justify="space-between" align="center" wrap="wrap">
        <div><Text fw={850}>Retry with the same approved contract</Text><Text size="xs" c="dimmed">A retry creates a new audited attempt; it does not alter the frozen entity, count, criteria, privacy policy, or output contract.</Text></div>
        <Button leftSection={<IconRefresh size={15} />} loading={actions.create.isPending} disabled={!canExecuteSelectedCase} onClick={() => void create()}>Compile new attempt</Button>
      </Group>
    </Paper> : null}

    {matchingFulfillments.length > 1 ? <Paper className="forge-card" p="md">
      <Group justify="space-between"><div><Text fw={850}>Audited fulfillment attempts</Text><Text size="xs" c="dimmed">Failed attempts are retained. A retry creates a new plan and remains pinned to the same approved contract.</Text></div><Badge variant="light">{matchingFulfillments.length}</Badge></Group>
      <Stack gap="xs" mt="md">{matchingFulfillments.map((item) => <Paper key={String(item.id)} withBorder p="sm">
        <Group justify="space-between" wrap="nowrap"><div><Group gap="xs"><Text size="sm" fw={800}>{attemptLabel(item)} / fulfillment {item.id}</Text><Badge size="xs" color={statusColor(item.status)}>{human(item.status)}</Badge></Group><Text size="xs" c="dimmed">{formatWhen(item.createdAt)} / contract {shortHash(item.contractFingerprint)}{item.parentFulfillmentId != null ? ` / follows ${item.parentFulfillmentId}` : ''}</Text></div><Button size="xs" variant={String(item.id) === String(effectiveFulfillmentId) ? 'light' : 'default'} onClick={() => setSelectedFulfillmentId(item.id)}>View</Button></Group>
      </Paper>)}</Stack>
    </Paper> : null}
  </Stack>;
}

function FulfillmentRun({
  fulfillment,
  artifacts,
  artifactsLoading,
  canDownload,
  canRun,
  generation,
  launchBusy,
  onLaunch,
  onRefresh
}: {
  fulfillment: RequirementFulfillment;
  artifacts: RequirementFulfillmentArtifact[];
  artifactsLoading: boolean;
  canDownload: boolean;
  canRun: boolean;
  generation: boolean;
  launchBusy: boolean;
  onLaunch: () => Promise<void>;
  onRefresh: () => Promise<unknown>;
}) {
  const status = String(fulfillment.status || '').toUpperCase();
  const confirmationPending = status === 'SUBMITTED' && Boolean(fulfillment.error);
  const progress = confirmationPending ? 0 : fulfillmentProgress(fulfillment);
  const [refreshing, setRefreshing] = useState(false);
  const refresh = async () => {
    setRefreshing(true);
    try { await onRefresh(); } finally { setRefreshing(false); }
  };
  const live = LIVE_STATUSES.has(status);
  const succeeded = SUCCESS_STATUSES.has(status);
  const failed = FAILURE_STATUSES.has(status);
  return <Paper className="forge-card reqx-fulfillment-run" p="lg">
    <Group justify="space-between" align="flex-start" wrap="wrap">
      <div>
        <Group gap="xs"><Title order={3}>{fulfillment.entityName || `Entity ${fulfillment.entityId}`}</Title><Badge color={statusColor(status)}>{human(status)}</Badge></Group>
        <Text size="sm" c="dimmed">{attemptLabel(fulfillment)} / fulfillment {fulfillment.id} / plan {fulfillment.planId || 'pending'} / {human(fulfillment.outputFormat)} / {formatRootCount(fulfillment.rootRecordCount)} {generation ? 'rows per table' : 'roots'}</Text>
        {fulfillment.parentFulfillmentId != null ? <Text size="xs" c="dimmed">New immutable plan after failed fulfillment {fulfillment.parentFulfillmentId}</Text> : null}
      </div>
      <Group>
        <Button variant="default" size="xs" leftSection={<IconRefresh size={14} />} loading={artifactsLoading || refreshing} onClick={() => void refresh()}>Refresh</Button>
        {status === 'READY' ? <Button leftSection={<IconPlayerPlay size={15} />} loading={launchBusy} disabled={!canRun} onClick={() => void onLaunch()}>{generation ? 'Launch approved generation' : 'Launch approved extraction'}</Button> : null}
      </Group>
    </Group>
    {confirmationPending ? <Alert color="orange" mt="md" icon={<IconAlertTriangle size={17} />} title="Launch confirmation pending">
      {fulfillment.error}
      <Text size="sm" mt={5}>The existing plan is retained. Use Refresh to verify its status; do not create another run while confirmation is pending.</Text>
    </Alert> : null}

    <Paper withBorder p="md" mt="lg">
      <Group justify="space-between" align="flex-end"><div><Text size="xs" fw={850} c="dimmed">EXECUTION</Text><Text fw={850}>{confirmationPending ? 'Waiting for authoritative launch status' : runMessage(fulfillment)}</Text></div><Text size="xl" fw={900}>{confirmationPending ? 'Pending' : `${Math.round(progress)}%`}</Text></Group>
      <Progress mt="sm" size="lg" value={progress} animated={live && !confirmationPending} color={failed ? 'red' : succeeded ? 'green' : 'blue'} />
      {failed ? <Alert color="red" mt="md" icon={<IconAlertTriangle size={17} />} title={generation ? 'Generation failed' : 'Extraction failed'}>{fulfillment.error || 'The execution engine rejected or failed this fulfillment. Review the pinned plan and create a new attempt after correcting the approved requirement.'}</Alert> : null}
    </Paper>

    <section className="reqx-artifacts" aria-label="Requirement output artifacts">
      <Group justify="space-between" mt="lg" mb="sm"><div><Text fw={850}>Downloadable results</Text><Text size="xs" c="dimmed">{outputDescription(fulfillment.outputFormat)}</Text></div>{artifactsLoading ? <Loader size="xs" /> : <Badge variant="light">{artifacts.length} artifact{artifacts.length === 1 ? '' : 's'}</Badge>}</Group>
      {!canDownload ? <Alert color="yellow" icon={<IconShieldCheck size={17} />} title="Download permission required">This account can run the approved case but cannot inspect or download row-bearing artifacts. Downloads require assistant.use and query.run.</Alert>
        : confirmationPending ? <Alert color="orange" title="Waiting for launch confirmation">No output is promised until this existing run is confirmed and finished.</Alert>
        : artifacts.length ? <SimpleGrid cols={{ base: 1, lg: 2 }}>{artifacts.map((artifact, index) => <ArtifactCard key={String(artifact.artifactId ?? artifact.id ?? index)} artifact={artifact} requirementId={fulfillment.requirementId} fulfillmentId={fulfillment.id} />)}</SimpleGrid>
        : <Alert color={succeeded || failed ? 'red' : 'blue'} icon={<IconFileSpreadsheet size={17} />} title={succeeded ? 'Execution completed without a downloadable artifact' : failed ? 'No deliverable from this attempt' : status === 'READY' ? 'Launch required' : 'Artifact is being prepared'}>{succeeded ? 'Refresh once. If the artifact expired, was purged, or remains absent, create and approve a new immutable revision for a fresh result.' : failed ? 'Resolve the reported failure and compile a new audited attempt. No successful output is being promised.' : status === 'READY' ? 'Launch the approved case to prepare its downloadable dataset.' : 'The download appears only after the execution engine finalizes and checksums the result.'}</Alert>}
    </section>
    <Accordion mt="md" variant="contained"><Accordion.Item value="evidence"><Accordion.Control>Execution evidence and lineage</Accordion.Control><Accordion.Panel>
      <SimpleGrid cols={{ base: 1, md: 3 }}>
        <RunFact label="Operation" value={generation ? 'Generate from published rules' : 'Extract governed subset'} detail="Approved case scope" />
        <RunFact label="Entity version" value={`v${fulfillment.architectureVersion ?? '?'}`} detail={shortHash(fulfillment.architectureFingerprint)} />
        <RunFact label="Requirement revision" value={`v${fulfillment.revisionNo}`} detail={shortHash(fulfillment.revisionFingerprint)} />
        <RunFact label="Contract" value={shortHash(fulfillment.contractFingerprint)} detail="Immutable execution input" />
        <RunFact label="Output" value={human(fulfillment.outputFormat)} detail={fulfillmentOutputDetail(fulfillment)} />
      </SimpleGrid>
      {fulfillment.compiledFilter && !generation ? <div><Text size="xs" fw={850} c="dimmed" mt="md">COMPILED PARAMETERIZED FILTER</Text><Code block mt={5}>{fulfillment.compiledFilter}</Code></div> : null}
    </Accordion.Panel></Accordion.Item></Accordion>
  </Paper>;
}

function ArtifactCard({ artifact, requirementId, fulfillmentId }: {
  artifact: RequirementFulfillmentArtifact;
  requirementId: number;
  fulfillmentId: string | number;
}) {
  const href = scopedDownloadHref(requirementId, fulfillmentId, artifact);
  const expired = Boolean(artifact.expiresAt && Number.isFinite(Date.parse(artifact.expiresAt)) && Date.parse(artifact.expiresAt) <= Date.now());
  const ready = !expired && ['READY', 'AVAILABLE', 'COMPLETED', 'DELIVERED', 'SUCCESS'].includes(String(artifact.deliveryStatus || artifact.status || '').toUpperCase());
  return <Paper withBorder p="md">
    <Group justify="space-between" align="center" wrap="nowrap">
      <Group gap="sm" wrap="nowrap"><ThemeIcon variant="light"><IconFileSpreadsheet size={17} /></ThemeIcon><div><Text fw={800} size="sm">{safeFileName(artifact.fileName)}</Text><Text size="xs" c="dimmed">{artifact.rowCount != null ? `${Number(artifact.rowCount).toLocaleString()} rows in file` : 'Row count pending'} / {formatBytes(artifact.sizeBytes)}{artifact.sha256 ? ` / SHA-256 ${shortHash(artifact.sha256)}` : ''}</Text><Text size="xs" c="dimmed">{expired ? 'Expired' : 'Expires'} {formatWhen(artifact.expiresAt)}</Text></div></Group>
      {href && ready ? <Button component="a" href={href} download={safeFileName(artifact.fileName)} size="xs" leftSection={<IconDownload size={14} />}>Download</Button> : <Badge color={expired ? 'gray' : statusColor(artifact.deliveryStatus || artifact.status || 'PENDING')}>{expired ? 'Expired' : human(artifact.deliveryStatus || artifact.status || 'PENDING')}</Badge>}
    </Group>
  </Paper>;
}

function ContractLine({ label, value }: { label: string; value: string }) {
  return <Group justify="space-between" wrap="nowrap"><Text size="xs" c="dimmed">{label}</Text><Text size="sm" fw={750} ta="right">{value}</Text></Group>;
}

function RunFact({ label, value, detail }: { label: string; value: string; detail: string }) {
  return <Paper withBorder p="sm"><Text size="xs" fw={800} c="dimmed">{label.toUpperCase()}</Text><Text fw={850} mt={3}>{value}</Text><Text size="xs" c="dimmed">{detail}</Text></Paper>;
}

function contractLabel(item: TestCaseDataRequirement, revision: RequirementRevision) {
  const testCase = revision.testCases.find((candidate) => candidate.id === item.testCaseId);
  return `${testCase?.title || item.id} / ${human(item.mode)} / ${formatRootCount(item.rootRecordCount)} ${item.mode === 'GENERATE' ? 'rows per table' : 'roots'}`;
}

function dataContractEligible(item: TestCaseDataRequirement) {
  const mode = String(item.mode || '').toUpperCase();
  const rootCount = Number(item.rootRecordCount);
  return Number.isSafeInteger(rootCount) && rootCount > 0
    && ['EXTRACT', 'GENERATE'].includes(mode);
}

function approvedOutputLabel(item: TestCaseDataRequirement, revision: RequirementRevision) {
  const value = String(item.delivery.targetType || revision.manifest.format.type || 'XLSX').toUpperCase();
  const fileName = item.delivery.fileName || revision.manifest.destination.artifactName;
  return value === 'DATABASE' ? 'Approved database receiver' : `${human(value)}${fileName ? ` / ${safeFileName(fileName)}` : ''}`;
}

function approvedDestinationLabel(item: TestCaseDataRequirement, revision: RequirementRevision) {
  return item.delivery.destination || revision.manifest.destination.locator || 'Managed ForgeTDM artifact';
}

function fulfillmentProgress(fulfillment: RequirementFulfillment) {
  const execution = objectValue(fulfillment.execution);
  const supplied = Number(execution.progress);
  if (Number.isFinite(supplied)) return Math.max(0, Math.min(100, supplied));
  const status = String(fulfillment.status || '').toUpperCase();
  if (status === 'READY') return 5;
  if (status === 'SUBMITTED') return 20;
  if (status === 'RUNNING') return 60;
  if (status === 'COMPLETED' || status === 'FAILED') return 100;
  return 0;
}

function runMessage(fulfillment: RequirementFulfillment) {
  const execution = objectValue(fulfillment.execution);
  if (typeof execution.message === 'string' && execution.message.trim()) return execution.message;
  const status = String(fulfillment.status || '').toUpperCase();
  if (status === 'READY') return 'Plan compiled and ready for an explicit launch';
  const generation = fulfillment.operationType === 'SYNTHETIC';
  if (status === 'SUBMITTED') return generation ? 'Approved generation submitted to the Entity Architecture engine' : 'Approved extraction submitted to the Entity Architecture engine';
  if (status === 'RUNNING') return generation ? 'Generating from the published rules and preparing output' : 'Reading the governed subset and preparing its output';
  if (status === 'COMPLETED') return generation ? 'Generation and output packaging completed' : 'Extraction and output packaging completed';
  if (status === 'FAILED') return fulfillment.error || (generation ? 'Generation failed' : 'Extraction failed');
  return human(status || 'PENDING');
}

function mergeArtifacts(left: RequirementFulfillmentArtifact[], right: RequirementFulfillmentArtifact[]) {
  const values = new Map<string, RequirementFulfillmentArtifact>();
  [...left, ...right].forEach((item, index) => {
    const key = String(item.artifactId ?? item.id ?? `${item.fileName || 'artifact'}-${index}`);
    values.set(key, { ...(values.get(key) || {}), ...item });
  });
  return [...values.values()];
}

function scopedDownloadHref(
  requirementId: number,
  fulfillmentId: string | number,
  artifact: RequirementFulfillmentArtifact
) {
  const artifactId = artifact.artifactId ?? artifact.id;
  if (artifactId == null || !/^\d+$/.test(String(artifactId))) return null;
  const expected = `/api/agent/requirements/${encodeURIComponent(String(requirementId))}/fulfillments/${encodeURIComponent(String(fulfillmentId))}/artifacts/${encodeURIComponent(String(artifactId))}/download`;
  return String(artifact.downloadUrl || '').trim() === expected ? expected : null;
}

function safeFileName(value?: string | null) {
  const name = String(value || 'forgetdm-extract.xlsx').split(/[\\/]/).pop() || 'forgetdm-extract.xlsx';
  return name.replace(/[\u0000-\u001f:*?"<>|]/g, '-').slice(0, 180) || 'forgetdm-extract.xlsx';
}

function objectValue(value: unknown): JsonMap { return value && typeof value === 'object' && !Array.isArray(value) ? value as JsonMap : {}; }
function attemptNumber(value: RequirementFulfillment) { const number = Number(value.attemptNo); return Number.isSafeInteger(number) && number > 0 ? number : 1; }
function attemptLabel(value: RequirementFulfillment) { return `Attempt ${attemptNumber(value)}`; }
function fulfillmentOutputDetail(value: RequirementFulfillment) {
  const contract = objectValue(value.outputContract);
  const name = typeof contract.fileName === 'string' ? safeFileName(contract.fileName) : null;
  return name || 'Approved managed artifact';
}
function outputDescription(format: string) {
  switch (String(format).toUpperCase()) {
    case 'XLSX': return 'One workbook can contain a worksheet per table so related records remain easy to inspect.';
    case 'CSV': return 'CSV output contains a separate file for each delivered table.';
    case 'JSON': return 'JSON output contains the approved structured records.';
    case 'SQL':
    case 'SQL_SCRIPT': return 'SQL output contains scripts for the approved tables and records.';
    default: return `Download the approved data in ${human(format)} format.`;
  }
}
function dateValue(value?: string | null) { const parsed = value ? Date.parse(value) : 0; return Number.isFinite(parsed) ? parsed : 0; }
function display(value: unknown) { if (value == null || value === '') return '(value not specified)'; return typeof value === 'object' ? JSON.stringify(value) : String(value); }
function criterionOperatorLabel(operator: string, negative?: boolean) {
  const normalized = String(operator || '').toUpperCase();
  const effective = negative ? ({
    EQ: 'NE', NE: 'EQ', GT: 'LTE', GTE: 'LT', LT: 'GTE', LTE: 'GT',
    IN: 'NOT_IN', NOT_IN: 'IN', LIKE: 'NOT_LIKE', IS_NULL: 'IS_NOT_NULL',
    IS_NOT_NULL: 'IS_NULL'
  } as Record<string, string>)[normalized] || `NOT_${normalized}` : normalized;
  return human(effective);
}
function human(value: string) { return String(value || '').replace(/([a-z])([A-Z])/g, '$1 $2').replaceAll('_', ' ').toLowerCase().replace(/(^|\s)\S/g, (letter) => letter.toUpperCase()); }
function shortHash(value?: string | null) { return value ? `${value.slice(0, 14)}${value.length > 14 ? '...' : ''}` : 'pending'; }
function formatRootCount(value: unknown) { const count = Number(value); return Number.isSafeInteger(count) && count > 0 ? count.toLocaleString() : 'Missing required count'; }
function statusColor(status: string) { const value = String(status || '').toUpperCase(); if (value === 'COMPLETED' || value === 'READY') return 'green'; if (value === 'FAILED') return 'red'; if (value === 'RUNNING' || value === 'SUBMITTED') return 'blue'; return 'yellow'; }
function formatWhen(value?: string | null) { if (!value) return 'not recorded'; try { return new Date(value).toLocaleString(); } catch { return value; } }
function formatBytes(value?: number | null) { const bytes = Number(value || 0); if (!bytes) return 'size pending'; if (bytes < 1024) return `${bytes.toLocaleString()} B`; if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`; return `${(bytes / (1024 * 1024)).toFixed(1)} MB`; }
function notifyError(title: string, error: unknown) { notifications.show({ color: 'red', title, message: error instanceof Error ? error.message : String(error) }); }
