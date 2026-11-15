'use client';

import { useMemo, useState } from 'react';
import Link from 'next/link';
import {
  Alert, Badge, Button, Code, CopyButton, Drawer, Group, Loader, Modal, Paper,
  SegmentedControl, SimpleGrid, Stack, Table, Text, ThemeIcon, Title
} from '@mantine/core';
import { notifications } from '@mantine/notifications';
import {
  IconApi, IconArrowRight, IconCheck, IconClipboard, IconDatabase,
  IconExternalLink, IconFileAnalytics, IconRefresh, IconShieldCheck,
  IconSparkles, IconX
} from '@tabler/icons-react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { apiFetch, apiPost } from '@/lib/api';
import { usePermissions } from '@/lib/use-permissions';
import styles from './guidewire-demo.module.css';

type Row = Record<string, unknown>;
type DemoCase = { code: string; label: string; focus: string };
type Manifest = {
  installed: boolean; fixtureOnly: boolean; fixtureVersion?: number; description: string; cases: DemoCase[];
  sourceDataSourceId: number | null; targetDataSourceId: number | null;
  entityId: number | null; architectureStatus: string | null;
  caseEntityIds: Record<string, number>;
  sourceSchemas: string[]; targetSchemas: string[];
};
type CaseData = {
  caseCode: string; scope: string; present: boolean; customer?: Row; policy?: Row;
  drivers?: Row[]; vehicles?: Row[]; coverages?: Row[];
  billingAccounts?: Row[]; invoices?: Row[]; payments?: Row[];
  claims?: Row[]; exposures?: Row[]; checks?: Row[]; checkEvents?: Row[]; formRequests?: Row[]; escalations?: Row[];
};
type Comparison = { caseCode: string; status: string; checks: { label: string; passed: boolean }[] };

const cases: DemoCase[] = [
  { code: 'DUI_RENEWAL', label: 'GA DUI policy renewal', focus: 'Policy' },
  { code: 'BILLING_DELINQUENCY', label: 'Failed payment and delinquency', focus: 'Billing' },
  { code: 'CLAIM_PARTIAL_CHECK', label: 'FNOL and partial claim check', focus: 'Claims' },
  { code: 'KEMPER_KCC_CHECK', label: 'KCC S3 check data states', focus: 'Claims' }
];
const appNames = { pc: 'PolicyCenter style', bc: 'BillingCenter style', cc: 'ClaimCenter style' };

