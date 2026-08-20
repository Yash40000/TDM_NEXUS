'use client';

import { useEffect, useMemo, useState, type ReactNode } from 'react';
import {
  Badge,
  Button,
  Group,
  Loader,
  Modal,
  Progress,
  Select,
  Stack,
  Switch,
  Text,
  TextInput
} from '@mantine/core';
import { notifications } from '@mantine/notifications';
import {
  IconArrowRight,
  IconBookmark,
  IconCheck,
  IconDatabase,
  IconPlayerPlay,
  IconRefresh,
  IconRoute,
  IconSearch,
  IconShieldCheck,
  IconX
} from '@tabler/icons-react';
import { useMutation, useQuery } from '@tanstack/react-query';

import { apiFetch, apiPost } from '@/lib/api';
import type { DataSource, DataSourceSchema } from '@/lib/types';
import type { ApplicationSlice, CreatedArchitecture } from './types';

type StepKey = 'TARGETS' | 'REVIEW' | 'APPROVAL' | 'RUN' | 'RECONCILE' | 'LIFECYCLE';

type ApplicationTarget = {
  systemName: string;
  targetDataSourceId: number | null;
  targetSchema: string;
  policyId: number | null;
  loadAction: string;
  targetPrep: string;
  batchSize: number | null;
  required: boolean;
};

type ExecutionPlan = {
  id: number;
  entityId: number;
  name: string;
  status: string;
  planJson?: string | null;
  validationJson?: string | null;
  reconciliationJson?: string | null;
  certificationJson?: string | null;
};

type ApplicationRun = {
  jobId?: number;
  name?: string;
  status?: string;
  rowsProcessed?: number;
  message?: string;
  sourceDataSourceName?: string;
  sourceEngine?: string;
  targetDataSourceName?: string;
  targetEngine?: string;
};

type ExecutionStatus = {
  planId: number;
  status: string;
  applications?: ApplicationRun[];
  reconciliation?: Record<string, unknown>;
  certification?: Record<string, unknown>;
};

type SnapshotResult = { snapshot?: { id?: number; name?: string; status?: string } };
type ReservationResult = { reservation?: { id?: number; name?: string; status?: string; expiresAt?: string } };

type Props = {
  opened: boolean;
  entity: CreatedArchitecture['entity'] | null;
  applications: ApplicationSlice[];
  onClose: () => void;
};

const STEPS: Array<{ key: StepKey; label: string }> = [
  { key: 'TARGETS', label: 'Targets' },
  { key: 'REVIEW', label: 'Review plan' },
  { key: 'APPROVAL', label: 'Approval' },
  { key: 'RUN', label: 'Run' },
  { key: 'RECONCILE', label: 'Reconcile' },
  { key: 'LIFECYCLE', label: 'Reserve & release' }
];

const TERMINAL_STATES = new Set(['COMPLETED', 'FAILED', 'CANCELLED', 'RECONCILED', 'CERTIFIED']);

