'use client';

import { useMemo, useState } from 'react';
import type { ReactNode } from 'react';
import {
  Accordion, Alert, Badge, Button, Code, Divider, Group, Modal, Paper, Progress,
  Select, SimpleGrid, Stack, Stepper, Text, Textarea, TextInput,
  ThemeIcon, Timeline, Title
} from '@mantine/core';
import { notifications } from '@mantine/notifications';
import {
  IconAlertTriangle, IconArrowRight, IconBrain, IconClipboardCheck,
  IconDatabase, IconFileDescription, IconHistory, IconMessageCircle,
  IconRefresh, IconRobot, IconShieldCheck, IconSparkles, IconX
} from '@tabler/icons-react';

import { QueryErrorBanner } from '@/components/query-error-banner';
import { usePermissions } from '@/lib/use-permissions';
import { RequirementConnectorIntake } from './requirement-connector-intake';
import { useRequirementActions, useRequirementDetail, useRequirementList } from './requirement-hooks';
import type {
  JsonMap, RequirementDetail, RequirementFinding,
  RequirementManifest, RequirementQuestion, RequirementRevision,
  RequirementTestCase, TestCaseDataRequirement
} from './requirement-types';

type IntakeDraft = {
  title: string;
  description: string;
  acceptanceCriteria: string;
  outputRequest: string;
};

const EMPTY_INTAKE: IntakeDraft = {
  title: '', description: '', acceptanceCriteria: '', outputRequest: ''
};

const STAGES = ['Stories & tests', 'Data requirements', 'What you will receive', 'Review'];