export function GuidewireDemoPage() {
  const { ready, can, isAdmin } = usePermissions();
  const queryClient = useQueryClient();
  const [selected, setSelected] = useState(cases[0].code);
  const [scope, setScope] = useState('SOURCE');
  const [apiOpen, setApiOpen] = useState(false);
  const [apiApplication, setApiApplication] = useState('POLICY');
  const [installing, setInstalling] = useState(false);
  const [resetOpen, setResetOpen] = useState(false);
  const [resetting, setResetting] = useState(false);
  const manifest = useQuery({ queryKey: ['guidewire-demo', 'manifest'],
    queryFn: () => apiFetch<Manifest>('/api/demo/guidewire/manifest'), enabled: ready && can('provision.read') });
  const installed = Boolean(manifest.data?.installed);
  const data = useQuery({ queryKey: ['guidewire-demo', selected, scope],
    queryFn: () => apiFetch<CaseData>(`/api/demo/guidewire/cases/${selected}?scope=${scope}`),
    enabled: installed });
  const comparison = useQuery({ queryKey: ['guidewire-demo', selected, 'compare'],
    queryFn: () => apiFetch<Comparison>(`/api/demo/guidewire/cases/${selected}/compare`),
    enabled: installed });
  const applicationApi = useQuery({ queryKey: ['guidewire-demo', selected, scope, 'application', apiApplication],
    queryFn: () => apiFetch<Record<string, unknown>>(`/api/demo/guidewire/cases/${selected}/applications/${apiApplication}?scope=${scope}`),
    enabled: installed && apiOpen });
  const activeCase = useMemo(() => cases.find(item => item.code === selected) || cases[0], [selected]);
  const caseEntityId = manifest.data?.caseEntityIds?.[selected] || manifest.data?.entityId;
  const apiPath = `/api/demo/guidewire/cases/${selected}/applications/${apiApplication}?scope=${scope}`;
  const refresh = async () => queryClient.invalidateQueries({ queryKey: ['guidewire-demo'] });
  const install = async () => {
    setInstalling(true);
    try {
      await apiPost('/api/demo/guidewire/install', {});
      await refresh();
      notifications.show({ color: 'green', title: 'Demo installed', message: 'Fictional source, QA target and linked architecture are ready.' });
    } catch (error) {
      notifications.show({ color: 'red', title: 'Demo installation failed', message: error instanceof Error ? error.message : 'Review the backend error.' });
    } finally { setInstalling(false); }
  };
  const resetQa = async () => {
    setResetting(true);
    try {
      await apiPost('/api/demo/guidewire/reset-qa', {});
      setResetOpen(false);
      setScope('QA');
      await refresh();
      notifications.show({ color: 'green', title: 'Demo QA reset', message: 'Only fictional QA rows were removed. Source data and architecture remain ready.' });
    } catch (error) {
      notifications.show({ color: 'red', title: 'Demo QA reset failed', message: error instanceof Error ? error.message : 'Review the backend error.' });
    } finally { setResetting(false); }
  };

  if (!ready) return <main className="forge-page"><Loader size="sm" /></main>;
  if (!can('provision.read')) return <main className="forge-page"><Alert color="yellow">Provision read access is required for the insurance demo.</Alert></main>;

  return <main className={`forge-page ${styles.page}`}>
    <div className={styles.topbar}>
      <div><Text className="forge-eyebrow">Connected insurance walkthrough</Text>
        <Group gap="xs" align="center"><Title order={1} size="h2">Guidewire-style simulation</Title><Badge color="orange" variant="light">FICTIONAL DEMO</Badge></Group>
        <Text size="sm" c="dimmed">One customer and policy link the Policy, Billing and Claims views. TDM Nexus owns discovery, rules and delivery.</Text>
      </div>
      <Group gap="xs">
        <Button component={Link} href={`/insurance-sim?app=policy&case=${selected}&scope=${scope}`}
          target="_blank" rel="noopener noreferrer" variant="light" leftSection={<IconExternalLink size={16} />}>
          Open insurance application
        </Button>
        <Button component={Link} href="/insurance-sim/lifecycle" target="_blank" rel="noopener noreferrer"
          variant="light" leftSection={<IconFileAnalytics size={16} />}>Policy lifecycle scenarios</Button>
        <Button variant="default" leftSection={<IconApi size={16} />} onClick={() => setApiOpen(true)} disabled={!installed}>View API</Button>
        {installed && isAdmin ? <Button variant="subtle" color="orange" onClick={() => setResetOpen(true)}>Reset demo QA</Button> : null}
        <Button variant="default" leftSection={<IconRefresh size={16} />} onClick={() => void refresh()}>Refresh</Button>
      </Group>
    </div>

    <Alert color="blue" variant="light" mb="md">This is a simulated insurance application, not a Guidewire installation. The source records are fictional. QA screens show only records delivered to the isolated QA schemas.</Alert>
    {manifest.isError ? <Alert color="red" title="Demo status could not load" mb="md"><Text size="sm">Check the TDM Nexus backend, then retry.</Text><Button variant="light" size="xs" onClick={() => void manifest.refetch()}>Retry</Button></Alert> : null}
    {manifest.isLoading ? <Loader size="sm" /> : manifest.isError ? null : !installed ? <Paper className={styles.setup}>
      <ThemeIcon size={48} radius="md" variant="light"><IconDatabase size={25} /></ThemeIcon>
      <div><Text fw={800}>{manifest.data?.fixtureVersion ? 'Update the fictional demo' : 'Install the portable fictional demo'}</Text><Text size="sm" c="dimmed">{manifest.data?.fixtureVersion ? 'Adds the KCC S3 data-state scenario and its published architecture. Existing QA rows and earlier designs are retained.' : 'Creates a separate local H2 source and QA schemas, registers normal TDM Nexus connections and publishes a three-application Entity Architecture.'}</Text></div>
      {isAdmin && can('datascope.manage') && can('datasource.manage') ? <Button loading={installing} onClick={() => void install()}>{manifest.data?.fixtureVersion ? 'Update demo' : 'Install demo'}</Button> : <Badge color="gray">Admin setup required</Badge>}
    </Paper> : <>
      <div className={styles.workflow} aria-label="Demo journey">
        <JourneyStep number="01" title="Select a scenario" detail="Review its source records" icon={<IconShieldCheck size={18} />} />
        <JourneyStep number="02" title="Review architecture" detail="Inspect criteria and masking rules" href={`/entity-architecture?entityId=${caseEntityId}`} icon={<IconSparkles size={18} />} />
        <JourneyStep number="03" title="Plan & provision" detail="Route three applications to QA" href={`/entity-architecture?entityId=${caseEntityId}`} icon={<IconFileAnalytics size={18} />} />
        <JourneyStep number="04" title="Verify in the app" detail="Inspect Policy, Billing and Claims" href={`/insurance-sim?app=policy&case=${selected}&scope=QA`} icon={<IconCheck size={18} />} />
      </div>

      <div className={styles.caseBar}>
        <div><Text fw={800}>Business scenario</Text><Text size="xs" c="dimmed">Examples derived from the supplied claims, DUI and PC/BC workbooks</Text></div>
        <div className={styles.caseChoices}>{cases.map(item => <button type="button" key={item.code}
          className={`${styles.caseChoice} ${selected === item.code ? styles.selected : ''}`}
          onClick={() => setSelected(item.code)} aria-pressed={selected === item.code}>
          <span>{item.label}</span><small>{item.focus}</small>
        </button>)}</div>
      </div>

      <div className={styles.scopeBar}>
        <div><Text fw={800}>{activeCase.label}</Text><Text size="xs" c="dimmed">This case has a published entity with its scenario filter and linked Policy, Billing and Claims tables.</Text></div>
        <SegmentedControl value={scope} onChange={setScope} data={[{ label: 'Fictional source', value: 'SOURCE' }, { label: 'QA delivered data', value: 'QA' }]} />
      </div>

      {data.isLoading ? <Loader size="sm" /> : data.isError ? <Alert color="red" title="Case could not load"><Button size="xs" variant="light" onClick={() => void data.refetch()}>Retry</Button></Alert>
        : !data.data?.present ? <Paper className={styles.empty}>
          <ThemeIcon size={42} radius="xl" variant="light" color="orange"><IconDatabase size={21} /></ThemeIcon>
          <Text fw={800}>No QA data delivered for this case</Text>
          <Text size="sm" c="dimmed" ta="center">Plan a governed subset and mask run in Entity Architecture. Map Policy, Billing and Claims to qa_pc, qa_bc and qa_cc, then return here to verify the actual records.</Text>
          <Button component={Link} href={`/entity-architecture?entityId=${caseEntityId}`} variant="light">Open scenario architecture <IconArrowRight size={15} /></Button>
        </Paper> : <SimpleGrid cols={{ base: 1, lg: 3 }} spacing="md" className={styles.apps}>
          <ApplicationCard title={appNames.pc} accent="blue" subtitle="Customer · policy · driver · vehicle · coverage" entries={[
            ['Policy', field(data.data.policy, 'policy_number')], ['Status', field(data.data.policy, 'status')],
            ['Transaction', field(data.data.policy, 'transaction_type')], ['State', field(data.data.policy, 'state_code')],
            ['Insurer', field(data.data.policy, 'insurer_name')], ['Program', field(data.data.policy, 'program_name')],
            ['Offering', field(data.data.policy, 'offering_name')],
            ['Customer', field(data.data.customer, 'full_name')], ['Birth date', field(data.data.customer, 'date_of_birth')],
            ['SSN', field(data.data.customer, 'ssn')], ['Drivers', String(data.data.drivers?.length || 0)],
            ['Vehicles', String(data.data.vehicles?.length || 0)]
          ]} details={[...(data.data.coverages || []).map(row => `${field(row, 'coverage_name') === '—' ? field(row, 'coverage_code') : field(row, 'coverage_name')}: ${field(row, 'limit_description')}`),
            ...(data.data.drivers || []).map(row => `${field(row, 'dui_count')} DUI · ${field(row, 'license_number')}`)]} />
          <ApplicationCard title={appNames.bc} accent="violet" subtitle="Account · invoice · payment" entries={[
            ['Account', field(data.data.billingAccounts?.[0], 'account_id')],
            ['Policy link', field(data.data.billingAccounts?.[0], 'policy_number')],
            ['Customer', field(data.data.billingAccounts?.[0], 'customer_name')],
            ['Account status', field(data.data.billingAccounts?.[0], 'status')],
            ['Invoice', field(data.data.invoices?.[0], 'invoice_id')],
            ['Invoice status', field(data.data.invoices?.[0], 'status')],
            ['Payment status', field(data.data.payments?.[0], 'status')]
          ]} details={(data.data.invoices || []).map(row => `${field(row, 'invoice_id')} · ${field(row, 'amount')} · ${field(row, 'status')}`)} />
          <ApplicationCard title={appNames.cc} accent="teal" subtitle="Claim · exposure · reserve · check" entries={[
            ['Claim', field(data.data.claims?.[0], 'claim_number')],
            ['Policy link', field(data.data.claims?.[0], 'policy_number')],
            ['Claimant', field(data.data.claims?.[0], 'claimant_name')],
            ['Claim status', field(data.data.claims?.[0], 'status')],
            ['Exposure', field(data.data.exposures?.[0], 'exposure_id')],
            ['Reserve', field(data.data.exposures?.[0], 'reserve_amount')],
            ['Check status', field(data.data.checks?.[0], 'status')],
            ['Form request', field(data.data.formRequests?.[0], 'status')],
            ['Escalation', field(data.data.escalations?.[0], 'status')]
          ]} details={(data.data.checks || []).map(row => `${field(row, 'check_id')} · ${field(row, 'amount')} · ${field(row, 'payment_stage')} · ${field(row, 'status')}`)} />
        </SimpleGrid>}

      <Paper className={styles.proof}>
        <Group justify="space-between" align="flex-start"><div><Text fw={800}>Delivery proof</Text><Text size="sm" c="dimmed">Checks use records returned from the source and QA schemas. A blank QA target is not counted as success.</Text></div>
          <Badge color={comparison.data?.status === 'PASS' ? 'green' : comparison.data?.status === 'FAIL' ? 'red' : 'gray'}>{comparison.data?.status || 'PENDING'}</Badge></Group>
        {comparison.isError ? <Alert color="red" mt="sm" title="Delivery proof could not load"><Button size="xs" variant="light" onClick={() => void comparison.refetch()}>Retry</Button></Alert> : null}
        {comparison.data?.checks.length ? <div className={styles.checks}>{comparison.data.checks.map((check, index) => <span key={`${check.label}-${index}`} className={check.passed ? styles.pass : styles.fail}>{check.passed ? <IconCheck size={14} /> : <IconX size={14} />}{check.label}</span>)}</div>
          : <Text size="sm" c="dimmed" mt="sm">Run the governed delivery, then refresh to compare source and QA keys, PII and related-row counts.</Text>}
      </Paper>
    </>}

    <Drawer opened={apiOpen} onClose={() => setApiOpen(false)} position="right" size="lg" title="Simulation API · current case">
      <Stack gap="sm"><Alert color="orange" variant="light">These authenticated endpoints read the same fictional database as the simulated application screens.</Alert>
        <SegmentedControl value={apiApplication} onChange={setApiApplication} data={[{ label: 'Policy API', value: 'POLICY' }, { label: 'Billing API', value: 'BILLING' }, { label: 'Claims API', value: 'CLAIMS' }]} />
        <Group justify="space-between"><Code>{apiPath}</Code><CopyButton value={apiPath}>{({ copied, copy }) => <Button size="xs" variant="light" leftSection={<IconClipboard size={14} />} onClick={copy}>{copied ? 'Copied' : 'Copy path'}</Button>}</CopyButton></Group>
        <Text fw={800}>Response</Text>
        {applicationApi.isLoading ? <Loader size="sm" /> : applicationApi.isError ? <Alert color="red" title="API response could not load"><Button size="xs" variant="light" onClick={() => void applicationApi.refetch()}>Retry</Button></Alert> : <Code block className={styles.json}>{JSON.stringify(applicationApi.data || {}, null, 2)}</Code>}
        <Text fw={800}>Verification endpoint</Text><Code>{`/api/demo/guidewire/cases/${selected}/compare`}</Code>
        <Code block className={styles.json}>{JSON.stringify(comparison.data || {}, null, 2)}</Code>
      </Stack>
    </Drawer>
    <Modal opened={resetOpen} onClose={() => setResetOpen(false)} title="Reset fictional QA data" centered>
      <Text size="sm">This removes delivered rows from the isolated qa_pc, qa_bc and qa_cc demo schemas. The fictional source records and published architecture stay available for another walkthrough.</Text>
      <Group justify="flex-end" mt="lg"><Button variant="default" onClick={() => setResetOpen(false)}>Cancel</Button><Button color="orange" loading={resetting} onClick={() => void resetQa()}>Reset QA data</Button></Group>
    </Modal>
  </main>;
}