export function EntityOperationWorkspace({ opened, entity, applications, onClose }: Props) {
  const [activeStep, setActiveStep] = useState<StepKey>('TARGETS');
  const [planName, setPlanName] = useState('');
  const [targetEnvironment, setTargetEnvironment] = useState('SIT');
  const [routes, setRoutes] = useState<ApplicationTarget[]>([]);
  const [plan, setPlan] = useState<ExecutionPlan | null>(null);
  const [launched, setLaunched] = useState(false);
  const [snapshot, setSnapshot] = useState<SnapshotResult['snapshot'] | null>(null);
  const [reservation, setReservation] = useState<ReservationResult['reservation'] | null>(null);
  const [targetBrowserFor, setTargetBrowserFor] = useState<string | null>(null);
  const [schemaBrowserFor, setSchemaBrowserFor] = useState<string | null>(null);
  const [browserSearch, setBrowserSearch] = useState('');

  const dataSourcesQuery = useQuery({
    queryKey: ['entity-operation-target-sources'],
    queryFn: () => apiFetch<DataSource[]>('/api/datasources'),
    enabled: opened,
    staleTime: 30_000
  });

  useEffect(() => {
    if (!opened) return;
    setPlanName(`${entity?.name || 'Entity'} ${targetEnvironment} delivery`);
    setRoutes((current) => applications.map((application) => {
      const previous = current.find((route) => route.systemName === application.label);
      return previous || {
        systemName: application.label,
        targetDataSourceId: null,
        targetSchema: '',
        policyId: null,
        loadAction: 'INSERT',
        targetPrep: 'NONE',
        batchSize: null,
        required: true
      };
    }));
  }, [opened, entity?.name, applications, targetEnvironment]);

  const targetSources = useMemo(
    () => (dataSourcesQuery.data || []).filter((source) => ['TARGET', 'BOTH'].includes(String(source.role).toUpperCase())),
    [dataSourcesQuery.data]
  );
  const routeReady = routes.length === applications.length
    && routes.filter((route) => route.required).every((route) => route.targetDataSourceId && route.targetSchema.trim());

  const schemaRoute = routes.find((route) => route.systemName === schemaBrowserFor);
  const schemasQuery = useQuery({
    queryKey: ['entity-operation-target-schemas', schemaRoute?.targetDataSourceId],
    queryFn: () => apiFetch<DataSourceSchema[]>(`/api/datasources/${schemaRoute?.targetDataSourceId}/schemas`),
    enabled: opened && Boolean(schemaRoute?.targetDataSourceId && schemaBrowserFor),
    staleTime: 30_000
  });

  const createPlan = useMutation({
    mutationFn: () => apiPost<ExecutionPlan>(`/api/business-entities/${entity?.id}/execution-plans`, {
      name: planName.trim(),
      operationType: 'SUBSET_MASK',
      sourceEnvironment: 'PRODUCTION',
      targetEnvironment,
      mode: 'EXECUTE',
      applicationTargets: routes
    }),
    onSuccess: (created) => {
      setPlan(created);
      setLaunched(false);
      setActiveStep('REVIEW');
      notifications.show({ color: 'green', title: 'Execution plan ready', message: 'Every application route is frozen for review.' });
    },
    onError: showError('Could not build execution plan')
  });

  const requestApproval = useMutation({
    mutationFn: () => apiPost(`/api/business-entities/${entity?.id}/governance-requests`, {
      objectType: 'EXECUTION_PLAN',
      objectId: plan?.id,
      action: 'SUBSET_MASK',
      riskLevel: 'MEDIUM',
      comments: `Provision ${entity?.name || 'entity'} to ${targetEnvironment}`
    }),
    onSuccess: () => notifications.show({ color: 'blue', title: 'Approval requested', message: 'The execution plan is waiting for an authorized reviewer.' }),
    onError: showError('Could not request approval')
  });

  const launch = useMutation({
    mutationFn: () => apiPost(`/api/business-entities/execution-plans/${plan?.id}/launch`, { applicationTargets: routes }),
    onSuccess: () => {
      setLaunched(true);
      setActiveStep('RUN');
      notifications.show({ color: 'green', title: 'Entity delivery launched', message: 'Application runs are now monitored independently.' });
    },
    onError: showError('Could not launch entity delivery')
  });

  const statusQuery = useQuery({
    queryKey: ['entity-execution-status', plan?.id],
    queryFn: () => apiFetch<ExecutionStatus>(`/api/business-entities/execution-plans/${plan?.id}/status`),
    enabled: Boolean(opened && plan?.id && launched),
    refetchInterval: (query) => {
      const status = String((query.state.data as ExecutionStatus | undefined)?.status || '').toUpperCase();
      return TERMINAL_STATES.has(status) ? false : 2_000;
    }
  });

  const planQuery = useQuery({
    queryKey: ['entity-execution-plan', plan?.id],
    queryFn: () => apiFetch<ExecutionPlan>(`/api/business-entities/execution-plans/${plan?.id}`),
    enabled: Boolean(opened && plan?.id && !launched),
    refetchInterval: (query) => String((query.state.data as ExecutionPlan | undefined)?.status || '').toUpperCase() === 'READY_FOR_APPROVAL' ? 3_000 : false
  });

  useEffect(() => {
    if (planQuery.data) setPlan(planQuery.data);
  }, [planQuery.data]);

  const reconcile = useMutation({
    mutationFn: () => apiPost<ExecutionStatus>(`/api/business-entities/execution-plans/${plan?.id}/reconcile`, {}),
    onSuccess: (result) => {
      statusQuery.refetch();
      setActiveStep('RECONCILE');
      notifications.show({ color: 'green', title: 'Reconciliation passed', message: `${result.applications?.length || 0} application run(s) reconciled.` });
    },
    onError: showError('Reconciliation did not pass')
  });

  const certify = useMutation({
    mutationFn: () => apiPost<ExecutionStatus>(`/api/business-entities/execution-plans/${plan?.id}/certify`, {}),
    onSuccess: () => {
      statusQuery.refetch();
      setActiveStep('LIFECYCLE');
      notifications.show({ color: 'green', title: 'Entity delivery certified', message: 'The coordinated release is ready to bookmark or reserve.' });
    },
    onError: showError('Could not certify delivery')
  });

  const createBookmark = useMutation({
    mutationFn: () => apiPost<SnapshotResult>(`/api/business-entities/${entity?.id}/snapshots`, {
      name: `${entity?.name || 'Entity'} certified ${targetEnvironment}`,
      snapshotType: 'ENTITY_BOOKMARK',
      captureMode: 'METADATA',
      note: `Certified execution plan ${plan?.id}`,
      retentionDays: 30
    }),
    onSuccess: (result) => {
      setSnapshot(result.snapshot || null);
      notifications.show({ color: 'green', title: 'Bookmark created', message: 'The certified state can now be reserved or rewound.' });
    },
    onError: showError('Could not create bookmark')
  });

  const reserve = useMutation({
    mutationFn: () => apiPost<ReservationResult>(`/api/business-entities/${entity?.id}/reservations`, {
      name: `${entity?.name || 'Entity'} ${targetEnvironment} reservation`,
      snapshotId: snapshot?.id,
      purpose: `Testing from execution plan ${plan?.id}`,
      environment: targetEnvironment,
      count: 1,
      ttlHours: 24,
      conflictPolicy: 'BLOCK',
      materializeCapsules: false
    }),
    onSuccess: (result) => {
      setReservation(result.reservation || null);
      notifications.show({ color: 'green', title: 'Entity reserved', message: 'The coordinated application data is reserved for 24 hours.' });
    },
    onError: showError('Could not reserve entity')
  });

  const release = useMutation({
    mutationFn: () => apiPost<ReservationResult>(`/api/business-entities/reservations/${reservation?.id}/release`, {}),
    onSuccess: (result) => {
      setReservation(result.reservation || { ...reservation, status: 'RELEASED' });
      notifications.show({ color: 'green', title: 'Reservation released', message: 'The environment is available for the next tester.' });
    },
    onError: showError('Could not release reservation')
  });

  const parsedPlan = parseJson(plan?.planJson);
  const validation = parseJson(plan?.validationJson);
  const applicationSlices = Array.isArray(parsedPlan.applicationSlices) ? parsedPlan.applicationSlices as Array<Record<string, unknown>> : [];
  const status = statusQuery.data;
  const planApproved = plan?.status === 'APPROVED' || Boolean(validation.adminApprovalBypass || validation.approvedRequestId);
  const completed = ['COMPLETED', 'RECONCILED', 'CERTIFIED'].includes(String(status?.status || '').toUpperCase());
  const reconciled = String(status?.reconciliation?.status || '').toUpperCase() === 'PASSED' || ['RECONCILED', 'CERTIFIED'].includes(String(status?.status || '').toUpperCase());
  const certified = String(status?.certification?.status || '').toUpperCase() === 'CERTIFIED' || String(status?.status || '').toUpperCase() === 'CERTIFIED';

  function updateRoute(systemName: string, patch: Partial<ApplicationTarget>) {
    setRoutes((current) => current.map((route) => route.systemName === systemName ? { ...route, ...patch } : route));
    setPlan(null);
    setLaunched(false);
    setSnapshot(null);
    setReservation(null);
  }

  return (
    <>
      <Modal
        opened={opened}
        onClose={onClose}
        fullScreen
        title={<Group gap="sm"><IconRoute size={20} /><div><Text fw={800}>{entity?.name || 'Entity'} delivery</Text><Text size="xs" c="dimmed">One governed run, independently routed application targets</Text></div></Group>}
        classNames={{ body: 'entity-operation-modal-body', header: 'entity-operation-modal-header' }}
      >
        <div className="entity-operation-shell">
          <nav className="entity-operation-steps" aria-label="Entity delivery steps">
            {STEPS.map((step, index) => {
              const active = activeStep === step.key;
              const available = index === 0 || Boolean(plan);
              return (
                <button key={step.key} type="button" className={active ? 'active' : ''} disabled={!available} onClick={() => available && setActiveStep(step.key)}>
                  <span>{index + 1}</span>{step.label}
                </button>
              );
            })}
          </nav>

          <section className="entity-operation-context">
            <TextInput label="Run name" value={planName} onChange={(event) => { setPlanName(event.currentTarget.value); setPlan(null); }} spellCheck={false} />
            <Select label="Target environment" data={['DEV', 'SIT', 'QA', 'UAT']} value={targetEnvironment} onChange={(value) => { setTargetEnvironment(value || 'SIT'); setPlan(null); }} />
            <div><Text size="xs" c="dimmed" tt="uppercase" fw={800}>Applications</Text><Text fw={800}>{applications.length}</Text></div>
            <div><Text size="xs" c="dimmed" tt="uppercase" fw={800}>Plan state</Text><Badge color={planApproved ? 'green' : plan ? 'yellow' : 'gray'} variant="light">{plan?.status || 'NOT BUILT'}</Badge></div>
          </section>

          {activeStep === 'TARGETS' ? (
            <section className="entity-operation-stage">
              <StageHeader title="Route each application" description="Every source keeps its own target connection, schema, loader, and load behavior. Cross-engine routes are supported." />
              <div className="entity-route-list">
                {applications.map((application) => {
                  const route = routes.find((candidate) => candidate.systemName === application.label);
                  const source = (dataSourcesQuery.data || []).find((candidate) => candidate.id === application.dataSourceId);
                  const target = targetSources.find((candidate) => candidate.id === route?.targetDataSourceId);
                  return (
                    <article className="entity-route-row" key={application.id}>
                      <div className="entity-route-endpoint source">
                        <Text size="xs" c="dimmed" tt="uppercase" fw={800}>Source</Text>
                        <Text fw={800}>{application.label}</Text>
                        <Text size="sm">{application.dataSourceName} / {application.schema}</Text>
                        <Badge variant="light" size="sm">{source?.kind || 'DATABASE'} · {application.tables.length} tables</Badge>
                      </div>
                      <IconArrowRight className="entity-route-arrow" size={24} />
                      <div className="entity-route-endpoint target">
                        <Group justify="space-between" wrap="nowrap"><Text size="xs" c="dimmed" tt="uppercase" fw={800}>Target</Text><Switch size="xs" label="Required" checked={route?.required ?? true} onChange={(event) => updateRoute(application.label, { required: event.currentTarget.checked })} /></Group>
                        <Group gap="xs" wrap="nowrap">
                          <Button variant="default" className="entity-route-picker" leftSection={<IconDatabase size={16} />} onClick={() => { setBrowserSearch(''); setTargetBrowserFor(application.label); }}>
                            {target ? `${target.name} · ${target.kind}` : 'Choose target database'}
                          </Button>
                          <Button variant="default" className="entity-route-picker" disabled={!route?.targetDataSourceId} onClick={() => { setBrowserSearch(''); setSchemaBrowserFor(application.label); }}>
                            {route?.targetSchema || 'Choose schema'}
                          </Button>
                        </Group>
                        <Group gap="xs" grow>
                          <Select aria-label="Load action" data={[{ value: 'INSERT', label: 'Insert' }, { value: 'REPLACE', label: 'Replace' }, { value: 'UPSERT', label: 'Upsert' }, { value: 'UPDATE', label: 'Update' }]} value={route?.loadAction || 'INSERT'} onChange={(value) => updateRoute(application.label, { loadAction: value || 'INSERT' })} />
                          <Select aria-label="Target preparation" data={[{ value: 'NONE', label: 'No target prep' }, { value: 'DELETE', label: 'Delete rows first' }, { value: 'TRUNCATE', label: 'Truncate first' }]} value={route?.targetPrep || 'NONE'} onChange={(value) => updateRoute(application.label, { targetPrep: value || 'NONE' })} />
                        </Group>
                      </div>
                    </article>
                  );
                })}
              </div>
              <StageActions>
                <Button onClick={() => createPlan.mutate()} loading={createPlan.isPending} disabled={!entity?.id || !planName.trim() || !routeReady}>Build execution plan</Button>
              </StageActions>
            </section>
          ) : null}

          {activeStep === 'REVIEW' ? (
            <section className="entity-operation-stage">
              <StageHeader title="Review frozen execution plan" description="Confirm every source-to-target route before approval or launch." />
              <div className="entity-plan-summary">
                {applicationSlices.map((slice, index) => (
                  <article key={String(slice.sliceKey || index)}>
                    <Badge variant="light">Application {index + 1}</Badge>
                    <Text fw={800}>{String(slice.label || 'Application')}</Text>
                    <Text size="sm">{String(slice.sourceDataSourceName || slice.sourceEngine || 'Source')} <IconArrowRight size={13} /> {String(slice.targetDataSourceName || slice.targetEngine || 'Target')}</Text>
                    <Text size="xs" c="dimmed">{String(slice.route || '')} · schema {String(slice.targetSchema || 'default')} · {String(slice.loadAction || 'INSERT')} / {String(slice.targetPrep || 'NONE')}</Text>
                  </article>
                ))}
              </div>
              <div className="entity-plan-guardrails"><IconShieldCheck size={20} /><Text size="sm"><b>Preflight:</b> target role, loader availability, policy coverage, relationship closure, and reservation conflicts are evaluated before launch.</Text></div>
              <StageActions>
                <Button variant="default" onClick={() => setActiveStep('TARGETS')}>Edit routes</Button>
                <Button onClick={() => setActiveStep('APPROVAL')}>Continue to approval</Button>
              </StageActions>
            </section>
          ) : null}

          {activeStep === 'APPROVAL' ? (
            <section className="entity-operation-stage entity-operation-centered">
              <IconShieldCheck size={42} />
              <Text fw={900} size="xl">{planApproved ? 'Execution plan approved' : 'Maker-checker approval required'}</Text>
              <Text c="dimmed" maw={640} ta="center">{planApproved ? 'Platform administrators can launch without approving their own request. The bypass is retained as plan evidence.' : 'Submit the frozen plan to governance. A different authorized reviewer must approve it before launch.'}</Text>
              <Badge color={planApproved ? 'green' : 'yellow'} variant="light" size="lg">{planApproved ? 'READY TO RUN' : 'WAITING FOR APPROVAL'}</Badge>
              <Group>
                {!planApproved ? <Button variant="default" loading={requestApproval.isPending} onClick={() => requestApproval.mutate()}>Request approval</Button> : null}
                {!planApproved ? <Button variant="subtle" loading={planQuery.isFetching} onClick={() => planQuery.refetch()}>Refresh approval</Button> : null}
                <Button disabled={!planApproved} onClick={() => setActiveStep('RUN')}>Continue to run</Button>
              </Group>
            </section>
          ) : null}

          {activeStep === 'RUN' ? (
            <section className="entity-operation-stage">
              <StageHeader title="Application run monitor" description="Each database runs independently while the entity release remains one governed execution." />
              {!launched ? (
                <div className="entity-operation-empty"><IconPlayerPlay size={36} /><Text fw={800}>Ready to launch {applications.length} application route(s)</Text><Button leftSection={<IconPlayerPlay size={16} />} loading={launch.isPending} disabled={!planApproved} onClick={() => launch.mutate()}>Launch coordinated run</Button></div>
              ) : (
                <>
                  <Group justify="space-between"><Badge color={statusColor(status?.status)} size="lg" variant="light">{status?.status || 'STARTING'}</Badge>{statusQuery.isFetching ? <Group gap="xs"><Loader size="xs" /><Text size="xs" c="dimmed">Live status</Text></Group> : null}</Group>
                  <div className="entity-run-grid">
                    {(status?.applications || []).map((run, index) => (
                      <article key={run.jobId || index}>
                        <Group justify="space-between" wrap="nowrap"><Text fw={800}>{run.name || `Application ${index + 1}`}</Text><Badge color={statusColor(run.status)} variant="light">{run.status || 'QUEUED'}</Badge></Group>
                        <Text size="sm">{run.sourceDataSourceName || run.sourceEngine || 'Source'} <IconArrowRight size={13} /> {run.targetDataSourceName || run.targetEngine || 'Target'}</Text>
                        <Progress value={progressFor(run.status)} mt="sm" animated={!TERMINAL_STATES.has(String(run.status || '').toUpperCase())} />
                        <Text size="xs" c="dimmed" mt="xs">{Number(run.rowsProcessed || 0).toLocaleString()} rows · {run.message || 'Waiting for status'}</Text>
                      </article>
                    ))}
                    {!status?.applications?.length ? <div className="entity-operation-empty"><Loader size="sm" /><Text c="dimmed">Waiting for application runs to register...</Text></div> : null}
                  </div>
                  <StageActions><Button disabled={!completed} onClick={() => setActiveStep('RECONCILE')}>Review reconciliation</Button></StageActions>
                </>
              )}
            </section>
          ) : null}

          {activeStep === 'RECONCILE' ? (
            <section className="entity-operation-stage entity-operation-centered">
              <IconCheck size={42} />
              <Text fw={900} size="xl">Reconcile and certify the entity release</Text>
              <Text c="dimmed" maw={720} ta="center">All application jobs must complete. ForgeTDM then records row totals, referential-integrity evidence, deterministic cross-application identity, and loader decisions.</Text>
              <div className="entity-reconcile-facts"><Fact label="Applications" value={String(status?.applications?.length || 0)} /><Fact label="Rows" value={Number((status?.applications || []).reduce((sum, run) => sum + Number(run.rowsProcessed || 0), 0)).toLocaleString()} /><Fact label="Reconciliation" value={reconciled ? 'PASSED' : 'PENDING'} /><Fact label="Certificate" value={certified ? 'ISSUED' : 'PENDING'} /></div>
              <Group><Button variant="default" disabled={!completed || reconciled} loading={reconcile.isPending} onClick={() => reconcile.mutate()}>Reconcile</Button><Button disabled={!reconciled || certified} loading={certify.isPending} onClick={() => certify.mutate()}>Certify release</Button><Button disabled={!certified} onClick={() => setActiveStep('LIFECYCLE')}>Continue</Button></Group>
            </section>
          ) : null}

          {activeStep === 'LIFECYCLE' ? (
            <section className="entity-operation-stage">
              <StageHeader title="Tester state lifecycle" description="Bookmark the certified state, reserve it for a tester, then release it without rebuilding the entity architecture." />
              <div className="entity-lifecycle-grid">
                <LifecycleAction number="1" title="Bookmark" detail={snapshot ? `#${snapshot.id} · ${snapshot.status || 'CREATED'}` : 'Capture a known-good certified entity state.'} icon={<IconBookmark size={22} />} action={<Button disabled={!certified || Boolean(snapshot)} loading={createBookmark.isPending} onClick={() => createBookmark.mutate()}>Create bookmark</Button>} />
                <LifecycleAction number="2" title="Reserve" detail={reservation ? `#${reservation.id} · ${reservation.status || 'ACTIVE'}` : 'Reserve all application slices as one testing unit.'} icon={<IconShieldCheck size={22} />} action={<Button disabled={!snapshot?.id || Boolean(reservation)} loading={reserve.isPending} onClick={() => reserve.mutate()}>Reserve 24 hours</Button>} />
                <LifecycleAction number="3" title="Refresh / rewind" detail="Use the bookmark to restore test state or apply the newest certified baseline." icon={<IconRefresh size={22} />} action={<Button variant="default" disabled={!snapshot?.id}>Open lifecycle controls</Button>} />
                <LifecycleAction number="4" title="Release" detail="Release ownership while retaining immutable execution evidence." icon={<IconX size={22} />} action={<Button color="red" variant="light" disabled={!reservation?.id || reservation.status === 'RELEASED'} loading={release.isPending} onClick={() => release.mutate()}>Release reservation</Button>} />
              </div>
            </section>
          ) : null}
        </div>
      </Modal>

      <Modal opened={Boolean(targetBrowserFor)} onClose={() => setTargetBrowserFor(null)} title="Choose target database" size="xl" centered>
        <TextInput mb="md" leftSection={<IconSearch size={16} />} placeholder="Search connection or engine" value={browserSearch} onChange={(event) => setBrowserSearch(event.currentTarget.value)} />
        <div className="entity-target-browser">
          {targetSources.filter((source) => `${source.name} ${source.kind} ${source.environment || ''}`.toLowerCase().includes(browserSearch.toLowerCase())).map((source) => (
            <button key={source.id} type="button" onClick={() => { if (targetBrowserFor) updateRoute(targetBrowserFor, { targetDataSourceId: source.id, targetSchema: '' }); setTargetBrowserFor(null); }}>
              <IconDatabase size={22} /><span><b>{source.name}</b><small>{source.kind} · {source.role} · {source.environment || 'environment not set'}</small></span>
            </button>
          ))}
        </div>
      </Modal>

      <Modal opened={Boolean(schemaBrowserFor)} onClose={() => setSchemaBrowserFor(null)} title="Choose target schema" size="lg" centered>
        <TextInput mb="md" leftSection={<IconSearch size={16} />} placeholder="Search schemas" value={browserSearch} onChange={(event) => setBrowserSearch(event.currentTarget.value)} />
        {schemasQuery.isLoading ? <Loader size="sm" /> : (
          <div className="entity-schema-browser">
            {(schemasQuery.data || []).map((row) => String(row.schema || '')).filter((schema) => schema.toLowerCase().includes(browserSearch.toLowerCase())).map((schema) => (
              <button key={schema} type="button" onClick={() => { if (schemaBrowserFor) updateRoute(schemaBrowserFor, { targetSchema: schema }); setSchemaBrowserFor(null); }}>{schema}</button>
            ))}
          </div>
        )}
      </Modal>
    </>
  );
}