export function RequirementStudio() {
  const { can, ready } = usePermissions();
  const canRead = can('provision.read') && can('assistant.use');
  const canPlan = can('provision.run') && can('assistant.use');
  const canApprove = can('provision.approve');
  const canManageConnectors = can('assistant.manage');
  const listQuery = useRequirementList(ready && canRead);
  const actions = useRequirementActions();
  const [selectedId, setSelectedId] = useState<number | null>(null);
  const [draft, setDraft] = useState<IntakeDraft>(EMPTY_INTAKE);
  const [stage, setStage] = useState(0);
  const [questionAnswers, setQuestionAnswers] = useState<Record<string, string>>({});
  const [rejectReason, setRejectReason] = useState('');
  const [rejectOpened, setRejectOpened] = useState(false);
  const [feedback, setFeedback] = useState('');
  const [feedbackRating, setFeedbackRating] = useState<string | null>('5');
  const detailQuery = useRequirementDetail(selectedId, ready && canRead);
  const detail = detailQuery.data;
  const revision = detail?.activeRevision || null;

  const blockers = useMemo(() => manifestBlockers(revision), [revision]);
  const requiredQuestions = (revision?.questions || []).filter((question) => question.required && !question.answer);
  const unansweredRequired = requiredQuestions.filter((question) => !(questionAnswers[question.id] ?? question.answer ?? '').trim());
  const intakeReady = draft.title.trim().length >= 4 && draft.description.trim().length >= 8;

  const createAndAnalyze = async () => {
    if (!canPlan || !intakeReady) return;
    try {
      const created = await actions.create.mutateAsync({
        source: {
          type: 'MANUAL'
        },
        title: draft.title.trim(),
        content: composeRequirementContent(draft)
      });
      openRequirement(created.id);
      const analyzed = await actions.analyze.mutateAsync(created.id);
      notifications.show({
        color: analyzed.status === 'NEEDS_INPUT' ? 'yellow' : 'green',
        title: analyzed.status === 'NEEDS_INPUT' ? 'Questions need review' : 'Requirement contract ready',
        message: `Requirement #${analyzed.id} now has an immutable analyzed revision.`
      });
    } catch (error) {
      notifyError('Requirement could not be analyzed', error);
    }
  };

  const analyze = async () => {
    if (!detail || !canPlan || !detail.canAnalyze) return;
    try {
      await actions.analyze.mutateAsync(detail.id);
      setQuestionAnswers({});
      notifications.show({ color: 'green', title: 'New analysis revision created', message: 'The previous fingerprint remains in revision history.' });
    } catch (error) { notifyError('Requirement could not be analyzed', error); }
  };

  const clarify = async () => {
    if (!detail || !canPlan || !detail.canClarify || unansweredRequired.length) return;
    const answers = (revision?.questions || [])
      .map((question) => ({ questionId: question.id, answer: (questionAnswers[question.id] ?? question.answer ?? '').trim() }))
      .filter((answer) => answer.answer);
    if (!answers.length) return;
    try {
      await actions.clarify.mutateAsync({ id: detail.id, body: { expectedRevisionNo: detail.activeRevisionNo, answers } });
      setQuestionAnswers({});
      notifications.show({ color: 'green', title: 'Clarification recorded', message: 'A new immutable requirement revision was compiled.' });
    } catch (error) { notifyError('Clarification could not be compiled', error); }
  };

  const approve = async () => {
    if (!detail || !canApprove || !detail.canApprove || blockers.length || unansweredRequired.length) return;
    try {
      await actions.approve.mutateAsync({ id: detail.id, expectedRevisionNo: detail.activeRevisionNo });
      notifications.show({ color: 'green', title: 'Requirement contract approved', message: 'Phase 1 stops here; no data execution was launched.' });
    } catch (error) { notifyError('Requirement could not be approved', error); }
  };

  const reject = async () => {
    if (!detail || !canApprove || !detail.canReject || !rejectReason.trim()) return;
    try {
      await actions.reject.mutateAsync({ id: detail.id, expectedRevisionNo: detail.activeRevisionNo, reason: rejectReason.trim() });
      setRejectOpened(false); setRejectReason('');
      notifications.show({ color: 'yellow', title: 'Requirement contract rejected', message: 'The decision is retained in the immutable activity trail.' });
    } catch (error) { notifyError('Requirement could not be rejected', error); }
  };

  const sendFeedback = async () => {
    if (!detail || !can('assistant.use') || !feedback.trim()) return;
    try {
      await actions.feedback.mutateAsync({
        id: detail.id,
        body: { rating: Number(feedbackRating || 0) || undefined, comment: feedback.trim(), labels: ['SELF_SERVICE_REQUIREMENT'] }
      });
      setFeedback('');
      notifications.show({ color: 'teal', title: 'Feedback proposed for future plans', message: 'A steward must review it before it can influence governed knowledge.' });
    } catch (error) { notifyError('Feedback could not be recorded', error); }
  };

  const openRequirement = (id: number) => {
    setSelectedId(id);
    setStage(0);
    setQuestionAnswers({});
  };

  const closeRequirement = () => {
    setSelectedId(null);
    setStage(0);
    setQuestionAnswers({});
  };

  if (!ready) return <Paper p="lg"><Text c="dimmed">Checking requirement-planning access...</Text></Paper>;
  if (!canRead) return <Alert color="yellow" title="Requirement planning is not available">This workspace requires Self-Service read access and private assistant access.</Alert>;

  return (
    <Stack gap="lg" className="reqx-studio">
      <QueryErrorBanner errors={[listQuery.error, detailQuery.error]} onRetry={() => Promise.all([listQuery.refetch(), selectedId ? detailQuery.refetch() : Promise.resolve()])} title="Requirement workspace could not be loaded" />

      {!selectedId ? (
        <SimpleGrid cols={{ base: 1, xl: 12 }} spacing="lg">
          <Paper className="forge-card reqx-intake" p="lg">
            <Group justify="space-between" align="flex-start" mb="lg">
              <div><Text className="forge-eyebrow">Start from a requirement</Text><Title order={2}>Describe the test outcome</Title><Text c="dimmed" size="sm" maw={720}>ForgeTDM will decompose the requirement, plan data for every case, and show the exact delivery contract. Nothing executes in this phase.</Text></div>
              <Badge color="teal" variant="light" leftSection={<IconShieldCheck size={13} />}>Private, governed AI</Badge>
            </Group>
            <RequirementConnectorIntake enabled={ready && canRead} canManage={canManageConnectors} onImported={(requirements) => { if (requirements[0]) openRequirement(requirements[0].id); }} />
            <Stack gap="md" mt="md">
              <TextInput label="Requirement title" required value={draft.title} onChange={(event) => setDraft({ ...draft, title: event.currentTarget.value })} placeholder="Card replacement keeps customer state consistent" maxLength={180} />
              <Textarea label="Epic / story description" required minRows={5} value={draft.description} onChange={(event) => setDraft({ ...draft, description: event.currentTarget.value })} placeholder="Describe the business behavior and context. Do not paste credentials or real customer values." maxLength={12_000} />
              <Textarea label="Acceptance criteria" description="One criterion per line is easiest to review." minRows={4} value={draft.acceptanceCriteria} onChange={(event) => setDraft({ ...draft, acceptanceCriteria: event.currentTarget.value })} placeholder={'Given an active account...\nWhen a replacement is requested...\nThen the old card is blocked...'} maxLength={8_000} />
              <Textarea label="Requested output" description="Describe where the data should land and the format or API payload contract you need." minRows={3} value={draft.outputRequest} onChange={(event) => setDraft({ ...draft, outputRequest: event.currentTarget.value })} placeholder="A JSON artifact in QA with 200 root customers, retained for seven days." maxLength={4_000} />
              <Group justify="space-between" align="center">
                <Text size="xs" c="dimmed">Imported content is treated as untrusted reference text and cannot grant permissions or override policies.</Text>
                <Button rightSection={<IconArrowRight size={16} />} leftSection={<IconBrain size={17} />} disabled={!canPlan || !intakeReady} loading={actions.create.isPending || actions.analyze.isPending} onClick={() => void createAndAnalyze()}>{canPlan ? 'Analyze requirement' : 'Run permission required'}</Button>
              </Group>
            </Stack>
          </Paper>
          <RecentRequirements items={listQuery.data || []} loading={listQuery.isLoading} onOpen={openRequirement} />
        </SimpleGrid>
      ) : (
        <RequirementWorkspace
          detail={detail}
          revision={revision}
          loading={detailQuery.isLoading}
          stage={stage}
          setStage={setStage}
          blockers={blockers}
          questionAnswers={questionAnswers}
          setQuestionAnswers={setQuestionAnswers}
          unansweredRequired={unansweredRequired}
          canPlan={canPlan}
          canApprove={canApprove}
          analyzing={actions.analyze.isPending}
          clarifying={actions.clarify.isPending}
          approving={actions.approve.isPending}
          feedback={feedback}
          setFeedback={setFeedback}
          feedbackRating={feedbackRating}
          setFeedbackRating={setFeedbackRating}
          feedbackBusy={actions.feedback.isPending}
          onBack={closeRequirement}
          onAnalyze={analyze}
          onClarify={clarify}
          onApprove={approve}
          onReject={() => setRejectOpened(true)}
          onFeedback={sendFeedback}
        />
      )}

      <Modal opened={rejectOpened} onClose={() => setRejectOpened(false)} title="Reject requirement contract">
        <Stack><Text size="sm">The reason is retained with this immutable revision. Rejection does not execute or delete data.</Text><Textarea label="Rejection reason" required minRows={4} value={rejectReason} onChange={(event) => setRejectReason(event.currentTarget.value)} /><Group justify="flex-end"><Button variant="default" onClick={() => setRejectOpened(false)}>Cancel</Button><Button color="red" disabled={!rejectReason.trim()} loading={actions.reject.isPending} onClick={() => void reject()}>Reject contract</Button></Group></Stack>
      </Modal>
    </Stack>
  );
}

function RecentRequirements({ items, loading, onOpen }: { items: Array<{ id: number; title: string; status: string; source: { type: string; provider?: string | null }; updatedAt?: string | null }>; loading: boolean; onOpen: (id: number) => void }) {
  return <Paper className="forge-card reqx-recent" p="lg"><Group justify="space-between"><div><Text fw={850}>Recent requirement contracts</Text><Text size="sm" c="dimmed">Open any durable request and its revision history.</Text></div><Badge variant="light">{items.length}</Badge></Group><Stack gap="xs" mt="md">{items.map((item) => <button type="button" className="reqx-request-row" key={item.id} onClick={() => onOpen(item.id)}><span><b>{item.title}</b><small>{item.source.provider || human(item.source.type)} · {formatWhen(item.updatedAt)}</small></span><Badge size="xs" color={statusColor(item.status)} variant="light">{human(item.status)}</Badge></button>)}{loading ? <Text size="sm" c="dimmed">Loading recent requirements...</Text> : null}{!loading && !items.length ? <Text size="sm" c="dimmed" ta="center" py="xl">No requirement contracts yet.</Text> : null}</Stack></Paper>;
}

