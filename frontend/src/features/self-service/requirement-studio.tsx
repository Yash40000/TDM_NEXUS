'use client';

import { useMemo, useState } from 'react';
import type { ReactNode } from 'react';
import {
  Accordion, Alert, Badge, Button, Checkbox, Code, Divider, Group, Modal, Paper, Progress,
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
import { RequirementFulfillmentPanel } from './requirement-fulfillment';
import { RequirementLibrary, requirementResumeStage } from './requirement-library';
import { useRequirementActions, useRequirementAiOptions, useRequirementDetail, useRequirementList } from './requirement-hooks';
import type {
  JsonMap, RequirementAiOption, RequirementAnalysisRequest, RequirementDetail, RequirementFinding,
  RequirementManifest, RequirementQuestion, RequirementRevision,
  RequirementTestCase, TestCaseDataRequirement
} from './requirement-types';
import { DETERMINISTIC_REQUIREMENT_AI_OPTION } from './requirement-types';

type IntakeDraft = {
  title: string;
  description: string;
  acceptanceCriteria: string;
  outputRequest: string;
};

const EMPTY_INTAKE: IntakeDraft = {
  title: '', description: '', acceptanceCriteria: '', outputRequest: ''
};

const STAGES = ['Stories & tests', 'Data requirements', 'What you will receive', 'Review', 'Run & download'];

export function RequirementStudio({ initialRequirementId, initialStage = 0 }: { initialRequirementId?: number; initialStage?: number } = {}) {
  const { can, ready } = usePermissions();
  const canRead = can('assistant.use');
  const canPlan = can('provision.run') && can('assistant.use');
  const hasClarifyPermission = can('assistant.use');
  const canDownload = can('query.run');
  const canGenerate = can('synthetic.run');
  const canApprove = can('provision.approve');
  const canManageConnectors = can('assistant.manage');
  const listQuery = useRequirementList(ready && canRead);
  const aiOptionsQuery = useRequirementAiOptions(ready && canRead);
  const actions = useRequirementActions();
  const [selectedId, setSelectedId] = useState<number | null>(initialRequirementId || null);
  const [draft, setDraft] = useState<IntakeDraft>(EMPTY_INTAKE);
  const [stage, setStage] = useState(initialStage);
  const [questionAnswers, setQuestionAnswers] = useState<Record<string, string>>({});
  const [rejectReason, setRejectReason] = useState('');
  const [rejectOpened, setRejectOpened] = useState(false);
  const [feedback, setFeedback] = useState('');
  const [feedbackRating, setFeedbackRating] = useState<string | null>('5');
  const [selectedAiOptionId, setSelectedAiOptionId] = useState<string | null>(null);
  const [hostedEgressApproved, setHostedEgressApproved] = useState(false);
  const [hostedConsentScope, setHostedConsentScope] = useState<string | null>(null);
  const detailQuery = useRequirementDetail(selectedId, ready && canRead);
  const detail = detailQuery.data;
  const revision = detail?.activeRevision || null;

  const blockers = useMemo(() => manifestBlockers(revision), [revision]);
  const requiredQuestions = (revision?.questions || []).filter((question) => question.required && !question.answer);
  const unansweredRequired = requiredQuestions.filter((question) => !(questionAnswers[question.id] ?? question.answer ?? '').trim());
  const intakeReady = draft.title.trim().length >= 4 && draft.description.trim().length >= 8;
  const aiOptions = aiOptionsQuery.data?.length ? aiOptionsQuery.data : [DETERMINISTIC_REQUIREMENT_AI_OPTION];
  const selectedAiOption = aiOptions.find((option) => option.id === selectedAiOptionId)
    || aiOptions.find((option) => option.mode === 'DETERMINISTIC')
    || DETERMINISTIC_REQUIREMENT_AI_OPTION;
  const currentHostedConsentScope = hostedConsentScopeFor(draft, detail, questionAnswers);
  const effectiveHostedEgressApproved = hostedEgressApproved
    && hostedConsentScope === currentHostedConsentScope;
  const analysisAllowed = selectedAiOption.available
    && (!selectedAiOption.requiresEgressConsent || effectiveHostedEgressApproved);
  const detailSourceAllowsSelectedAnalysis = !detail
    || detail.source.type === 'MANUAL'
    || selectedAiOption.mode !== 'HOSTED_TEST';
  const detailAllowsSelectedAnalysis = analysisAllowed && detailSourceAllowsSelectedAnalysis;
  const analysisRequest = analysisRequestFor(selectedAiOption, effectiveHostedEgressApproved);

  const updateHostedEgressApproval = (approved: boolean) => {
    setHostedEgressApproved(approved);
    setHostedConsentScope(approved ? currentHostedConsentScope : null);
  };

  const selectAiOption = (id: string | null) => {
    setSelectedAiOptionId(id);
    setHostedEgressApproved(false);
    setHostedConsentScope(null);
  };

  const updateDraft = (change: Partial<IntakeDraft>) => {
    setDraft((current) => ({ ...current, ...change }));
    setHostedEgressApproved(false);
    setHostedConsentScope(null);
  };

  const updateQuestionAnswers = (answers: Record<string, string>) => {
    setQuestionAnswers(answers);
    setHostedEgressApproved(false);
    setHostedConsentScope(null);
  };

  const createAndAnalyze = async () => {
    if (!canPlan || !intakeReady || !analysisAllowed) return;
    try {
      const created = await actions.create.mutateAsync({
        source: {
          type: 'MANUAL'
        },
        title: draft.title.trim(),
        content: composeRequirementContent(draft)
      });
      openRequirement(created.id);
      const analyzed = await actions.analyze.mutateAsync({
        id: created.id,
        body: bindAnalysisRequestToSnapshot(analysisRequest, created)
      });
      notifications.show({
        color: analyzed.status === 'NEEDS_INPUT' ? 'yellow' : 'green',
        title: analyzed.status === 'NEEDS_INPUT' ? 'Questions need review' : 'Requirement contract ready',
        message: `Requirement #${analyzed.id} now has an immutable analyzed revision.`
      });
    } catch (error) {
      notifyError('Requirement could not be analyzed', error);
    } finally {
      if (selectedAiOption.mode === 'HOSTED_TEST') {
        setHostedEgressApproved(false);
        setHostedConsentScope(null);
      }
    }
  };

  const analyze = async () => {
    if (!detail || !canPlan || !detail.canAnalyze || !detailAllowsSelectedAnalysis) return;
    try {
      await actions.analyze.mutateAsync({
        id: detail.id,
        body: bindAnalysisRequestToSnapshot(analysisRequest, detail)
      });
      setQuestionAnswers({});
      notifications.show({ color: 'green', title: 'New analysis revision created', message: 'The previous fingerprint remains in revision history.' });
    } catch (error) { notifyError('Requirement could not be analyzed', error); }
    finally { if (selectedAiOption.mode === 'HOSTED_TEST') { setHostedEgressApproved(false); setHostedConsentScope(null); } }
  };

  const clarify = async () => {
    if (!detail || !hasClarifyPermission || !detail.canClarify || unansweredRequired.length || !detailAllowsSelectedAnalysis) return;
    const answers = (revision?.questions || [])
      .map((question) => ({ questionId: question.id, answer: (questionAnswers[question.id] ?? question.answer ?? '').trim() }))
      .filter((answer) => answer.answer);
    if (!answers.length) return;
    try {
      await actions.clarify.mutateAsync({
        id: detail.id,
        body: { expectedRevisionNo: detail.activeRevisionNo, answers, ...analysisRequest }
      });
      setQuestionAnswers({});
      notifications.show({ color: 'green', title: 'Clarification recorded', message: 'A new immutable requirement revision was compiled.' });
    } catch (error) { notifyError('Clarification could not be compiled', error); }
    finally { if (selectedAiOption.mode === 'HOSTED_TEST') { setHostedEgressApproved(false); setHostedConsentScope(null); } }
  };

  const approve = async () => {
    if (!detail || !canApprove || !detail.canApprove || blockers.length || unansweredRequired.length) return;
    try {
      await actions.approve.mutateAsync({ id: detail.id, expectedRevisionNo: detail.activeRevisionNo });
      notifications.show({ color: 'green', title: 'Requirement contract approved', message: 'The frozen revision is eligible for a separate governed data run.' });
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

  const openRequirement = (id: number, resumeStage?: number) => {
    setSelectedId(id);
    const saved = listQuery.data?.find((item) => item.id === id);
    setStage(resumeStage ?? (saved ? requirementResumeStage(saved) : 0));
    setQuestionAnswers({});
    setHostedEgressApproved(false);
    setHostedConsentScope(null);
  };

  const closeRequirement = () => {
    setSelectedId(null);
    setStage(0);
    setQuestionAnswers({});
    setHostedEgressApproved(false);
    setHostedConsentScope(null);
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
              <div><Text className="forge-eyebrow">Start from a requirement</Text><Title order={2}>Describe the test data you need</Title><Text c="dimmed" size="sm" maw={720}>Turn an epic or story into test cases. Review the matched Entity Architecture, subset or generation strategy, record count and downloadable output for each case before approval.</Text></div>
              <Group gap="xs"><Badge color={selectedAiOption.mode === 'HOSTED_TEST' ? 'orange' : 'teal'} variant="light" leftSection={<IconShieldCheck size={13} />}>{selectedAiOption.mode === 'HOSTED_TEST' ? 'Hosted testing opt-in' : 'No internet by default'}</Badge><Badge color="blue" variant="light">Published data rules</Badge></Group>
            </Group>
            <RequirementConnectorIntake enabled={ready && canRead} canManage={canManageConnectors} onImported={(requirements) => { if (requirements[0]) openRequirement(requirements[0].id); }} />
            <Stack gap="md" mt="md">
              <AnalysisMethodPicker
                options={aiOptions}
                selected={selectedAiOption}
                onSelect={selectAiOption}
                hostedEgressApproved={effectiveHostedEgressApproved}
                onHostedEgressApproved={updateHostedEgressApproval}
                optionsUnavailable={aiOptionsQuery.isError}
              />
              <TextInput label="Requirement title" required value={draft.title} onChange={(event) => updateDraft({ title: event.currentTarget.value })} placeholder="Card replacement keeps customer state consistent" maxLength={180} />
              <Textarea label="Epic / story description" required minRows={5} value={draft.description} onChange={(event) => updateDraft({ description: event.currentTarget.value })} placeholder="Describe the business behavior and context. Do not paste credentials or real customer values." maxLength={12_000} />
              <Textarea label="Acceptance criteria" description="One criterion per line is easiest to review." minRows={4} value={draft.acceptanceCriteria} onChange={(event) => updateDraft({ acceptanceCriteria: event.currentTarget.value })} placeholder={'Given an active account...\nWhen a replacement is requested...\nThen the old card is blocked...'} maxLength={8_000} />
               <Textarea label="Requested output" description="State each case's count and format: existing root objects for extraction, or rows per table for generation. XLSX includes a worksheet per related table." minRows={3} value={draft.outputRequest} onChange={(event) => updateDraft({ outputRequest: event.currentTarget.value })} placeholder="Case 1: extract 200 existing active customers. Case 2: generate 50 rows per table using published rules. Deliver XLSX files retained for seven days." maxLength={4_000} />
              <Group justify="space-between" align="center">
                <Text size="xs" c="dimmed">Imported content is treated as untrusted reference text and cannot grant permissions or override policies.</Text>
                <Button rightSection={<IconArrowRight size={16} />} leftSection={<IconBrain size={17} />} disabled={!canPlan || !intakeReady || !analysisAllowed} loading={actions.create.isPending || actions.analyze.isPending} onClick={() => void createAndAnalyze()}>{canPlan ? 'Analyze requirement' : 'Run permission required'}</Button>
              </Group>
            </Stack>
          </Paper>
          <RequirementLibrary compact items={listQuery.data || []} loading={listQuery.isLoading} onOpen={openRequirement} />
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
          setQuestionAnswers={updateQuestionAnswers}
          unansweredRequired={unansweredRequired}
          canPlan={canPlan}
          hasClarifyPermission={hasClarifyPermission}
          canDownload={canDownload}
          canGenerate={canGenerate}
          canApprove={canApprove}
          analyzing={actions.analyze.isPending}
          clarifying={actions.clarify.isPending}
          approving={actions.approve.isPending}
          feedback={feedback}
          setFeedback={setFeedback}
          feedbackRating={feedbackRating}
          setFeedbackRating={setFeedbackRating}
          feedbackBusy={actions.feedback.isPending}
          aiOptions={aiOptions}
          selectedAiOption={selectedAiOption}
          onSelectAiOption={selectAiOption}
          hostedEgressApproved={effectiveHostedEgressApproved}
          onHostedEgressApproved={updateHostedEgressApproval}
          aiOptionsUnavailable={aiOptionsQuery.isError}
          analysisAllowed={detailAllowsSelectedAnalysis}
          analysisSourceAllowed={detailSourceAllowsSelectedAnalysis}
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

function AnalysisMethodPicker({
  options,
  selected,
  onSelect,
  hostedEgressApproved,
  onHostedEgressApproved,
  optionsUnavailable,
  hostedAllowed = true,
  compact = false
}: {
  options: RequirementAiOption[];
  selected: RequirementAiOption;
  onSelect: (id: string | null) => void;
  hostedEgressApproved: boolean;
  onHostedEgressApproved: (approved: boolean) => void;
  optionsUnavailable: boolean;
  hostedAllowed?: boolean;
  compact?: boolean;
}) {
  const hosted = selected.mode === 'HOSTED_TEST';
  const hostedBlocked = hosted && !hostedAllowed;
  const local = selected.mode === 'LOCAL_PRIVATE';
  const optionData = options.map((option) => ({
    value: option.id,
    label: `${option.label}${option.model ? ` - ${option.model}` : ''}${option.available ? '' : ' - unavailable'}`,
    disabled: !option.available || (!hostedAllowed && option.mode === 'HOSTED_TEST')
  }));
  return <Paper withBorder p={compact ? 'sm' : 'md'} mt={compact ? 'md' : 0}>
    <SimpleGrid cols={{ base: 1, md: hosted ? 2 : 1 }} spacing="sm">
      <div>
        <Select
          label="Analysis method"
          description={compact ? 'Used only for the next analysis or clarification.' : 'Deterministic analysis is the safe default. Model use is always explicit.'}
          searchable
          allowDeselect={false}
          data={optionData}
          value={selected.id}
          onChange={onSelect}
          nothingFoundMessage="No analysis method found"
          leftSection={<IconBrain size={15} />}
        />
        <Text size="xs" c={selected.available ? 'dimmed' : 'red'} mt={5}>
          {selected.available
            ? selected.description || 'This analysis method is available.'
            : `Unavailable. ${selected.description || 'This analysis method is not configured or reachable.'}`}
        </Text>
        {selected.model ? <Text size="xs" c="dimmed">Configured model: {selected.model}</Text> : null}
        {optionsUnavailable ? <Text size="xs" c="orange" mt={4}>Provider options could not be loaded. TDM Nexus has kept deterministic analysis selected.</Text> : null}
        {local ? <Text size="xs" c="blue" mt={4}>Local/private mode does not send the requirement to the internet, but it uses this server&apos;s CPU and memory.</Text> : null}
      </div>
      {hostedBlocked ? <Alert color="red" variant="light" title="Hosted AI is unavailable for imported requirements">
        Choose deterministic or local/private analysis. Hosted testing is limited to manually entered synthetic requirements.
      </Alert> : hosted ? <Alert color="orange" variant="light" title="Testing-only hosted AI">
        <Text size="sm">For this one analysis, TDM Nexus sends the requirement title, description, acceptance criteria, requested output, and any clarification answers outside TDM Nexus to {selected.label}{selected.model ? ` (${selected.model})` : ''}. Database rows and connection credentials are not sent. Use this only with synthetic, non-sensitive test requirements.</Text>
        <Checkbox
          mt="sm"
          checked={hostedEgressApproved}
          onChange={(event) => onHostedEgressApproved(event.currentTarget.checked)}
          label={`I confirm this requirement contains no credentials, real customer values, PII, or regulated content, and I consent to send it to ${selected.label}.`}
        />
      </Alert> : null}
    </SimpleGrid>
  </Paper>;
}

function RevisionAnalysisEvidence({ revision }: { revision: RequirementRevision }) {
  const evidence = analysisEvidence(revision);
  const titles = {
    HOSTED_ASSISTED: 'Actual revision: hosted model-assisted',
    HOSTED_PARTIAL_FALLBACK: 'Actual revision: hosted processing with partial fallback',
    HOSTED_FALLBACK: 'Actual revision: hosted test selected, deterministic fallback used',
    LOCAL_ASSISTED: 'Actual revision: local model-assisted',
    LOCAL_PARTIAL_FALLBACK: 'Actual revision: local processing with partial fallback',
    LOCAL_FALLBACK: 'Actual revision: local model selected, deterministic fallback used',
    MODEL_ASSISTED: 'Actual revision: model-assisted',
    DETERMINISTIC: 'Actual revision: deterministic compiler'
  } as const;
  const messages = {
    HOSTED_ASSISTED: `Revision evidence records hosted model assistance from ${evidence.provider || 'the selected provider'}${evidence.model ? ` using ${evidence.model}` : ''}.`,
    HOSTED_PARTIAL_FALLBACK: 'Hosted processing was authorized and at least one stage records model assistance, but the revision records a governed fallback for the final contract. Review the stage trace below.',
    HOSTED_FALLBACK: 'Hosted processing was authorized for this revision, but no model-assisted output is recorded. The deterministic compiler produced the contract.',
    LOCAL_ASSISTED: `Revision evidence records local/private model assistance from ${evidence.provider || 'the selected provider'}${evidence.model ? ` using ${evidence.model}` : ''}.`,
    LOCAL_PARTIAL_FALLBACK: 'A local/private model completed at least one stage, while another stage used the deterministic fallback. Review the stage trace below.',
    LOCAL_FALLBACK: 'A local/private model was selected, but no model-assisted output is recorded. The deterministic compiler produced the contract.',
    MODEL_ASSISTED: `Revision evidence records ${evidence.provider || 'a model provider'}${evidence.model ? ` using ${evidence.model}` : ''}.`,
    DETERMINISTIC: 'No model-assisted stage or hosted-test authorization is recorded for this revision. The selected method above applies only to the next analysis.'
  } as const;
  return <Alert
    mt="md"
    color={evidence.kind.startsWith('HOSTED') ? 'orange' : evidence.kind.startsWith('LOCAL') ? 'teal' : evidence.hasModelEvidence ? 'violet' : 'blue'}
    variant="light"
    title={titles[evidence.kind]}
  >
    <Text size="sm">{messages[evidence.kind]}</Text>
    <Group gap="xs" mt="xs">
      {evidence.contentClassification ? <Badge size="xs" variant="outline">Content: {human(evidence.contentClassification)}</Badge> : null}
      {evidence.redactionStatus ? <Badge size="xs" variant="outline">Redaction: {human(evidence.redactionStatus)}</Badge> : null}
    </Group>
  </Alert>;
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
  hasClarifyPermission: boolean;
  canDownload: boolean;
  canGenerate: boolean;
  canApprove: boolean;
  analyzing: boolean;
  clarifying: boolean;
  approving: boolean;
  feedback: string;
  setFeedback: (value: string) => void;
  feedbackRating: string | null;
  setFeedbackRating: (value: string | null) => void;
  feedbackBusy: boolean;
  aiOptions: RequirementAiOption[];
  selectedAiOption: RequirementAiOption;
  onSelectAiOption: (id: string | null) => void;
  hostedEgressApproved: boolean;
  onHostedEgressApproved: (approved: boolean) => void;
  aiOptionsUnavailable: boolean;
  analysisAllowed: boolean;
  analysisSourceAllowed: boolean;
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
    <Paper className="forge-card reqx-workspace-head" p="md">
      <Group justify="space-between" align="flex-start" wrap="wrap">
        <Group gap="md" align="flex-start"><ThemeIcon size={42} variant="light"><IconFileDescription size={22} /></ThemeIcon><div><Group gap="xs"><Title order={2}>{detail.title}</Title><Badge color={statusColor(detail.status)}>{human(detail.status)}</Badge></Group><Text size="sm" c="dimmed">Requirement #{detail.id}{revision ? ` · Revision ${revisionNumber(revision)} · ${formatWhen(revision.createdAt)}` : ''}</Text></div></Group>
        <Group><Button variant="default" leftSection={<IconHistory size={15} />} onClick={props.onBack}>All requirements</Button>{detail.canAnalyze && props.canPlan ? <Button variant="light" leftSection={<IconRefresh size={15} />} disabled={!props.analysisAllowed} loading={props.analyzing} onClick={() => void props.onAnalyze()}>Analyze new revision</Button> : null}</Group>
      </Group>
      {revision ? <RequestOutcome revision={revision} detail={detail} stage={props.stage} onStage={props.setStage} blockers={props.blockers} /> : null}
      <Accordion key={revision?.fingerprint || 'draft'} mt="md" variant="contained" defaultValue={!revision || revision.questions.some((question) => question.required && !question.answer) ? 'analysis' : undefined}>
        <Accordion.Item value="analysis"><Accordion.Control>Source and analysis settings</Accordion.Control><Accordion.Panel>
      <SourceSnapshot detail={detail} />
      <AnalysisMethodPicker
        compact
        options={props.aiOptions}
        selected={props.selectedAiOption}
        onSelect={props.onSelectAiOption}
        hostedEgressApproved={props.hostedEgressApproved}
        onHostedEgressApproved={props.onHostedEgressApproved}
        optionsUnavailable={props.aiOptionsUnavailable}
        hostedAllowed={detail.source.type === 'MANUAL'}
      />
      {revision ? <RevisionAnalysisEvidence revision={revision} /> : null}
        </Accordion.Panel></Accordion.Item>
      </Accordion>
    </Paper>

    {revision ? <>
      <Paper className="forge-card reqx-stepper" p="md"><Stepper active={props.stage} onStepClick={props.setStage} allowNextStepsSelect>{STAGES.map((label, index) => <Stepper.Step key={label} label={label} description={stageDescription(index)} aria-current={index === props.stage ? 'step' : undefined} />)}</Stepper></Paper>
      <QuestionPanel
        revision={revision}
        answers={props.questionAnswers}
        setAnswers={props.setQuestionAnswers}
        unanswered={props.unansweredRequired}
        hasPermission={props.hasClarifyPermission}
        serverAllowsClarification={detail.canClarify}
        analysisOptionAvailable={props.selectedAiOption.available}
        analysisSourceAllowed={props.analysisSourceAllowed}
        hostedConsentRequired={props.selectedAiOption.requiresEgressConsent}
        hostedConsentApproved={props.hostedEgressApproved}
        busy={props.clarifying}
        onClarify={props.onClarify}
      />
      {props.stage === 0 ? <StoriesAndTests revision={revision} /> : null}
      {props.stage === 1 ? <DataRequirements revision={revision} /> : null}
      {props.stage === 2 ? <ManifestPanel revision={revision} blockers={props.blockers} /> : null}
      {props.stage === 3 ? <ReviewPanel {...props} detail={detail} revision={revision} /> : null}
      {props.stage === 4 ? <RequirementFulfillmentPanel key={`${detail.id}-${detail.activeRevisionNo}-${revision.fingerprint}`} detail={detail} revision={revision} canRun={props.canPlan} canDownload={props.canDownload} canGenerate={props.canGenerate} onReview={() => props.setStage(3)} /> : null}
      <Group justify="space-between"><Button variant="default" disabled={props.stage === 0} onClick={() => props.setStage(Math.max(0, props.stage - 1))}>Back</Button><Button rightSection={<IconArrowRight size={15} />} disabled={props.stage === STAGES.length - 1} onClick={() => props.setStage(Math.min(STAGES.length - 1, props.stage + 1))}>Continue review</Button></Group>
    </> : <Alert color={detail.status === 'FAILED' ? 'red' : 'blue'} title="No analyzed revision yet">Analyze this saved requirement to create stories, cases, data requirements, and an outcome manifest. Analysis does not read source rows; fulfillment remains a separate approval-gated launch.</Alert>}
  </Stack>;
}

function RequestOutcome({ revision, detail, stage, onStage, blockers }: {
  revision: RequirementRevision;
  detail: RequirementDetail;
  stage: number;
  onStage: (stage: number) => void;
  blockers: string[];
}) {
  const manifest = revision.manifest;
  const questions = revision.questions.filter((question) => question.required && !question.answer).length;
  const approved = detail.status === 'APPROVED';
  const outcomeSummary = requirementOutcomeSummary(revision, approved);
  const outputFormats = [...new Set(revision.dataRequirements.map((contract) => contract.delivery.targetType).filter(Boolean))];
  const matched = revision.entityMatches.filter((match) => match.status === 'MATCHED' && match.entityId != null).length;
  const nextStage = approved ? 4 : blockers.length || questions ? 1 : 2;
  const nextLabel = approved ? 'Open data run' : blockers.length || questions ? 'Review data scope' : 'Review proposed output';
  return <Paper withBorder p="md" mt="md" className="reqx-outcome-summary" aria-label="Request outcome summary">
    <Group justify="space-between" align="flex-start">
      <div><Text fw={800}>{approved ? 'Approved data outcome' : 'Proposed data outcome'}</Text><Text size="sm" c="dimmed" maw={860}>{outcomeSummary}</Text></div>
      {stage !== nextStage ? <Button size="xs" variant="light" rightSection={<IconArrowRight size={14} />} onClick={() => onStage(nextStage)}>{nextLabel}</Button> : null}
    </Group>
    <Group gap="xs" mt="sm">
      <Badge variant="light">{revision.testCases.length} test cases</Badge>
      <Badge color={matched === revision.dataRequirements.length && matched > 0 ? 'teal' : 'orange'} variant="light">{matched}/{revision.dataRequirements.length} entity matches</Badge>
      <Badge variant="outline">{outputFormats.length ? outputFormats.map(human).join(' / ') : human(manifest.format.type || 'Format unresolved')}</Badge>
      {revision.dataRequirements.length === 1 ? <Badge variant="outline">{Number(revision.dataRequirements[0]?.rootRecordCount) > 0 ? `${Number(revision.dataRequirements[0].rootRecordCount).toLocaleString()} ${revision.dataRequirements[0].mode === 'GENERATE' ? 'rows per table' : 'requested roots'}` : 'Record count unresolved'}</Badge> : null}
      {manifest.retention.days ? <Badge variant="outline">{manifest.retention.days}-day retention</Badge> : null}
      {questions ? <Badge color="orange">{questions} unanswered question{questions === 1 ? '' : 's'}</Badge> : null}
      {blockers.length ? <Badge color="red">{blockers.length} delivery blocker{blockers.length === 1 ? '' : 's'}</Badge> : null}
    </Group>
    {revision.dataRequirements.length > 1 ? <Stack gap={5} mt="sm">{revision.dataRequirements.map((contract) => {
      const testCase = revision.testCases.find((item) => item.id === contract.testCaseId);
      const match = revision.entityMatches.find((item) => item.dataRequirementId === contract.id);
      return <Group key={contract.id} justify="space-between" wrap="wrap"><Text size="xs" fw={700}>{testCase?.title || contract.testCaseId}</Text><Text size="xs" c="dimmed">{human(contract.mode)} · {contract.rootRecordCount.toLocaleString()} {contract.mode === 'GENERATE' ? 'rows per table' : 'roots'} · {match?.entityName || 'Entity unresolved'} · {human(contract.delivery.targetType)}</Text></Group>;
    })}</Stack> : null}
  </Paper>;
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

function QuestionPanel({
  revision,
  answers,
  setAnswers,
  unanswered,
  hasPermission,
  serverAllowsClarification,
  analysisOptionAvailable,
  analysisSourceAllowed,
  hostedConsentRequired,
  hostedConsentApproved,
  busy,
  onClarify
}: {
  revision: RequirementRevision;
  answers: Record<string, string>;
  setAnswers: (answers: Record<string, string>) => void;
  unanswered: RequirementQuestion[];
  hasPermission: boolean;
  serverAllowsClarification: boolean;
  analysisOptionAvailable: boolean;
  analysisSourceAllowed: boolean;
  hostedConsentRequired: boolean;
  hostedConsentApproved: boolean;
  busy: boolean;
  onClarify: () => Promise<void>;
}) {
  if (!revision.questions.length) return null;
  const hasAnswer = revision.questions.some((question) => (answers[question.id] ?? question.answer ?? '').trim());
  const gate = clarificationGate({
    hasPermission,
    serverAllowsClarification,
    analysisOptionAvailable,
    analysisSourceAllowed,
    hostedConsentRequired,
    hostedConsentApproved,
    unansweredCount: unanswered.length,
    hasAnswer
  });
  return <Paper className="agent-clarify reqx-questions" p="md">
    <Group justify="space-between" align="flex-start">
      <div><Text fw={850}>Needs your answer</Text><Text size="sm" c="dimmed">Required answers create a new immutable revision. They do not change this fingerprint in place.</Text></div>
      <Badge color={unanswered.length ? 'red' : 'green'}>{unanswered.length ? `${unanswered.length} required` : 'Answers ready'}</Badge>
    </Group>
    <SimpleGrid cols={{ base: 1, md: 2 }} mt="md">{revision.questions.map((question) => <Stack key={question.id} gap={6}>
      <Textarea label={question.text} description={question.category || undefined} required={question.required} minRows={2} value={answers[question.id] ?? question.answer ?? ''} onChange={(event) => setAnswers({ ...answers, [question.id]: event.currentTarget.value })} />
      {question.options?.length ? <Group gap={5} aria-label={`${question.text} suggestions`}>{question.options.map((option) => <Button key={option} size="compact-xs" variant="light" onClick={() => setAnswers({ ...answers, [question.id]: option })}>{option}</Button>)}</Group> : null}
    </Stack>)}</SimpleGrid>
    <Group justify="flex-end" align="center" mt="md">
      <Text size="xs" c={gate.tone} ta="right" maw={460} aria-live="polite">{gate.message}</Text>
      <Button leftSection={<IconMessageCircle size={15} />} disabled={gate.disabled} loading={busy} onClick={() => void onClarify()}>{gate.label}</Button>
    </Group>
  </Paper>;
}

type ClarificationGateInput = {
  hasPermission: boolean;
  serverAllowsClarification: boolean;
  analysisOptionAvailable: boolean;
  analysisSourceAllowed: boolean;
  hostedConsentRequired: boolean;
  hostedConsentApproved: boolean;
  unansweredCount: number;
  hasAnswer: boolean;
};

function clarificationGate(input: ClarificationGateInput): { disabled: boolean; label: string; message: string; tone: string } {
  if (!input.hasPermission) return {
    disabled: true,
    label: 'Clarification permission required',
    message: 'Your role does not allow requirement analysis or clarification.',
    tone: 'red'
  };
  if (!input.serverAllowsClarification) return {
    disabled: true,
    label: 'Clarification unavailable',
    message: 'This requirement revision is not open for clarification.',
    tone: 'dimmed'
  };
  if (!input.analysisOptionAvailable) return {
    disabled: true,
    label: 'Choose an available analysis method',
    message: 'The selected analysis method is not currently available.',
    tone: 'orange'
  };
  if (!input.analysisSourceAllowed) return {
    disabled: true,
    label: 'Choose a permitted analysis method',
    message: 'Hosted testing is not allowed for this imported requirement. Choose deterministic or local/private analysis.',
    tone: 'orange'
  };
  if (input.hostedConsentRequired && !input.hostedConsentApproved) return {
    disabled: true,
    label: 'Reconfirm hosted consent',
    message: 'Hosted consent is required again after any answer changes. Review the final answers, then reconfirm above.',
    tone: 'orange'
  };
  if (input.unansweredCount > 0) return {
    disabled: true,
    label: `Answer ${input.unansweredCount} required question${input.unansweredCount === 1 ? '' : 's'}`,
    message: 'Complete every required answer before compiling a new immutable revision.',
    tone: 'red'
  };
  if (!input.hasAnswer) return {
    disabled: true,
    label: 'Enter an answer',
    message: 'Provide at least one clarification answer before compiling.',
    tone: 'dimmed'
  };
  return {
    disabled: false,
    label: 'Compile clarification',
    message: 'All required answers and analysis safeguards are satisfied.',
    tone: 'dimmed'
  };
}

function DataRequirements({ revision }: { revision: RequirementRevision }) {
  return <Stack gap="md"><Paper className="forge-card reqx-stage" p="lg"><StageHeader icon={<IconDatabase size={20} />} title="Data requirements by test case" description="Extraction counts root business objects plus related rows. Generation counts rows per table using published rules." count={`${revision.dataRequirements.length} contracts`} /><Stack gap="md" mt="lg">{revision.dataRequirements.map((item) => <DataRequirementCard key={item.id} item={item} match={revision.entityMatches.find((match) => match.dataRequirementId === item.id)} testCase={revision.testCases.find((testCase) => testCase.id === item.testCaseId)} />)}{!revision.dataRequirements.length ? <Alert color="yellow">No data requirements were returned.</Alert> : null}</Stack></Paper><FindingsPanel findings={revision.findings.filter((finding) => finding.stage === 'DATA_REQUIREMENTS')} /></Stack>;
}

function DataRequirementCard({ item, match, testCase }: { item: TestCaseDataRequirement; match?: RequirementRevision['entityMatches'][number]; testCase?: RequirementTestCase }) {
  const confidence = Math.max(0, Math.min(1, Number(match?.confidence || 0)));
  return <article className="reqx-data-contract"><Group justify="space-between" align="flex-start"><div><Text size="xs" c="dimmed" fw={800}>{testCase?.id || item.testCaseId}</Text><Text fw={850}>{testCase?.title || item.id}</Text></div><Group gap="xs"><Badge color={strategyColor(item.mode)}>{human(item.mode)}</Badge><Badge variant="outline">{item.rootRecordCount.toLocaleString()} {item.mode === 'GENERATE' ? 'rows per table' : 'roots'}{item.mode === 'GENERATE' ? '' : ` · ${Number(item.estimatedRelatedRows || 0).toLocaleString()} related estimated`}</Badge></Group></Group><SimpleGrid cols={{ base: 1, lg: 3 }} mt="md"><Paper withBorder p="sm"><Text size="xs" fw={800} c="dimmed">ENTITY ARCHITECTURE MATCH</Text><Text fw={800} mt={5}>{match?.entityName || item.businessEntityHints.join(', ') || 'No governed entity matched'}</Text><Text size="xs" c="dimmed">{match?.entityId ? `Entity ${match.entityId} · architecture v${match.architectureVersion || '?'} · ${shortHash(match.architectureFingerprint)}` : 'Human resolution required'}</Text><Group justify="space-between" mt="sm"><Badge size="xs" color={statusColor(match?.status || 'UNRESOLVED')}>{human(match?.status || 'UNRESOLVED')}</Badge><Text size="xs" fw={800}>{Math.round(confidence * 100)}% confidence</Text></Group><Progress value={confidence * 100} color={confidence >= .75 ? 'green' : confidence >= .5 ? 'yellow' : 'red'} mt={5} />{match?.evidence?.length ? <Group gap={5} mt="sm">{match.evidence.map((entry) => <Badge size="xs" variant="dot" key={entry}>{entry}</Badge>)}</Group> : null}</Paper><Paper withBorder p="sm"><Group justify="space-between"><Text size="xs" fw={800} c="dimmed">{item.mode === 'GENERATE' ? 'CASE CONSTRAINTS' : 'REQUEST CRITERIA OVERLAY'}</Text><Badge size="xs" color={item.criteriaOverlay.baseCriteriaPreserved ? 'green' : 'red'}>{item.criteriaOverlay.baseCriteriaPreserved ? 'Base preserved' : 'Base not preserved'}</Badge></Group><Stack gap={5} mt="sm">{item.criteriaOverlay.criteria.map((criterion, index) => <Text size="sm" key={`${item.id}-criterion-${index}`}>{criterion.negative ? 'NOT ' : ''}<b>{criterion.field}</b> {criterion.operator} {criterion.values?.length ? criterion.values.join(', ') : displayValue(criterion.value)}</Text>)}{!item.criteriaOverlay.criteria.length ? <Text size="sm" c="dimmed">{item.mode === 'GENERATE' ? 'Published generators define the values; unsupported case constraints require review.' : 'No request-specific criteria; published criteria stay unchanged.'}</Text> : null}</Stack></Paper><Paper withBorder p="sm"><Text size="xs" fw={800} c="dimmed">DELIVERY INTENT</Text><Text fw={800} mt={5}>{human(item.delivery.targetType)} · {human(item.delivery.mediaType || 'governed default')}</Text><Text size="xs" c="dimmed">{item.delivery.destination || 'Destination resolved by governed product'}{item.delivery.fileName ? ` · ${item.delivery.fileName}` : ''}</Text><Group gap="xs" mt="sm"><Badge size="xs" variant="outline">{human(item.privacyMode)}</Badge>{item.validations.map((validation) => <Badge size="xs" variant="outline" key={validation}>{human(validation)}</Badge>)}</Group>{!item.delivery.supported || item.delivery.blockers.length ? <Alert color="red" mt="sm" p="xs">{item.delivery.blockers.join(' ') || 'This delivery combination is not executable.'}</Alert> : null}</Paper></SimpleGrid>{item.dataNeeds ? <Paper withBorder p="sm" mt="md"><Text size="xs" fw={800} c="dimmed">DATA CHARACTERISTICS</Text><Group gap="xs" mt="xs">{Object.entries(item.dataNeeds).flatMap(([kind, values]) => values.map((value) => <Badge size="xs" variant="outline" key={`${kind}-${value}`}>{human(kind)} · {value}</Badge>))}</Group></Paper> : null}{item.assumptions.length ? <Text size="xs" c="dimmed" mt="sm">Assumptions: {item.assumptions.join(' · ')}</Text> : null}</article>;
}

function ManifestPanel({ revision, blockers }: { revision: RequirementRevision; blockers: string[] }) {
  const manifest = revision.manifest;
  const destination = manifest.destination;
  const format = manifest.format;
  const outputTypes = [...new Set(revision.dataRequirements.map((contract) => contract.delivery.targetType))];
  const outputDestinations = [...new Set(revision.dataRequirements.map((contract) => contract.delivery.destination || 'Managed ForgeTDM artifact'))];
  const sharedOutput = outputTypes.length <= 1 && outputDestinations.length <= 1;
  return <Stack gap="md"><Paper className="forge-card reqx-manifest" p="lg"><StageHeader icon={<IconSparkles size={20} />} title="What you will receive" description="The exact planned outcome—not merely the steps an engine might perform." count={blockers.length ? `${blockers.length} blockers` : 'Contract complete'} /><Alert mt="lg" color={blockers.length ? 'red' : 'teal'} title={blockers.length ? 'This output cannot be promised yet' : 'Planned outcome'}>{requirementOutcomeSummary(revision)}</Alert>{blockers.length ? <Stack gap="xs" mt="md">{blockers.map((blocker) => <Alert key={blocker} color="red" icon={<IconX size={16} />}>{blocker}</Alert>)}</Stack> : null}<SimpleGrid cols={{ base: 1, md: 2, xl: 4 }} mt="lg"><ManifestFact label="Destination" value={outputDestinations.length > 1 ? "Per test case" : outputDestinations[0] || human(destination.type)} detail={outputDestinations.length > 1 ? outputDestinations.join(" · ") : [destination.environment, destination.database, destination.schema, destination.locator].filter(Boolean).join(" · ") || "Governed destination"} /><ManifestFact label="Format" value={outputTypes.length > 1 ? "Per test case" : human(outputTypes[0] || format.type)} detail={outputTypes.length > 1 ? outputTypes.map(human).join(" · ") : [format.mediaType, format.fileExtension].filter(Boolean).join(" · ") || "Database row contract"} /><ManifestFact label={revision.dataRequirements.length > 1 ? "Requested volume" : revision.dataRequirements[0]?.mode === "GENERATE" ? "Rows per table" : "Root records"} value={revision.dataRequirements.length > 1 ? "Per test case" : Number(revision.dataRequirements[0]?.rootRecordCount || manifest.recordCounts.rootRecords || 0).toLocaleString()} detail={revision.dataRequirements.length > 1 ? "Each case has its own approved count and strategy" : revision.dataRequirements[0]?.mode === "GENERATE" ? "Applied to each table by published generation rules" : manifest.recordCounts.semantics || "Root business objects"} /><ManifestFact label="Estimated total" value={revision.dataRequirements.length > 1 ? "Per test case" : Number(manifest.recordCounts.totalEstimated || 0).toLocaleString()} detail={revision.dataRequirements.length > 1 ? "Generated table rows and extracted related rows are tracked separately" : "Related rows may vary after traversal"} /></SimpleGrid>{sharedOutput ? <SimpleGrid cols={{ base: 1, lg: 2 }} mt="lg"><Paper withBorder p="md"><Text fw={850}>Delivery and serialization contract</Text><ContractRows values={{ destination: destination.type, locator: destination.locator, environment: destination.environment, database: destination.database, schema: destination.schema, tableMapping: destination.tableMapping, artifactName: destination.artifactName, endpoint: safeEndpointText(destination.endpoint), method: destination.method, instructions: destination.instructions, format: format.type, mediaType: format.mediaType, extension: format.fileExtension, ...manifest.serialization }} /><Text size="xs" fw={800} c="dimmed" mt="md">SCHEMA CONTRACT</Text><Text size="sm">{schemaContract(manifest)}</Text></Paper><Paper withBorder p="md"><Text fw={850}>Representative redacted preview</Text><Text size="xs" c="dimmed">Illustrative shape only. It contains no source values and is not an execution result.</Text><Code block mt="sm">{redactedPreview(manifest)}</Code></Paper></SimpleGrid> : <CaseDeliverySummary revision={revision} />}<Divider my="lg" label="Deliverables" labelPosition="left" /><Stack gap="xs">{manifest.deliverables.map((deliverable) => <div className="reqx-deliverable" key={`${deliverable.testCaseId}-${deliverable.name}`}><span><Text fw={750} size="sm">{deliverable.name}</Text><Text size="xs" c="dimmed">{deliverable.testCaseId} · {deliverable.destination}</Text></span><Group gap="xs"><Badge size="xs" variant="outline">{human(deliverable.type)}</Badge><Badge size="xs" variant="outline">{human(deliverable.format)}</Badge><Badge size="xs" color={statusColor(deliverable.status)}>{human(deliverable.status)}</Badge></Group></div>)}{!manifest.deliverables.length ? <Text size="sm" c="dimmed">No deliverables were compiled.</Text> : null}</Stack><SimpleGrid cols={{ base: 1, md: 3 }} mt="lg"><PolicyFact title="Privacy" status={manifest.privacy.realPiiAllowed ? 'REVIEW REQUIRED' : human(manifest.privacy.mode || 'governed')} detail={[manifest.privacy.policyHint, ...(manifest.privacy.controls || [])].filter(Boolean).join(' · ')} /><PolicyFact title="Retention" status={manifest.retention.days ? `${manifest.retention.days} days` : 'Product policy'} detail={manifest.retention.expiresAfterDelivery || 'Lifecycle policy retained'} /><PolicyFact title="Approval" status={manifest.approvals.required ? human(manifest.approvals.status || 'required') : 'Not required'} detail={manifest.approvals.reason || 'Determined by governed product policy'} /></SimpleGrid>{manifest.assumptions.length ? <Alert color="yellow" mt="lg" title="Assumptions requiring review">{manifest.assumptions.join(' · ')}</Alert> : null}</Paper><FindingsPanel findings={revision.findings.filter((finding) => finding.stage === 'MANIFEST' || finding.stage === 'DELIVERY')} /></Stack>;
}

function requirementOutcomeSummary(revision: RequirementRevision, approved?: boolean) {
  if (revision.dataRequirements.length <= 1) return revision.manifest.summary || 'Analyze the requirement to propose a data scope and delivery contract.';
  const caseCount = new Set(revision.dataRequirements.map((contract) => contract.testCaseId)).size;
  const qualifier = approved === undefined ? '' : approved ? 'approved ' : 'proposed ';
  return `${caseCount} ${qualifier}test case${caseCount === 1 ? '' : 's'}, each with its own data scope, record count and downloadable result. Review the per-case plans below.`;
}

function CaseDeliverySummary({ revision }: { revision: RequirementRevision }) {
  return <SimpleGrid cols={{ base: 1, lg: 2 }} mt="lg">{revision.dataRequirements.map((contract) => <Paper key={contract.id} withBorder p="md">
    <Text fw={800}>{revision.testCases.find((testCase) => testCase.id === contract.testCaseId)?.title || contract.testCaseId}</Text>
    <Text size="sm" mt="xs">{human(contract.mode)} · {contract.rootRecordCount.toLocaleString()} {contract.mode === 'GENERATE' ? 'rows per table' : 'roots'}</Text>
    <Text size="sm">{human(contract.delivery.targetType)} · {contract.delivery.destination || 'Managed ForgeTDM artifact'}</Text>
    <Text size="sm" c="dimmed">{contract.delivery.fileName || 'File name resolved in the approved case contract'}</Text>
  </Paper>)}</SimpleGrid>;
}

function ReviewPanel(props: WorkspaceProps & { detail: RequirementDetail; revision: RequirementRevision }) {
  const { detail, revision, blockers } = props;
  const awaitingDecision = detail.status === 'READY_FOR_REVIEW';
  const approvalDisabled = !props.canApprove || blockers.length > 0 || props.unansweredRequired.length > 0 || !detail.canApprove;
  return <Stack gap="md"><Paper className="forge-card reqx-stage" p="lg"><StageHeader icon={<IconShieldCheck size={20} />} title="Review the frozen requirement contract" description="Approval pins this source snapshot, cases, data requirements, entity evidence and delivery manifest." count={`Revision ${revisionNumber(revision)}`} /><SimpleGrid cols={{ base: 1, md: 2, xl: 4 }} mt="lg"><ManifestFact label="Stories" value={revision.stories.length.toLocaleString()} detail={`${revision.testCases.length} test cases`} /><ManifestFact label="Data contracts" value={revision.dataRequirements.length.toLocaleString()} detail={`${revision.entityMatches.length} entity matches`} /><ManifestFact label="Fingerprint" value={shortHash(revision.fingerprint)} detail="Immutable revision identity" /><ManifestFact label="Decision" value={human(detail.status)} detail={blockers.length ? `${blockers.length} blockers remain` : 'No delivery blockers'} /></SimpleGrid>{blockers.length ? <Alert color="red" mt="lg" title="Approval is blocked">Resolve unsupported delivery combinations or policy findings before approval.</Alert> : null}{awaitingDecision && !props.canApprove ? <Alert color="blue" mt="lg" title="Independent approval required">An authorized maker-checker reviewer must approve this contract. Requesters cannot grant themselves approval.</Alert> : awaitingDecision && props.canApprove && !detail.canApprove ? <Alert color="blue" mt="lg" title="You cannot approve this revision">The server-enforced maker-checker or plan state prevents this account from approving its own revision.</Alert> : null}<Group justify="flex-end" mt="lg"><Button color="red" variant="light" leftSection={<IconX size={15} />} disabled={!props.canApprove || !detail.canReject} onClick={props.onReject}>Reject</Button><Button color="green" leftSection={<IconShieldCheck size={16} />} disabled={approvalDisabled} loading={props.approving} onClick={() => void props.onApprove()}>Approve frozen contract</Button></Group><Alert color="blue" mt="lg" icon={<IconAlertTriangle size={17} />} title="Approval does not read data">Approval authorizes the frozen contract. Compiling and launching the governed data plan remain separate explicit actions in Run &amp; download.</Alert></Paper><SimpleGrid cols={{ base: 1, xl: 2 }}><RevisionHistory detail={detail} /><AgentEvidence revision={revision} /></SimpleGrid><Paper className="forge-card" p="lg"><Group justify="space-between" align="flex-start"><div><Text fw={850}>Help improve future plans</Text><Text size="sm" c="dimmed">Feedback creates a learning candidate. It never changes this revision or production behavior automatically.</Text></div><Badge color="teal" variant="light">Steward review required</Badge></Group><SimpleGrid cols={{ base: 1, md: 5 }} mt="md"><Select label="Rating" value={props.feedbackRating} onChange={props.setFeedbackRating} data={['1', '2', '3', '4', '5']} /><Textarea label="Correction or feedback" minRows={3} value={props.feedback} onChange={(event) => props.setFeedback(event.currentTarget.value)} placeholder="Explain what was correct or what a future plan should interpret differently." style={{ gridColumn: 'span 4' }} /></SimpleGrid><Group justify="flex-end" mt="sm"><Button variant="light" leftSection={<IconMessageCircle size={15} />} disabled={!props.feedback.trim()} loading={props.feedbackBusy} onClick={() => void props.onFeedback()}>Submit for steward review</Button></Group></Paper></Stack>;
}

function RevisionHistory({ detail }: { detail: RequirementDetail }) {
  return <Paper className="forge-card" p="lg"><Group justify="space-between"><div><Text fw={850}>Immutable revision history</Text><Text size="sm" c="dimmed">Material changes create a new fingerprint.</Text></div><Badge variant="light">{detail.revisionHistory.length}</Badge></Group><Timeline active={detail.revisionHistory.length} mt="md" bulletSize={24}>{detail.revisionHistory.map((item) => <Timeline.Item key={`${item.revisionNo}-${item.fingerprint}`} bullet={<IconHistory size={12} />} title={`Revision ${item.revisionNo} · ${human(item.status)}`}><Text size="sm">{item.materialReason || 'Requirement contract compiled'}</Text><Text size="xs" c="dimmed">{shortHash(item.fingerprint)} · {item.createdBy || 'system'} · {formatWhen(item.createdAt)}</Text></Timeline.Item>)}</Timeline></Paper>;
}

function AgentEvidence({ revision }: { revision: RequirementRevision }) {
  const evidence = analysisEvidence(revision);
  return <Paper className="forge-card" p="lg"><Group justify="space-between"><div><Text fw={850}>Agent role evidence</Text><Text size="sm" c="dimmed">Bounded specialist results, not separate chat windows.</Text></div><Badge color={evidence.kind.startsWith('HOSTED') ? 'orange' : evidence.kind.startsWith('LOCAL') ? 'teal' : evidence.hasModelEvidence ? 'violet' : 'blue'} variant="light">{analysisEvidenceLabel(evidence.kind)}</Badge></Group><Stack gap="xs" mt="md">{revision.agentTrace.map((trace, index) => <div className="reqx-agent-row" key={`${trace.stage}-${index}`}><ThemeIcon size={28} variant="light"><IconRobot size={14} /></ThemeIcon><span><Text size="sm" fw={750}>{human(trace.role)} · {human(trace.stage)}</Text><Text size="xs" c="dimmed">{trace.summary || human(trace.status)}{trace.modelAssisted ? ` · ${trace.providerId || 'model provider'} ${trace.modelName || ''}` : ' · deterministic compiler'}</Text></span><Badge size="xs" color={statusColor(trace.status)}>{human(trace.status)}</Badge></div>)}</Stack></Paper>;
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

function hostedConsentScopeFor(
  draft: IntakeDraft,
  detail: RequirementDetail | undefined,
  answers: Record<string, string>
) {
  if (detail) {
    return JSON.stringify({
      requestId: detail.id,
      revisionNo: detail.activeRevisionNo,
      sourceContentHash: detail.source.contentHash || null,
      answers: Object.entries(answers).sort(([left], [right]) => left.localeCompare(right))
    });
  }
  return JSON.stringify(draft);
}

function analysisRequestFor(option: RequirementAiOption, hostedEgressApproved: boolean): RequirementAnalysisRequest {
  return {
    aiProvider: option.id,
    ...(option.model ? { aiModel: option.model } : {}),
    hostedEgressApproved: option.mode === 'HOSTED_TEST' && hostedEgressApproved
  };
}

function bindAnalysisRequestToSnapshot(
  request: RequirementAnalysisRequest,
  detail: Pick<RequirementDetail, 'activeRevisionNo' | 'activeRevision' | 'source'>
): RequirementAnalysisRequest {
  if (!request.hostedEgressApproved) return request;
  const sourceHash = detail.activeRevision?.sourceHash || detail.source.contentHash;
  return {
    ...request,
    expectedRevisionNo: detail.activeRevisionNo,
    ...(sourceHash ? { expectedSourceContentHash: sourceHash } : {})
  };
}

function analysisEvidence(revision: RequirementRevision) {
  const modelStageTraces = revision.agentTrace.filter((trace) =>
    trace.stage === 'TEST_DESIGN' || trace.stage === 'DATA_PLANNING');
  const assistedTraces = modelStageTraces.filter((trace) =>
    trace.modelAssisted === true && String(trace.status).toUpperCase() === 'COMPLETED');
  const assistedTrace = assistedTraces[0];
  const normalizedMode = String(revision.aiMode || '').toUpperCase();
  const hosted = (normalizedMode === 'HOSTED' || normalizedMode === 'HOSTED_TEST')
    && revision.hostedEgressApproved === true;
  const local = normalizedMode === 'LOCAL' || normalizedMode === 'LOCAL_PRIVATE';
  const topLevelAssisted = revision.modelAssisted === true;
  const fullyAssisted = modelStageTraces.length > 0
    ? assistedTraces.length === modelStageTraces.length
    : topLevelAssisted;
  const partialFallback = modelStageTraces.length > 0
    && assistedTraces.length > 0
    && assistedTraces.length < modelStageTraces.length;
  const kind = hosted
    ? partialFallback ? 'HOSTED_PARTIAL_FALLBACK' : fullyAssisted ? 'HOSTED_ASSISTED' : 'HOSTED_FALLBACK'
    : local
      ? partialFallback ? 'LOCAL_PARTIAL_FALLBACK' : fullyAssisted ? 'LOCAL_ASSISTED' : 'LOCAL_FALLBACK'
    : topLevelAssisted || assistedTraces.length > 0 ? 'MODEL_ASSISTED' : 'DETERMINISTIC';
  return {
    kind: kind as 'HOSTED_ASSISTED' | 'HOSTED_PARTIAL_FALLBACK' | 'HOSTED_FALLBACK' | 'LOCAL_ASSISTED' | 'LOCAL_PARTIAL_FALLBACK' | 'LOCAL_FALLBACK' | 'MODEL_ASSISTED' | 'DETERMINISTIC',
    hasModelEvidence: topLevelAssisted || assistedTraces.length > 0,
    provider: revision.providerId || assistedTrace?.providerId || null,
    model: revision.modelName || assistedTrace?.modelName || null,
    redactionStatus: revision.redactionStatus || null,
    contentClassification: revision.contentClassification || null
  };
}

function analysisEvidenceLabel(kind: ReturnType<typeof analysisEvidence>['kind']) {
  return ({
    HOSTED_ASSISTED: 'Hosted model-assisted',
    HOSTED_PARTIAL_FALLBACK: 'Hosted partial fallback',
    HOSTED_FALLBACK: 'Hosted deterministic fallback',
    LOCAL_ASSISTED: 'Local model-assisted',
    LOCAL_PARTIAL_FALLBACK: 'Local partial fallback',
    LOCAL_FALLBACK: 'Local deterministic fallback',
    MODEL_ASSISTED: 'Model-assisted',
    DETERMINISTIC: 'Deterministic compiler'
  } as const)[kind];
}

function manifestBlockers(revision?: RequirementRevision | null) {
  if (!revision) return [];
  const manifest = revision.manifest;
  const blockers = [...manifest.blockers, ...revision.dataRequirements.flatMap((item) => item.delivery.blockers || [])]
    .map((blocker) => blockerExplanation(blocker, revision.findings));
  const xmlRequested = [manifest.format.type, ...revision.dataRequirements.map((item) => item.delivery.targetType)]
    .some((value) => String(value || '').trim().toUpperCase() === 'XML')
    || [manifest.format.mediaType, ...revision.dataRequirements.map((item) => item.delivery.mediaType)]
      .some(isXmlMediaType)
    || [manifest.format.fileExtension, manifest.destination.artifactName,
      ...revision.dataRequirements.map((item) => item.delivery.fileName)]
      .some((value) => String(value || '').trim().toLowerCase().endsWith('.xml'));
  if (xmlRequested) blockers.push('XML/XSD output is not executable in the current engine. Choose a supported format or retain this request as blocked.');
  return [...new Set(blockers.filter(Boolean))];
}

function isXmlMediaType(value?: string | null) {
  const mediaType = String(value || '').split(';', 1)[0].trim().toLowerCase();
  return mediaType === 'application/xml' || mediaType === 'text/xml' || mediaType.endsWith('+xml');
}

function blockerExplanation(value: string, findings: RequirementFinding[]) {
  const finding = findings.find((item) => item.code === value || item.id === value);
  if (finding) return `${finding.message}${finding.remediation ? ` ${finding.remediation}.` : ''}`;
  const known: Record<string, string> = {
    XML_NOT_EXECUTABLE: 'XML/XSD delivery is not executable in the current output engine. Choose a supported format or retain this request as blocked.',
    DATASCOPE_RECEIVER_UNSUPPORTED: 'This revision was analyzed before governed file delivery was available, or it selected an unsupported receiver. Re-analyze to validate a managed output artifact.',
    HTTPS_ENDPOINT_REQUIRED: 'HTTP API delivery requires an approved HTTPS endpoint.',
    ROOT_COUNT_REQUIRED: 'An exact positive root business-object count is required.'
  };
  return known[value] || value;
}

function redactedPreview(manifest: RequirementManifest) {
  const format = manifest.format.type.toUpperCase();
  const caseId = manifest.deliverables[0]?.testCaseId || 'TC-001';
  if (format.includes('CSV')) return `test_case_id,entity_handle,status\n${caseId},[available-after-approved-extraction],[redacted]`;
  if (format.includes('XML')) return `<testData>\n  <record testCase="${caseId}">[unsupported until XML/XSD delivery is implemented]</record>\n</testData>`;
  if (format.includes('JSON') || format.includes('API')) return pretty({ testCaseId: caseId, records: [{ entityHandle: '[available-after-approved-extraction]', governedFields: '[redacted]' }] });
  if (format.includes('SQL')) return `INSERT INTO [governed_target] (...) VALUES ([available-after-approved-extraction]);`;
  return `Destination: ${manifest.destination.locator || manifest.destination.type}\nEntity handle: [available-after-approved-extraction]\nValues: [redacted]`;
}

function schemaContract(manifest: RequirementManifest) {
  if (manifest.format.schemaContract != null) return pretty(manifest.format.schemaContract);
  if (manifest.format.type.toUpperCase().includes('XML')) return 'XSD is required but unsupported in the current engine.';
  return 'No external schema reference supplied; the approved entity/field contract remains authoritative.';
}

function sourceLabel(detail: RequirementDetail) { return detail.source.type === 'API' ? `Unverified normalized snapshot: ${detail.source.provider || 'External provider'} / ${detail.source.externalId || 'external item'}` : 'Manual entry'; }
function revisionNumber(revision: RequirementRevision) { return revision.revisionNo ?? revision.revision ?? 1; }
function shortHash(value?: string | null) { return value ? `${value.slice(0, 14)}${value.length > 14 ? '…' : ''}` : 'pending'; }
function stageDescription(index: number) { return ['Coverage', 'Counts & criteria', 'Outcome manifest', 'Fingerprint & approval', 'Governed artifact'][index]; }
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