function JourneyStep({ number, title, detail, href, icon }: { number: string; title: string; detail: string; href?: string; icon: React.ReactNode }) {
  const body = <><span className={styles.stepNumber}>{number}</span><ThemeIcon variant="light" radius="md" size={34}>{icon}</ThemeIcon><span><strong>{title}</strong><small>{detail}</small></span>{href ? <IconExternalLink size={15} /> : null}</>;
  return href ? <Link href={href} className={styles.step}>{body}</Link> : <div className={styles.step}>{body}</div>;
}
function ApplicationCard({ title, subtitle, entries, details, accent }: { title: string; subtitle: string; entries: [string, string][]; details: string[]; accent: string }) {
  return <Paper className={`${styles.appCard} ${styles[accent]}`}>
    <Group justify="space-between" mb="xs"><div><Text fw={850}>{title}</Text><Text size="xs" c="dimmed">{subtitle}</Text></div><IconDatabase size={20} /></Group>
    <Table verticalSpacing={6} className={styles.facts}><Table.Tbody>{entries.map(([label, value]) => <Table.Tr key={label}><Table.Td>{label}</Table.Td><Table.Td>{value}</Table.Td></Table.Tr>)}</Table.Tbody></Table>
    {details.length ? <div className={styles.details}>{details.map((value, index) => <Badge key={`${value}-${index}`} variant="light" color={accent} size="sm">{value}</Badge>)}</div> : null}
  </Paper>;
}
function field(row: Row | undefined, key: string) { const value = row?.[key]; return value == null || value === '' ? '—' : String(value); }