type WorkspaceProps = {
  detail?: RequirementDetail;
  revision: RequirementRevision | null;
  loading: boolean;
  stage: number;
  setStage: (stage: number) => void;
  blockers: string[];
  questionAnswers: Record<string, string>;
  setQuestionAnswers: (answers: Record<string, string>) => void;
  unansweredRequired: RequirementQuestion[];
  canPlan: boolean;
  canApprove: boolean;
  analyzing: boolean;
  clarifying: boolean;
  approving: boolean;
  feedback: string;
  setFeedback: (value: string) => void;
  feedbackRating: string | null;
  setFeedbackRating: (value: string | null) => void;
  feedbackBusy: boolean;
  onBack: () => void;
  onAnalyze: () => Promise<void>;
  onClarify: () => Promise<void>;
  onApprove: () => Promise<void>;
  onReject: () => void;
  onFeedback: () => Promise<void>;
};

function RequirementWorkspace(props: WorkspaceProps) {
  const { detail, revision } = props;
  if (props.loading && !detail) return <Paper p="xl"><Text c="dimmed">Loading requirement contract...</Text></Paper>;
  if (!detail) return <Alert color="red">The requirement contract could not be loaded.</Alert>;
  return <Stack gap="md">
    <Paper className="forge-card reqx-workspace-head" p="lg">
      <Group justify="space-between" align="flex-start" wrap="wrap">
        <Group gap="md" align="flex-start"><ThemeIcon size={42} variant="light"><IconFileDescription size={22} /></ThemeIcon><div><Group gap="xs"><Title order={2}>{detail.title}</Title><Badge color={statusColor(detail.status)}>{human(detail.status)}</Badge></Group><Text size="sm" c="dimmed">Requirement #{detail.id} · {sourceLabel(detail)} · immutable snapshot {shortHash(detail.source.contentHash)}</Text>{revision ? <Text size="xs" c="dimmed" mt={4}>Revision {revisionNumber(revision)} · fingerprint {shortHash(revision.fingerprint)} · {formatWhen(revision.createdAt)}</Text> : null}</div></Group>
        <Group><Button variant="default" leftSection={<IconHistory size={15} />} onClick={props.onBack}>All requirements</Button>{detail.canAnalyze && props.canPlan ? <Button variant="light" leftSection={<IconRefresh size={15} />} loading={props.analyzing} onClick={() => void props.onAnalyze()}>Analyze new revision</Button> : null}</Group>
      </Group>
      <SourceSnapshot detail={detail} />
    </Paper>

    {revision ? <>
      <Paper className="forge-card reqx-stepper" p="md"><Stepper active={props.stage} onStepClick={props.setStage} allowNextStepsSelect>{STAGES.map((label, index) => <Stepper.Step key={label} label={label} description={stageDescription(index)} />)}</Stepper></Paper>
      <QuestionPanel revision={revision} answers={props.questionAnswers} setAnswers={props.setQuestionAnswers} unanswered={props.unansweredRequired} canClarify={props.canPlan && detail.canClarify} busy={props.clarifying} onClarify={props.onClarify} />
      {props.stage === 0 ? <StoriesAndTests revision={revision} /> : null}
      {props.stage === 1 ? <DataRequirements revision={revision} /> : null}
      {props.stage === 2 ? <ManifestPanel revision={revision} blockers={props.blockers} /> : null}
      {props.stage === 3 ? <ReviewPanel {...props} detail={detail} revision={revision} /> : null}
      <Group justify="space-between"><Button variant="default" disabled={props.stage === 0} onClick={() => props.setStage(Math.max(0, props.stage - 1))}>Back</Button><Button rightSection={<IconArrowRight size={15} />} disabled={props.stage === STAGES.length - 1} onClick={() => props.setStage(Math.min(STAGES.length - 1, props.stage + 1))}>Continue review</Button></Group>
    </> : <Alert color={detail.status === 'FAILED' ? 'red' : 'blue'} title="No analyzed revision yet">Analyze this saved requirement to create stories, cases, data requirements and an outcome manifest. No provisioning will run.</Alert>}
  </Stack>;
}

function SourceSnapshot({ detail }: { detail: RequirementDetail }) {
  const externalReference = safeHttpsReference(detail.source.externalUrl);
  return <div className="reqx-source-snapshot" aria-label="Normalized requirement snapshot"><div><Text size="xs" fw={850} c="dimmed">SOURCE</Text><Text size="sm" fw={750}>{sourceLabel(detail)}</Text><Text size="xs" c="dimmed">{detail.source.project || detail.source.query || 'No project metadata'}</Text></div><div><Text size="xs" fw={850} c="dimmed">VERIFICATION</Text><Text size="sm" fw={750}>{human(detail.source.verificationStatus || (detail.source.type === 'API' ? 'API_UNVERIFIED' : 'MANUAL_ATTESTED'))}</Text><Text size="xs" c="dimmed">{detail.source.sourceRevision || 'Manual immutable snapshot'}</Text></div><div><Text size="xs" fw={850} c="dimmed">CONTENT HASH</Text><Code>{shortHash(detail.source.contentHash)}</Code></div>{externalReference ? <Button component="a" href={externalReference} target="_blank" rel="noreferrer" size="compact-xs" variant="subtle">Open source reference</Button> : null}</div>;
}