function StageHeader({ title, description }: { title: string; description: string }) {
  return <header className="entity-operation-stage-header"><div><Text fw={900} size="lg">{title}</Text><Text c="dimmed" size="sm">{description}</Text></div></header>;
}

function StageActions({ children }: { children: ReactNode }) {
  return <div className="entity-operation-stage-actions">{children}</div>;
}

function Fact({ label, value }: { label: string; value: string }) {
  return <div><Text size="xs" c="dimmed" tt="uppercase" fw={800}>{label}</Text><Text fw={900}>{value}</Text></div>;
}

function LifecycleAction({ number, title, detail, icon, action }: { number: string; title: string; detail: string; icon: ReactNode; action: ReactNode }) {
  return <article><div className="entity-lifecycle-icon"><span>{number}</span>{icon}</div><Text fw={900}>{title}</Text><Text size="sm" c="dimmed">{detail}</Text><div>{action}</div></article>;
}

function parseJson(value?: string | null): Record<string, unknown> {
  if (!value) return {};
  try { return JSON.parse(value) as Record<string, unknown>; } catch { return {}; }
}

function statusColor(status?: string) {
  const value = String(status || '').toUpperCase();
  if (['COMPLETED', 'RECONCILED', 'CERTIFIED', 'SUCCESS'].includes(value)) return 'green';
  if (['FAILED', 'ERROR', 'CANCELLED'].includes(value)) return 'red';
  if (['RUNNING', 'STARTED'].includes(value)) return 'blue';
  return 'yellow';
}

function progressFor(status?: string) {
  const value = String(status || '').toUpperCase();
  if (['COMPLETED', 'RECONCILED', 'CERTIFIED', 'SUCCESS'].includes(value)) return 100;
  if (['FAILED', 'ERROR', 'CANCELLED'].includes(value)) return 100;
  if (['RUNNING', 'STARTED'].includes(value)) return 62;
  return 12;
}

function showError(title: string) {
  return (error: unknown) => notifications.show({ color: 'red', title, message: error instanceof Error ? error.message : 'Unexpected server error' });
}