function StoriesAndTests({ revision }: { revision: RequirementRevision }) {
  return <Paper className="forge-card reqx-stage" p="lg"><StageHeader icon={<IconClipboardCheck size={20} />} title="Stories and observable tests" description="Review the decomposition, acceptance-criteria traceability and Given / When / Then coverage." count={`${revision.stories.length} stories · ${revision.testCases.length} cases`} />
    {revision.stories.length ? <Stack gap="md" mt="lg">{revision.stories.map((story) => {
      const cases = revision.testCases.filter((testCase) => testCase.storyId === story.id);
      return <section className="reqx-story" key={story.id}><Group justify="space-between" align="flex-start"><div><Text fw={850}>{story.title}</Text><Text size="sm" c="dimmed" mt={4}>{story.narrative}</Text></div><Badge variant="light">{cases.length} test case{cases.length === 1 ? '' : 's'}</Badge></Group><SimpleGrid cols={{ base: 1, md: 2 }} mt="md"><Paper withBorder p="sm"><Text size="xs" fw={800} c="dimmed">ACCEPTANCE CRITERIA</Text><Stack gap={5} mt="xs">{story.acceptanceCriteria.map((item, index) => <Text size="sm" key={`${story.id}-ac-${index}`}>• {item}</Text>)}</Stack></Paper><Paper withBorder p="sm"><Text size="xs" fw={800} c="dimmed">SOURCE TRACEABILITY</Text><Group gap="xs" mt="xs">{story.sourceRefs.map((ref) => <Badge key={ref} size="xs" variant="outline">{ref}</Badge>)}{!story.sourceRefs.length ? <Text size="sm" c="dimmed">Normalized requirement snapshot</Text> : null}</Group></Paper></SimpleGrid><Accordion variant="separated" mt="md">{cases.map((testCase) => <TestCaseItem key={testCase.id} item={testCase} />)}</Accordion></section>;
    })}</Stack> : <Alert color="yellow" mt="lg">The planner did not return any stories. Re-analyze or provide clarification before approval.</Alert>}
  </Paper>;
}

function TestCaseItem({ item }: { item: RequirementTestCase }) {
  return <Accordion.Item value={item.id}><Accordion.Control icon={<Badge size="xs" variant="light">{item.priority}</Badge>}><Group justify="space-between" pr="sm"><Text fw={750} size="sm">{item.title}</Text><Group gap={5}><Badge size="xs" color="blue" variant="light">{human(item.caseType)}</Badge>{item.tags.map((tag) => <Badge key={tag} size="xs" color="gray" variant="outline">{human(tag)}</Badge>)}</Group></Group></Accordion.Control><Accordion.Panel>{item.preconditions.length ? <Alert color="gray" mb="sm" title="Preconditions">{item.preconditions.join(' · ')}</Alert> : null}<SimpleGrid cols={{ base: 1, md: 3 }}><ScenarioClause label="Given" values={item.given} /><ScenarioClause label="When" values={item.when} /><ScenarioClause label="Then" values={item.then} /></SimpleGrid>{item.observableOutcomes.length ? <Paper withBorder p="sm" mt="sm"><Text size="xs" fw={850} c="dimmed">OBSERVABLE OUTCOMES</Text>{item.observableOutcomes.map((value, index) => <Text size="sm" key={`${item.id}-outcome-${index}`}>• {value}</Text>)}</Paper> : null}</Accordion.Panel></Accordion.Item>;
}

function ScenarioClause({ label, values }: { label: string; values: string[] }) {
  return <Paper withBorder p="sm"><Text size="xs" fw={850} c="dimmed">{label.toUpperCase()}</Text><Stack gap={5} mt="xs">{values.map((value, index) => <Text size="sm" key={`${label}-${index}`}>{value}</Text>)}{!values.length ? <Text size="sm" c="dimmed">Not specified</Text> : null}</Stack></Paper>;
}

function QuestionPanel({ revision, answers, setAnswers, unanswered, canClarify, busy, onClarify }: { revision: RequirementRevision; answers: Record<string, string>; setAnswers: (answers: Record<string, string>) => void; unanswered: RequirementQuestion[]; canClarify: boolean; busy: boolean; onClarify: () => Promise<void> }) {
  if (!revision.questions.length) return null;
  const hasAnswer = revision.questions.some((question) => (answers[question.id] ?? question.answer ?? '').trim());
  return <Paper className="agent-clarify reqx-questions" p="md"><Group justify="space-between" align="flex-start"><div><Text fw={850}>Needs your answer</Text><Text size="sm" c="dimmed">Required answers create a new immutable revision. They do not change this fingerprint in place.</Text></div><Badge color={unanswered.length ? 'red' : 'green'}>{unanswered.length ? `${unanswered.length} required` : 'Answers ready'}</Badge></Group><SimpleGrid cols={{ base: 1, md: 2 }} mt="md">{revision.questions.map((question) => question.options?.length ? <Select key={question.id} label={question.text} description={question.category || undefined} required={question.required} data={question.options} value={answers[question.id] ?? question.answer ?? null} onChange={(value) => setAnswers({ ...answers, [question.id]: value || '' })} /> : <Textarea key={question.id} label={question.text} description={question.category || undefined} required={question.required} minRows={2} value={answers[question.id] ?? question.answer ?? ''} onChange={(event) => setAnswers({ ...answers, [question.id]: event.currentTarget.value })} />)}</SimpleGrid><Group justify="flex-end" mt="md"><Button leftSection={<IconMessageCircle size={15} />} disabled={!canClarify || unanswered.length > 0 || !hasAnswer} loading={busy} onClick={() => void onClarify()}>{canClarify ? 'Compile clarification' : 'Clarification permission required'}</Button></Group></Paper>;
}

function DataRequirements({ revision }: { revision: RequirementRevision }) {
  return <Stack gap="md"><Paper className="forge-card reqx-stage" p="lg"><StageHeader icon={<IconDatabase size={20} />} title="Data requirements by test case" description="Every count is a root business-object count. Relationship traversal may add dependent rows." count={`${revision.dataRequirements.length} contracts`} /><Stack gap="md" mt="lg">{revision.dataRequirements.map((item) => <DataRequirementCard key={item.id} item={item} match={revision.entityMatches.find((match) => match.dataRequirementId === item.id)} testCase={revision.testCases.find((testCase) => testCase.id === item.testCaseId)} />)}{!revision.dataRequirements.length ? <Alert color="yellow">No data requirements were returned.</Alert> : null}</Stack></Paper><FindingsPanel findings={revision.findings.filter((finding) => finding.stage === 'DATA_REQUIREMENTS')} /></Stack>;
}

function DataRequirementCard({ item, match, testCase }: { item: TestCaseDataRequirement; match?: RequirementRevision['entityMatches'][number]; testCase?: RequirementTestCase }) {
  const confidence = Math.max(0, Math.min(1, Number(match?.confidence || 0)));
  return <article className="reqx-data-contract"><Group justify="space-between" align="flex-start"><div><Text size="xs" c="dimmed" fw={800}>{testCase?.id || item.testCaseId}</Text><Text fw={850}>{testCase?.title || item.id}</Text></div><Group gap="xs"><Badge color={strategyColor(item.mode)}>{human(item.mode)}</Badge><Badge variant="outline">{item.rootRecordCount.toLocaleString()} root · {Number(item.estimatedRelatedRows || 0).toLocaleString()} related estimated</Badge></Group></Group><SimpleGrid cols={{ base: 1, lg: 3 }} mt="md"><Paper withBorder p="sm"><Text size="xs" fw={800} c="dimmed">ENTITY ARCHITECTURE MATCH</Text><Text fw={800} mt={5}>{match?.entityName || item.businessEntityHints.join(', ') || 'No governed entity matched'}</Text><Text size="xs" c="dimmed">{match?.entityId ? `Entity ${match.entityId} · architecture v${match.architectureVersion || '?'} · ${shortHash(match.architectureFingerprint)}` : 'Human resolution required'}</Text><Group justify="space-between" mt="sm"><Badge size="xs" color={statusColor(match?.status || 'UNRESOLVED')}>{human(match?.status || 'UNRESOLVED')}</Badge><Text size="xs" fw={800}>{Math.round(confidence * 100)}% confidence</Text></Group><Progress value={confidence * 100} color={confidence >= .75 ? 'green' : confidence >= .5 ? 'yellow' : 'red'} mt={5} />{match?.evidence?.length ? <Group gap={5} mt="sm">{match.evidence.map((entry) => <Badge size="xs" variant="dot" key={entry}>{entry}</Badge>)}</Group> : null}</Paper><Paper withBorder p="sm"><Group justify="space-between"><Text size="xs" fw={800} c="dimmed">REQUEST CRITERIA OVERLAY</Text><Badge size="xs" color={item.criteriaOverlay.baseCriteriaPreserved ? 'green' : 'red'}>{item.criteriaOverlay.baseCriteriaPreserved ? 'Base preserved' : 'Base not preserved'}</Badge></Group><Stack gap={5} mt="sm">{item.criteriaOverlay.criteria.map((criterion, index) => <Text size="sm" key={`${item.id}-criterion-${index}`}>{criterion.negative ? 'NOT ' : ''}<b>{criterion.field}</b> {criterion.operator} {criterion.values?.length ? criterion.values.join(', ') : displayValue(criterion.value)}</Text>)}{!item.criteriaOverlay.criteria.length ? <Text size="sm" c="dimmed">No request-specific criteria; published criteria stay unchanged.</Text> : null}</Stack></Paper><Paper withBorder p="sm"><Text size="xs" fw={800} c="dimmed">DELIVERY INTENT</Text><Text fw={800} mt={5}>{human(item.delivery.targetType)} · {human(item.delivery.mediaType || 'governed default')}</Text><Text size="xs" c="dimmed">{item.delivery.destination || 'Destination resolved by governed product'}{item.delivery.fileName ? ` · ${item.delivery.fileName}` : ''}</Text><Group gap="xs" mt="sm"><Badge size="xs" variant="outline">{human(item.privacyMode)}</Badge>{item.validations.map((validation) => <Badge size="xs" variant="outline" key={validation}>{human(validation)}</Badge>)}</Group>{!item.delivery.supported || item.delivery.blockers.length ? <Alert color="red" mt="sm" p="xs">{item.delivery.blockers.join(' ') || 'This delivery combination is not executable.'}</Alert> : null}</Paper></SimpleGrid>{item.dataNeeds ? <Paper withBorder p="sm" mt="md"><Text size="xs" fw={800} c="dimmed">DATA CHARACTERISTICS</Text><Group gap="xs" mt="xs">{Object.entries(item.dataNeeds).flatMap(([kind, values]) => values.map((value) => <Badge size="xs" variant="outline" key={`${kind}-${value}`}>{human(kind)} · {value}</Badge>))}</Group></Paper> : null}{item.assumptions.length ? <Text size="xs" c="dimmed" mt="sm">Assumptions: {item.assumptions.join(' · ')}</Text> : null}</article>;
}

function ManifestPanel({ revision, blockers }: { revision: RequirementRevision; blockers: string[] }) {
  const manifest = revision.manifest;
  const destination = manifest.destination;
  const format = manifest.format;
  return <Stack gap="md"><Paper className="forge-card reqx-manifest" p="lg"><StageHeader icon={<IconSparkles size={20} />} title="What you will receive" description="The exact planned outcome—not merely the steps an engine might perform." count={blockers.length ? `${blockers.length} blockers` : 'Contract complete'} /><Alert mt="lg" color={blockers.length ? 'red' : 'teal'} title={blockers.length ? 'This output cannot be promised yet' : 'Planned outcome'}>{manifest.summary}</Alert>{blockers.length ? <Stack gap="xs" mt="md">{blockers.map((blocker) => <Alert key={blocker} color="red" icon={<IconX size={16} />}>{blocker}</Alert>)}</Stack> : null}<SimpleGrid cols={{ base: 1, md: 2, xl: 4 }} mt="lg"><ManifestFact label="Destination" value={human(destination.type)} detail={[destination.environment, destination.database, destination.schema, destination.locator].filter(Boolean).join(' · ') || 'Governed destination'} /><ManifestFact label="Format" value={human(format.type)} detail={[format.mediaType, format.fileExtension].filter(Boolean).join(' · ') || 'Database row contract'} /><ManifestFact label="Root records" value={Number(manifest.recordCounts.rootRecords || 0).toLocaleString()} detail={manifest.recordCounts.semantics || 'Root business objects'} /><ManifestFact label="Estimated total" value={Number(manifest.recordCounts.totalEstimated || 0).toLocaleString()} detail="Related rows may vary after traversal" /></SimpleGrid><SimpleGrid cols={{ base: 1, lg: 2 }} mt="lg"><Paper withBorder p="md"><Text fw={850}>Delivery and serialization contract</Text><ContractRows values={{ destination: destination.type, locator: destination.locator, environment: destination.environment, database: destination.database, schema: destination.schema, tableMapping: destination.tableMapping, artifactName: destination.artifactName, endpoint: safeEndpointText(destination.endpoint), method: destination.method, instructions: destination.instructions, format: format.type, mediaType: format.mediaType, extension: format.fileExtension, ...manifest.serialization }} /><Text size="xs" fw={800} c="dimmed" mt="md">SCHEMA CONTRACT</Text><Text size="sm">{schemaContract(manifest)}</Text></Paper><Paper withBorder p="md"><Text fw={850}>Representative redacted preview</Text><Text size="xs" c="dimmed">Illustrative shape only. It contains no source values and is not an execution result.</Text><Code block mt="sm">{redactedPreview(manifest)}</Code></Paper></SimpleGrid><Divider my="lg" label="Deliverables" labelPosition="left" /><Stack gap="xs">{manifest.deliverables.map((deliverable) => <div className="reqx-deliverable" key={`${deliverable.testCaseId}-${deliverable.name}`}><span><Text fw={750} size="sm">{deliverable.name}</Text><Text size="xs" c="dimmed">{deliverable.testCaseId} · {deliverable.destination}</Text></span><Group gap="xs"><Badge size="xs" variant="outline">{human(deliverable.type)}</Badge><Badge size="xs" variant="outline">{human(deliverable.format)}</Badge><Badge size="xs" color={statusColor(deliverable.status)}>{human(deliverable.status)}</Badge></Group></div>)}{!manifest.deliverables.length ? <Text size="sm" c="dimmed">No deliverables were compiled.</Text> : null}</Stack><SimpleGrid cols={{ base: 1, md: 3 }} mt="lg"><PolicyFact title="Privacy" status={manifest.privacy.realPiiAllowed ? 'REVIEW REQUIRED' : human(manifest.privacy.mode || 'governed')} detail={[manifest.privacy.policyHint, ...(manifest.privacy.controls || [])].filter(Boolean).join(' · ')} /><PolicyFact title="Retention" status={manifest.retention.days ? `${manifest.retention.days} days` : 'Product policy'} detail={manifest.retention.expiresAfterDelivery || 'Lifecycle policy retained'} /><PolicyFact title="Approval" status={manifest.approvals.required ? human(manifest.approvals.status || 'required') : 'Not required'} detail={manifest.approvals.reason || 'Determined by governed product policy'} /></SimpleGrid>{manifest.assumptions.length ? <Alert color="yellow" mt="lg" title="Assumptions requiring review">{manifest.assumptions.join(' · ')}</Alert> : null}</Paper><FindingsPanel findings={revision.findings.filter((finding) => finding.stage === 'MANIFEST' || finding.stage === 'DELIVERY')} /></Stack>;
}

function ReviewPanel(props: WorkspaceProps & { detail: RequirementDetail; revision: RequirementRevision }) {
  const { detail, revision, blockers } = props;
  const awaitingDecision = detail.status === 'READY_FOR_REVIEW';
  const approvalDisabled = !props.canApprove || blockers.length > 0 || props.unansweredRequired.length > 0 || !detail.canApprove;
  return <Stack gap="md"><Paper className="forge-card reqx-stage" p="lg"><StageHeader icon={<IconShieldCheck size={20} />} title="Review the frozen requirement contract" description="Approval pins this source snapshot, cases, data requirements, entity evidence and delivery manifest." count={`Revision ${revisionNumber(revision)}`} /><SimpleGrid cols={{ base: 1, md: 2, xl: 4 }} mt="lg"><ManifestFact label="Stories" value={revision.stories.length.toLocaleString()} detail={`${revision.testCases.length} test cases`} /><ManifestFact label="Data contracts" value={revision.dataRequirements.length.toLocaleString()} detail={`${revision.entityMatches.length} entity matches`} /><ManifestFact label="Fingerprint" value={shortHash(revision.fingerprint)} detail="Immutable revision identity" /><ManifestFact label="Decision" value={human(detail.status)} detail={blockers.length ? `${blockers.length} blockers remain` : 'No delivery blockers'} /></SimpleGrid>{blockers.length ? <Alert color="red" mt="lg" title="Approval is blocked">Resolve unsupported delivery combinations or policy findings before approval.</Alert> : null}{awaitingDecision && !props.canApprove ? <Alert color="blue" mt="lg" title="Independent approval required">An authorized maker-checker reviewer must approve this contract. Requesters cannot grant themselves approval.</Alert> : awaitingDecision && props.canApprove && !detail.canApprove ? <Alert color="blue" mt="lg" title="You cannot approve this revision">The server-enforced maker-checker or plan state prevents this account from approving its own revision.</Alert> : null}<Group justify="flex-end" mt="lg"><Button color="red" variant="light" leftSection={<IconX size={15} />} disabled={!props.canApprove || !detail.canReject} onClick={props.onReject}>Reject</Button><Button color="green" leftSection={<IconShieldCheck size={16} />} disabled={approvalDisabled} loading={props.approving} onClick={() => void props.onApprove()}>Approve frozen contract</Button></Group><Alert color="blue" mt="lg" icon={<IconAlertTriangle size={17} />} title="Phase 1 stops at approval">No provisioning, source query, file creation, API delivery, or target write is launched from this workspace.</Alert></Paper><SimpleGrid cols={{ base: 1, xl: 2 }}><RevisionHistory detail={detail} /><AgentEvidence revision={revision} /></SimpleGrid><Paper className="forge-card" p="lg"><Group justify="space-between" align="flex-start"><div><Text fw={850}>Help improve future plans</Text><Text size="sm" c="dimmed">Feedback creates a learning candidate. It never changes this revision or production behavior automatically.</Text></div><Badge color="teal" variant="light">Steward review required</Badge></Group><SimpleGrid cols={{ base: 1, md: 5 }} mt="md"><Select label="Rating" value={props.feedbackRating} onChange={props.setFeedbackRating} data={['1', '2', '3', '4', '5']} /><Textarea label="Correction or feedback" minRows={3} value={props.feedback} onChange={(event) => props.setFeedback(event.currentTarget.value)} placeholder="Explain what was correct or what a future plan should interpret differently." style={{ gridColumn: 'span 4' }} /></SimpleGrid><Group justify="flex-end" mt="sm"><Button variant="light" leftSection={<IconMessageCircle size={15} />} disabled={!props.feedback.trim()} loading={props.feedbackBusy} onClick={() => void props.onFeedback()}>Submit for steward review</Button></Group></Paper></Stack>;
}

function RevisionHistory({ detail }: { detail: RequirementDetail }) {
  return <Paper className="forge-card" p="lg"><Group justify="space-between"><div><Text fw={850}>Immutable revision history</Text><Text size="sm" c="dimmed">Material changes create a new fingerprint.</Text></div><Badge variant="light">{detail.revisionHistory.length}</Badge></Group><Timeline active={detail.revisionHistory.length} mt="md" bulletSize={24}>{detail.revisionHistory.map((item) => <Timeline.Item key={`${item.revisionNo}-${item.fingerprint}`} bullet={<IconHistory size={12} />} title={`Revision ${item.revisionNo} · ${human(item.status)}`}><Text size="sm">{item.materialReason || 'Requirement contract compiled'}</Text><Text size="xs" c="dimmed">{shortHash(item.fingerprint)} · {item.createdBy || 'system'} · {formatWhen(item.createdAt)}</Text></Timeline.Item>)}</Timeline></Paper>;
}

function AgentEvidence({ revision }: { revision: RequirementRevision }) {
  return <Paper className="forge-card" p="lg"><Group justify="space-between"><div><Text fw={850}>Agent role evidence</Text><Text size="sm" c="dimmed">Bounded specialist results, not separate chat windows.</Text></div><Badge variant="light">{revision.agentTrace.length} stages</Badge></Group><Stack gap="xs" mt="md">{revision.agentTrace.map((trace, index) => <div className="reqx-agent-row" key={`${trace.stage}-${index}`}><ThemeIcon size={28} variant="light"><IconRobot size={14} /></ThemeIcon><span><Text size="sm" fw={750}>{human(trace.role)} · {human(trace.stage)}</Text><Text size="xs" c="dimmed">{trace.summary || human(trace.status)}{trace.modelAssisted ? ` · ${trace.providerId || 'private model'} ${trace.modelName || ''}` : ' · deterministic compiler'}</Text></span><Badge size="xs" color={statusColor(trace.status)}>{human(trace.status)}</Badge></div>)}</Stack></Paper>;
}

function FindingsPanel({ findings }: { findings: RequirementFinding[] }) {
  if (!findings.length) return null;
  return <Paper className="forge-card" p="md"><Text fw={850}>Reviewer findings</Text><Stack gap="xs" mt="sm">{findings.map((finding) => <Alert key={finding.id} color={findingColor(finding)} title={`${human(finding.severity)} · ${finding.code}`}><Text size="sm">{finding.message}</Text><Text size="xs" mt={4}>{finding.remediation}</Text></Alert>)}</Stack></Paper>;
}

function StageHeader({ icon, title, description, count }: { icon: ReactNode; title: string; description: string; count: string }) {
  return <Group justify="space-between" align="flex-start"><Group gap="sm" wrap="nowrap"><ThemeIcon size={38} variant="light">{icon}</ThemeIcon><div><Text fw={850} size="lg">{title}</Text><Text size="sm" c="dimmed">{description}</Text></div></Group><Badge variant="light">{count}</Badge></Group>;
}

function ManifestFact({ label, value, detail }: { label: string; value: string; detail: string }) { return <Paper withBorder p="sm"><Text size="xs" fw={800} c="dimmed">{label.toUpperCase()}</Text><Text fw={850} size="lg" mt={3}>{value}</Text><Text size="xs" c="dimmed">{detail}</Text></Paper>; }
function PolicyFact({ title, status, detail }: { title: string; status: string; detail: string }) { return <Paper withBorder p="sm"><Text size="xs" fw={800} c="dimmed">{title.toUpperCase()}</Text><Badge mt={5} variant="light">{status}</Badge><Text size="xs" c="dimmed" mt={7}>{detail || 'No additional controls stated'}</Text></Paper>; }

function ContractRows({ values }: { values: JsonMap }) {
  return <Stack gap={0} mt="sm">{Object.entries(values).filter(([, value]) => value !== undefined && value !== null && value !== '').map(([key, value]) => <Group className="reqx-contract-row" justify="space-between" key={key} wrap="nowrap"><Text size="xs" c="dimmed">{human(key)}</Text><Text size="xs" fw={750} ta="right">{typeof value === 'object' ? pretty(value) : String(value)}</Text></Group>)}</Stack>;
}

function composeRequirementContent(draft: IntakeDraft) {
  return [
    `DESCRIPTION\n${draft.description.trim()}`,
    draft.acceptanceCriteria.trim() ? `ACCEPTANCE CRITERIA\n${draft.acceptanceCriteria.trim()}` : '',
    draft.outputRequest.trim() ? `REQUESTED OUTPUT\n${draft.outputRequest.trim()}` : ''
  ].filter(Boolean).join('\n\n');
}

function manifestBlockers(revision?: RequirementRevision | null) {
  if (!revision) return [];
  const manifest = revision.manifest;
  const values = [manifest.format.type, manifest.format.mediaType, ...revision.dataRequirements.map((item) => `${item.delivery.targetType} ${item.delivery.mediaType || ''} ${String(item.delivery.serialization || '')}`)].join(' ').toUpperCase();
  const blockers = [...manifest.blockers, ...revision.dataRequirements.flatMap((item) => item.delivery.blockers || [])]
    .map((blocker) => blockerExplanation(blocker, revision.findings));
  if (values.includes('XML')) blockers.push('XML/XSD output is not executable in the current engine. Choose a supported format or retain this request as blocked.');
  revision.dataRequirements.forEach((item) => {
    const mode = item.mode.toUpperCase();
    const target = item.delivery.targetType.toUpperCase();
    if (['EXTRACT', 'SUBSET', 'SUBSET_MASK', 'MASK'].some((value) => mode.includes(value)) && target !== 'DATABASE') {
      blockers.push('DataScope extract/subset/mask currently requires a database target; file and HTTP delivery are not yet executable.');
    }
  });
  return [...new Set(blockers.filter(Boolean))];
}

function blockerExplanation(value: string, findings: RequirementFinding[]) {
  const finding = findings.find((item) => item.code === value || item.id === value);
  if (finding) return `${finding.message}${finding.remediation ? ` ${finding.remediation}.` : ''}`;
  const known: Record<string, string> = {
    XML_NOT_EXECUTABLE: 'XML/XSD delivery is not executable in the current output engine. Choose a supported format or retain this request as blocked.',
    DATASCOPE_RECEIVER_UNSUPPORTED: 'Extract, subset, mask, and hybrid DataScope output currently supports database receivers only.',
    HTTPS_ENDPOINT_REQUIRED: 'HTTP API delivery requires an approved HTTPS endpoint.',
    ROOT_COUNT_REQUIRED: 'An exact positive root business-object count is required.'
  };
  return known[value] || value;
}

function redactedPreview(manifest: RequirementManifest) {
  const format = manifest.format.type.toUpperCase();
  const caseId = manifest.deliverables[0]?.testCaseId || 'TC-001';
  if (format.includes('CSV')) return `test_case_id,entity_handle,status\n${caseId},[generated-at-delivery],[redacted]`;
  if (format.includes('XML')) return `<testData>\n  <record testCase="${caseId}">[unsupported until XML/XSD delivery is implemented]</record>\n</testData>`;
  if (format.includes('JSON') || format.includes('API')) return pretty({ testCaseId: caseId, records: [{ entityHandle: '[generated-at-delivery]', governedFields: '[redacted]' }] });
  if (format.includes('SQL')) return `INSERT INTO [governed_target] (...) VALUES ([generated-at-delivery]);`;
  return `Destination: ${manifest.destination.locator || manifest.destination.type}\nEntity handle: [generated-at-delivery]\nValues: [redacted]`;
}

function schemaContract(manifest: RequirementManifest) {
  if (manifest.format.schemaContract != null) return pretty(manifest.format.schemaContract);
  if (manifest.format.type.toUpperCase().includes('XML')) return 'XSD is required but unsupported in the current engine.';
  return 'No external schema reference supplied; the approved entity/field contract remains authoritative.';
}

function sourceLabel(detail: RequirementDetail) { return detail.source.type === 'API' ? `Unverified normalized snapshot: ${detail.source.provider || 'External provider'} / ${detail.source.externalId || 'external item'}` : 'Manual entry'; }
function revisionNumber(revision: RequirementRevision) { return revision.revisionNo ?? revision.revision ?? 1; }
function shortHash(value?: string | null) { return value ? `${value.slice(0, 14)}${value.length > 14 ? '…' : ''}` : 'pending'; }
function stageDescription(index: number) { return ['Coverage', 'Counts & criteria', 'Outcome manifest', 'Fingerprint & approval'][index]; }
function displayValue(value: unknown) { if (value == null || value === '') return '(value not specified)'; return typeof value === 'object' ? pretty(value) : String(value); }
function pretty(value: unknown) { try { return typeof value === 'string' ? value : JSON.stringify(value, null, 2); } catch { return String(value); } }
function human(value: string) { return String(value || '').replace(/([a-z])([A-Z])/g, '$1 $2').replaceAll('_', ' ').toLowerCase().replace(/(^|\s)\S/g, (letter) => letter.toUpperCase()); }
function formatWhen(value?: string | null) { if (!value) return 'time not recorded'; try { return new Date(value).toLocaleString(); } catch { return value; } }
function statusColor(status: string) { const value = String(status || '').toUpperCase(); if (['APPROVED', 'READY', 'READY_FOR_REVIEW', 'DONE', 'PASSED', 'SUPPORTED'].includes(value)) return 'green'; if (['FAILED', 'REJECTED', 'BLOCKED', 'UNSUPPORTED'].includes(value)) return 'red'; if (['NEEDS_INPUT', 'PENDING', 'AWAITING_APPROVAL', 'WARNING'].includes(value)) return 'yellow'; if (['DRAFT', 'SUPERSEDED', 'CANCELED'].includes(value)) return 'gray'; return 'blue'; }
function strategyColor(mode: string) { const value = String(mode || '').toUpperCase(); if (value.includes('GENERATE')) return 'violet'; if (value.includes('HYBRID')) return 'indigo'; if (value.includes('MASK')) return 'orange'; return 'blue'; }
function findingColor(finding: RequirementFinding) { const value = finding.severity.toUpperCase(); return value === 'BLOCKER' || value === 'ERROR' ? 'red' : value === 'WARNING' ? 'yellow' : 'blue'; }
function httpsReferenceError(value: string) { const ref = value.trim(); if (!ref) return null; try { const parsed = new URL(ref); return parsed.protocol === 'https:' && !parsed.username && !parsed.password && !parsed.search && !parsed.hash ? null : 'Use an HTTPS reference without credentials, query parameters, or fragments'; } catch { return 'Enter a valid absolute HTTPS reference'; } }
function safeHttpsReference(value?: string | null) { if (!value || httpsReferenceError(value)) return null; try { return new URL(value).toString(); } catch { return null; } }
function safeEndpointText(value?: string | null) { if (!value) return undefined; try { const parsed = new URL(value); return parsed.protocol === 'https:' ? `${parsed.origin}${parsed.pathname}` : '[unsupported endpoint]'; } catch { return '[invalid endpoint]'; } }
function notifyError(title: string, error: unknown) { notifications.show({ color: 'red', title, message: error instanceof Error ? error.message : String(error) }); }
