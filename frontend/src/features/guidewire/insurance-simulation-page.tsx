'use client';

import { useState } from 'react';
import type { ReactNode } from 'react';
import Link from 'next/link';
import { useRouter, useSearchParams } from 'next/navigation';
import { useQueries, useQuery, useQueryClient } from '@tanstack/react-query';
import {
  IconAlertCircle, IconArrowUpRight, IconBuildingBank, IconCar,
  IconChevronRight, IconClipboardList, IconCreditCard, IconExternalLink,
  IconFileInvoice, IconFileText, IconCalendarEvent, IconRefresh, IconSearch, IconShield,
  IconUser
} from '@tabler/icons-react';
import { apiFetch } from '@/lib/api';
import { usePermissions } from '@/lib/use-permissions';
import styles from './insurance-simulation.module.css';

type Row = Record<string, unknown>;
type Application = 'policy' | 'billing' | 'claims';
type Scope = 'SOURCE' | 'QA';
type CaseCode = 'DUI_RENEWAL' | 'BILLING_DELINQUENCY' | 'CLAIM_PARTIAL_CHECK' | 'KEMPER_KCC_CHECK';
type CaseData = {
  caseCode?: string; scope: Scope; present: boolean;
  customer?: Row; policy?: Row; drivers?: Row[]; vehicles?: Row[]; coverages?: Row[];
  billingAccounts?: Row[]; invoices?: Row[]; payments?: Row[];
  claims?: Row[]; exposures?: Row[]; checks?: Row[]; checkEvents?: Row[]; formRequests?: Row[]; escalations?: Row[];
};
type Manifest = { installed: boolean };
type QaCustomer = { customer_id: string; full_name: string; policy_count: number; account_count: number; claim_count: number };

const cases: { code: CaseCode; name: string; line: string }[] = [
  { code: 'DUI_RENEWAL', name: 'Georgia renewal', line: 'Driver and renewal review' },
  { code: 'BILLING_DELINQUENCY', name: 'Delinquent account', line: 'Failed payment and overdue invoice' },
  { code: 'CLAIM_PARTIAL_CHECK', name: 'Arizona claim', line: 'Open claim and partial payment' },
  { code: 'KEMPER_KCC_CHECK', name: 'KCC S3 data states', line: 'Kemper policy, reserve and check lifecycle' }
];
const applications: { id: Application; name: string; icon: typeof IconShield }[] = [
  { id: 'policy', name: 'Policies', icon: IconShield },
  { id: 'billing', name: 'Billing', icon: IconFileInvoice },
  { id: 'claims', name: 'Claims', icon: IconClipboardList }
];
const applicationApi = { policy: 'POLICY', billing: 'BILLING', claims: 'CLAIMS' };

export function InsuranceSimulationPage() {
  const params = useSearchParams();
  const router = useRouter();
  const queryClient = useQueryClient();
  const { ready, can } = usePermissions();
  const [search, setSearch] = useState('');
  const application = parseApplication(params.get('app'));
  const selected = parseCase(params.get('case'));
  const scope: Scope = params.get('scope') === 'SOURCE' ? 'SOURCE' : 'QA';
  const requestedCustomerId = scope === 'QA' ? params.get('customer') : null;
  const manifest = useQuery({
    queryKey: ['guidewire-demo', 'manifest'],
    queryFn: () => apiFetch<Manifest>('/api/demo/guidewire/manifest'),
    enabled: ready && can('provision.read')
  });
  const installed = Boolean(manifest.data?.installed);
  const caseQueries = useQueries({
    queries: cases.map(item => ({
      queryKey: ['insurance-sim', item.code, scope],
      queryFn: () => apiFetch<CaseData>(`/api/demo/guidewire/cases/${item.code}?scope=${scope}`),
      enabled: ready && can('provision.read') && installed,
      staleTime: 15_000
    }))
  });
  const qaCustomers = useQuery({
    queryKey: ['insurance-sim', 'qa-customers', search],
    queryFn: () => apiFetch<QaCustomer[]>(`/api/demo/guidewire/qa-customers?q=${encodeURIComponent(search.trim())}`),
    enabled: ready && can('provision.read') && installed && scope === 'QA', staleTime: 5000
  });
  const selectedCustomerId = requestedCustomerId || (scope === 'QA' && !params.has('case')
    ? qaCustomers.data?.[0]?.customer_id || null : null);
  const qaCustomer = useQuery({
    queryKey: ['insurance-sim', 'qa-customer', selectedCustomerId],
    queryFn: () => apiFetch<CaseData>(`/api/demo/guidewire/qa-customers/${encodeURIComponent(selectedCustomerId || '')}`),
    enabled: ready && can('provision.read') && installed && Boolean(selectedCustomerId) && scope === 'QA', staleTime: 5000
  });
  const activeIndex = cases.findIndex(item => item.code === selected);
  const active = caseQueries[activeIndex];
  const current = selectedCustomerId ? qaCustomer : active;
  const data = current.data;
  const shownCases = cases.filter((item, index) => {
    const record = caseQueries[index].data;
    const haystack = [item.name, item.line, value(record?.policy, 'policy_number'),
      value(record?.customer, 'full_name'), value(record?.billingAccounts?.[0], 'account_id'),
      value(record?.claims?.[0], 'claim_number')].join(' ').toLowerCase();
    return haystack.includes(search.trim().toLowerCase());
  });

  const changeView = (patch: { app?: Application; case?: CaseCode; scope?: Scope; customer?: string | null }) => {
    const next = new URLSearchParams(params.toString());
    if (patch.app) next.set('app', patch.app);
    if (patch.case) { next.set('case', patch.case); next.delete('customer'); }
    if (patch.customer) next.set('customer', patch.customer);
    if (patch.customer === null) next.delete('customer');
    if (patch.scope) { next.set('scope', patch.scope); if (patch.scope === 'SOURCE') next.delete('customer'); }
    router.replace(`/insurance-sim?${next.toString()}`, { scroll: false });
  };
  const refresh = () => void queryClient.invalidateQueries({ queryKey: ['insurance-sim'] });
  const apiPath = selectedCustomerId
    ? `/api/demo/guidewire/qa-customers/${encodeURIComponent(selectedCustomerId)}`
    : `/api/demo/guidewire/cases/${selected}/applications/${applicationApi[application]}?scope=${scope}`;

  return <main className={styles.portal}>
    <header className={styles.header}>
      <div className={styles.brand}><span className={styles.brandMark}><IconShield size={21} stroke={2.2} /></span>
        <span><strong>Northline</strong><small>Insurance suite</small></span></div>
      <nav className={styles.appNav} aria-label="Insurance applications">
        {applications.map(item => <button key={item.id} type="button"
          className={application === item.id ? styles.appNavActive : ''}
          aria-current={application === item.id ? 'page' : undefined}
          onClick={() => changeView({ app: item.id })}><item.icon size={18} stroke={1.8} />{item.name}</button>)}
        <Link className={styles.appNavLink} href="/insurance-sim/lifecycle"><IconCalendarEvent size={18} />Lifecycle</Link>
      </nav>
      <div className={styles.headerRight}>
        <span className={styles.demoTag}>FICTIONAL DEMO</span>
        <Link className={styles.nexusLink} href="/guidewire-demo" target="_blank" rel="noopener noreferrer">
          TDM Nexus <IconArrowUpRight size={16} />
        </Link>
      </div>
    </header>

    <div className={styles.toolbar}>
      <div><span className={styles.overline}>NORTHLINE / {application.toUpperCase()}</span>
        <h1>{applications.find(item => item.id === application)?.name}</h1>
        <p>{application === 'policy' ? 'Policy servicing and insured details' : application === 'billing' ? 'Accounts, invoices and payments' : 'Losses, exposures and claim payments'}</p>
      </div>
      <div className={styles.toolbarActions}>
        <div className={styles.environment} role="group" aria-label="Data environment">
          <button type="button" onClick={() => changeView({ scope: 'SOURCE' })} className={scope === 'SOURCE' ? styles.environmentActive : ''}>Source</button>
          <button type="button" onClick={() => changeView({ scope: 'QA' })} className={scope === 'QA' ? styles.environmentActive : ''}>QA</button>
        </div>
        <button type="button" className={styles.iconButton} onClick={refresh} aria-label="Refresh insurance records" title="Refresh records"><IconRefresh size={19} /></button>
      </div>
    </div>

    {!ready ? <State title="Verifying access" detail="Checking your session and permissions." />
      : !can('provision.read') ? <State title="Access required" detail="Provision read access is required to view this fictional insurance application." />
      : manifest.isError ? <State title="Insurance service unavailable" detail="The TDM Nexus backend did not return the demo status." action={<button type="button" onClick={() => void manifest.refetch()}>Try again</button>} />
      : manifest.isPending ? <State title="Loading insurance workspace" detail="Checking the fictional application data." />
      : !installed ? <State title="Insurance demo is not installed" detail="An administrator can install its isolated fictional data from the TDM Nexus insurance demo page." action={<Link href="/guidewire-demo">Open demo setup <IconArrowUpRight size={15} /></Link>} />
      : <div className={styles.workspace}>
        <aside className={styles.queue} aria-label="Insurance records">
          <div className={styles.queueTitle}><span>Work queue</span><span className={styles.queueCount}>{shownCases.length + (scope === 'QA' ? qaCustomers.data?.length || 0 : 0)}</span></div>
          <label className={styles.searchBox}><IconSearch size={17} /><span className={styles.srOnly}>Find policy, customer, account or claim</span>
            <input value={search} onChange={event => setSearch(event.target.value)} placeholder="Find a record" /></label>
          <div className={styles.queueList}>
          {scope === 'QA' && qaCustomers.data?.length ? <><div className={styles.queueSubhead}>QA customer records · {qaCustomers.data.length} shown · search for more</div>
            {qaCustomers.data.map((customer) => <button key={customer.customer_id} type="button"
              onClick={() => changeView({ customer: customer.customer_id })}
              className={`${styles.queueItem} ${customer.customer_id === selectedCustomerId ? styles.queueSelected : ''}`}>
              <span className={styles.queueItemTop}><strong>{customer.customer_id}</strong><IconChevronRight size={16} /></span>
              <span className={styles.queueItemName}>{customer.full_name}</span>
              <span className={styles.queueItemBottom}><span>{customer.policy_count} policies · {customer.account_count} accounts · {customer.claim_count} claims</span><Status value="QA" /></span>
            </button>)}</> : null}
          <div className={styles.queueSubhead}>Sample cases · {scope === 'QA' ? 'QA environment' : 'Source environment'}</div>
            {shownCases.length ? shownCases.map(item => {
              const record = caseQueries[cases.findIndex(candidate => candidate.code === item.code)].data;
              return <button key={item.code} type="button" onClick={() => changeView({ case: item.code })}
                className={`${styles.queueItem} ${item.code === selected ? styles.queueSelected : ''}`}
                aria-current={item.code === selected ? 'true' : undefined}>
                <span className={styles.queueItemTop}><strong>{record?.present ? value(record.policy, 'policy_number') : item.name}</strong>
                  <IconChevronRight size={16} /></span>
                <span className={styles.queueItemName}>{record?.present ? value(record.customer, 'full_name') : item.line}</span>
                <span className={styles.queueItemBottom}><span>{item.name}</span><Status value={record?.present ? 'Available' : 'Not delivered'} /></span>
              </button>;
            }) : scope === 'SOURCE' || !qaCustomers.data?.length ? <div className={styles.queueEmpty}>No matching records</div> : null}
          </div>
          <div className={styles.queueFooter}>Fictional records for demonstration. No client insurance data.</div>
        </aside>

        <section className={styles.content} aria-live="polite">
          {current.isPending ? <State title="Loading record" detail="Retrieving the selected insurance record." />
            : current.isError ? <State title="Record could not load" detail="The application API did not return this record." action={<button type="button" onClick={() => void current.refetch()}>Try again</button>} />
            : !data?.present ? <div className={styles.undelivered}><span className={styles.emptyIcon}><IconFileText size={28} /></span>
                <span className={styles.overline}>NO RECORD IN {scope}</span><h2>This case is not in {scope === 'QA' ? 'the QA environment' : 'the fictional source'}.</h2>
                <p>{scope === 'QA' ? 'The policy and its linked billing and claims records appear here after TDM Nexus delivers this case to QA.' : 'Select another fictional case.'}</p>
                {scope === 'QA' ? <Link href="/guidewire-demo" target="_blank" rel="noopener noreferrer">Open TDM Nexus delivery <IconArrowUpRight size={16} /></Link> : null}</div>
              : <>
                <div className={styles.recordTop}><div className={styles.breadcrumb}>Insurance suite <IconChevronRight size={14} /> {applications.find(item => item.id === application)?.name} <IconChevronRight size={14} /> {value(data.policy, 'policy_number')}</div>
                  <a href={apiPath} target="_blank" rel="noopener noreferrer" className={styles.apiLink}>Application API <IconExternalLink size={16} /></a></div>
                {application === 'policy' ? <PolicyView data={data} navigate={changeView} />
                  : application === 'billing' ? <BillingView data={data} navigate={changeView} />
                    : <ClaimsView data={data} navigate={changeView} />}
              </>}
        </section>
      </div>}
    <footer className={styles.footer}>Northline Insurance is a fictional application simulation for TDM Nexus. It is not Guidewire software.</footer>
  </main>;
}

function PolicyView({ data, navigate }: { data: CaseData; navigate: (patch: { app?: Application }) => void }) {
  const policy = data.policy;
  const customer = data.customer;
  return <>
    <RecordHeading eyebrow="POLICY FILE" title={value(policy, 'policy_number')} subtitle={value(customer, 'full_name')}
      status={value(policy, 'status')} icon={<IconShield size={26} />} />
    <div className={styles.metricGrid}>
      <Metric label="Transaction" value={value(policy, 'transaction_type')} icon={<IconFileText size={20} />} />
      <Metric label="Jurisdiction" value={value(policy, 'state_code')} icon={<IconBuildingBank size={20} />} />
      <Metric label="Policy term" value={`${displayDate(policy?.effective_date)} – ${displayDate(policy?.expiration_date)}`} icon={<IconFileInvoice size={20} />} />
      <Metric label="Named drivers" value={String(data.drivers?.length ?? 0)} icon={<IconUser size={20} />} />
    </div>
    {policy?.insurer_name ? <Section title="Policy General" subtitle="Carrier, program and offering required by this test case" icon={<IconShield size={20} />}>
      <Facts items={[["Insurer", value(policy, 'insurer_name')], ["Program", value(policy, 'program_name')],
        ["Offering", value(policy, 'offering_name')], ["Policy status", value(policy, 'status')]]} />
    </Section> : null}
    <div className={styles.twoColumns}>
      <Section title="Insured" subtitle="Customer details associated with this policy" icon={<IconUser size={20} />}>
        <Facts items={[["Customer ID", value(customer, 'customer_id')], ["Name", value(customer, 'full_name')],
          ["Date of birth", displayDate(customer?.date_of_birth)], ["SSN", value(customer, 'ssn')], ["Address", value(customer, 'street_address')]]} />
      </Section>
      <Section title="Connected applications" subtitle="The policy number links this customer journey" icon={<IconCreditCard size={20} />}>
        <ConnectedLink title="Billing account" detail={value(data.billingAccounts?.[0], 'account_id')} onClick={() => navigate({ app: 'billing' })} />
        <ConnectedLink title="Claim file" detail={data.claims?.length ? value(data.claims[0], 'claim_number') : 'No claim on this policy'} onClick={() => navigate({ app: 'claims' })} />
      </Section>
    </div>
    <Section title="Drivers" subtitle="Listed operators and license details" icon={<IconUser size={20} />}>
      <DataTable rows={data.drivers} columns={[["Driver", 'full_name'], ["License", 'license_number'], ["DUI count", 'dui_count'], ["Latest conviction", 'latest_conviction_date']]} />
    </Section>
    <div className={styles.twoColumns}>
      <Section title="Vehicles" icon={<IconCar size={20} />}><DataTable rows={data.vehicles} columns={[["Vehicle ID", 'vehicle_id'], ["Model", 'model'], ["VIN", 'vin']]} /></Section>
      <Section title="Coverages" icon={<IconShield size={20} />}><DataTable rows={data.coverages} columns={[["Coverage", 'coverage_name'], ["Code", 'coverage_code'], ["Limit", 'limit_description']]} /></Section>
    </div>
  </>;
}

function BillingView({ data, navigate }: { data: CaseData; navigate: (patch: { app?: Application }) => void }) {
  const account = data.billingAccounts?.[0];
  const overdue = (data.invoices || []).filter(row => ['OVERDUE', 'PAST_DUE'].includes(value(row, 'status').toUpperCase()));
  const overdueAmount = overdue.reduce((total, row) => total + Number(row.amount || 0), 0);
  return <>
    <RecordHeading eyebrow="BILLING ACCOUNT" title={value(account, 'account_id')} subtitle={value(account, 'customer_name')}
      status={value(account, 'status')} icon={<IconFileInvoice size={26} />} />
    <div className={styles.metricGrid}>
      <Metric label="Overdue balance" value={currency(overdueAmount)} icon={<IconAlertCircle size={20} />} />
      <Metric label="Invoices" value={String(data.invoices?.length ?? 0)} icon={<IconFileInvoice size={20} />} />
      <Metric label="Payments" value={String(data.payments?.length ?? 0)} icon={<IconCreditCard size={20} />} />
      <Metric label="Linked policy" value={value(account, 'policy_number')} icon={<IconShield size={20} />} />
    </div>
    <div className={styles.twoColumns}>
      <Section title="Account profile" subtitle="Policyholder and account relationship" icon={<IconUser size={20} />}>
        <Facts items={[["Account ID", value(account, 'account_id')], ["Customer", value(account, 'customer_name')],
          ["Party key", value(account, 'party_key')], ["Account status", value(account, 'status')]]} />
      </Section>
      <Section title="Related records" subtitle="Move between applications using the same policy" icon={<IconShield size={20} />}>
        <ConnectedLink title="Policy file" detail={value(data.policy, 'policy_number')} onClick={() => navigate({ app: 'policy' })} />
        <ConnectedLink title="Claim file" detail={data.claims?.length ? value(data.claims[0], 'claim_number') : 'No claim on this policy'} onClick={() => navigate({ app: 'claims' })} />
      </Section>
    </div>
    <Section title="Invoices" subtitle="Open and overdue charges" icon={<IconFileInvoice size={20} />}>
      <DataTable rows={data.invoices} columns={[["Invoice", 'invoice_id'], ["Due date", 'due_date'], ["Amount", 'amount'], ["Status", 'status']]} />
    </Section>
    <Section title="Payments" subtitle="Posted and failed payment attempts" icon={<IconCreditCard size={20} />}>
      <DataTable rows={data.payments} columns={[["Payment", 'payment_id'], ["Invoice", 'invoice_id'], ["Amount", 'amount'], ["Status", 'status']]} />
    </Section>
  </>;
}

function ClaimsView({ data, navigate }: { data: CaseData; navigate: (patch: { app?: Application }) => void }) {
  const claim = data.claims?.[0];
  const reserves = (data.exposures || []).reduce((total, row) => total + Number(row.reserve_amount || 0), 0);
  const checks = (data.checks || []).reduce((total, row) => total + Number(row.amount || 0), 0);
  if (!claim) return <>
    <RecordHeading eyebrow="CLAIMS SEARCH" title="No claim on this policy" subtitle={value(data.policy, 'policy_number')}
      status="No claim" icon={<IconClipboardList size={26} />} />
    <Section title="Policy relationship" icon={<IconShield size={20} />}>
      <p className={styles.sectionEmpty}>This policy has no claim, exposure or check in the selected {data.scope} data.</p>
      <ConnectedLink title="Open policy file" detail={value(data.policy, 'policy_number')} onClick={() => navigate({ app: 'policy' })} />
    </Section>
  </>;
  return <>
    <RecordHeading eyebrow="CLAIM FILE" title={value(claim, 'claim_number')} subtitle={value(claim, 'claimant_name')}
      status={value(claim, 'status')} icon={<IconClipboardList size={26} />} />
    <div className={styles.metricGrid}>
      <Metric label="Loss date" value={displayDate(claim.loss_date)} icon={<IconFileText size={20} />} />
      <Metric label="Open reserve" value={currency(reserves)} icon={<IconBuildingBank size={20} />} />
      <Metric label="Checks issued" value={currency(checks)} icon={<IconCreditCard size={20} />} />
      <Metric label="Linked policy" value={value(claim, 'policy_number')} icon={<IconShield size={20} />} />
    </div>
    <div className={styles.twoColumns}>
      <Section title="Loss overview" subtitle="Claimant and policy relationship" icon={<IconUser size={20} />}>
        <Facts items={[["Claim number", value(claim, 'claim_number')], ["Claimant", value(claim, 'claimant_name')],
          ["Loss date", displayDate(claim.loss_date)], ["Status", value(claim, 'status')], ["Party key", value(claim, 'party_key')]]} />
      </Section>
      <Section title="Connected applications" subtitle="Follow the same insured journey" icon={<IconShield size={20} />}>
        <ConnectedLink title="Policy file" detail={value(data.policy, 'policy_number')} onClick={() => navigate({ app: 'policy' })} />
        <ConnectedLink title="Billing account" detail={value(data.billingAccounts?.[0], 'account_id')} onClick={() => navigate({ app: 'billing' })} />
      </Section>
    </div>
    <Section title="Exposures" subtitle="Loss exposures and reserves" icon={<IconCar size={20} />}>
      <DataTable rows={data.exposures} columns={[["Exposure", 'exposure_id'], ["Vehicle", 'vehicle_id'], ["Type", 'exposure_type'], ["Reserve", 'reserve_amount'], ["Status", 'status']]} />
    </Section>
    <Section title="Claim payments" subtitle="Checks associated with claim exposures" icon={<IconCreditCard size={20} />}>
      <DataTable rows={data.checks} columns={[["Check", 'check_id'], ["Exposure", 'exposure_id'], ["Amount", 'amount'], ["Type", 'check_type'], ["Stage", 'payment_stage'], ["Status", 'status']]} />
    </Section>
    {data.checkEvents?.length ? <Section title="Recorded check states" subtitle="Provisioned evidence of the expected states; no KCC workflow was executed" icon={<IconFileText size={20} />}>
      <DataTable rows={data.checkEvents} columns={[["Check", 'check_id'], ["Step", 'sequence_no'], ["State", 'status'], ["Evidence", 'event_note']]} />
    </Section> : null}
    {data.formRequests?.length ? <Section title="Form requests" icon={<IconFileInvoice size={20} />}>
      <DataTable rows={data.formRequests} columns={[["Check", 'check_id'], ["Creation step", 'step_number'], ["Form", 'form_code'], ["Status", 'status']]} />
    </Section> : null}
    {data.escalations?.length ? <Section title="Financial escalation" icon={<IconBuildingBank size={20} />}>
      <DataTable rows={data.escalations} columns={[["Job", 'job_id'], ["Claim", 'claim_number'], ["Status", 'status'], ["Result", 'result_code']]} />
    </Section> : null}
    {data.checks?.some(row => row.bank_name) ? <Section title="Check details" subtitle="Fictional bank label and the scenario's requested routing and FRN values" icon={<IconBuildingBank size={20} />}>
      <DataTable rows={data.checks} columns={[["Check", 'check_id'], ["Bank", 'bank_name'], ["Routing number", 'routing_number'], ["FRN", 'frn'], ["Account label", 'bank_account_label']]} />
    </Section> : null}
  </>;
}

function RecordHeading({ eyebrow, title, subtitle, status, icon }: { eyebrow: string; title: string; subtitle: string; status: string; icon: ReactNode }) {
  return <div className={styles.recordHeading}><span className={styles.recordIcon}>{icon}</span><div className={styles.recordTitle}>
    <span className={styles.overline}>{eyebrow}</span><h2>{title}</h2><p>{subtitle}</p></div><Status value={status} large /></div>;
}
function Status({ value: label, large = false }: { value: string; large?: boolean }) {
  const upper = label.toUpperCase();
  const tone = /FAILED|OVERDUE|DELINQUENT/.test(upper) ? styles.statusDanger : /ACTIVE|CURRENT|AVAILABLE|OPEN|ISSUED/.test(upper) ? styles.statusGood : styles.statusNeutral;
  return <span className={`${styles.status} ${tone} ${large ? styles.statusLarge : ''}`}>{large ? <span className={styles.statusDot} /> : null}{label}</span>;
}
function Metric({ label, value: amount, icon }: { label: string; value: string; icon: ReactNode }) {
  return <div className={styles.metric}><span className={styles.metricIcon}>{icon}</span><span>{label}</span><strong>{amount}</strong></div>;
}
function Section({ title, subtitle, icon, children }: { title: string; subtitle?: string; icon: ReactNode; children: ReactNode }) {
  return <section className={styles.section}><div className={styles.sectionHeading}><span className={styles.sectionIcon}>{icon}</span><div><h3>{title}</h3>{subtitle ? <p>{subtitle}</p> : null}</div></div>{children}</section>;
}
function Facts({ items }: { items: [string, string][] }) {
  return <dl className={styles.facts}>{items.map(([label, item]) => <div key={label}><dt>{label}</dt><dd>{item}</dd></div>)}</dl>;
}
function DataTable({ rows = [], columns }: { rows?: Row[]; columns: [string, string][] }) {
  if (!rows.length) return <p className={styles.sectionEmpty}>No records for this policy.</p>;
  return <div className={styles.tableScroll}><table className={styles.dataTable}><thead><tr>{columns.map(([label]) => <th key={label}>{label}</th>)}</tr></thead>
    <tbody>{rows.map((row, index) => <tr key={`${String(row[columns[0][1]] ?? '')}-${index}`}>{columns.map(([label, key]) =>
      <td key={label}>{key === 'status' ? <Status value={value(row, key)} /> : key.endsWith('_date') ? displayDate(row[key]) : key === 'amount' || key === 'reserve_amount' ? currency(Number(row[key] || 0)) : value(row, key)}</td>)}</tr>)}</tbody></table></div>;
}
function ConnectedLink({ title, detail, onClick }: { title: string; detail: string; onClick: () => void }) {
  return <button type="button" className={styles.connectedLink} onClick={onClick}><span><strong>{title}</strong><small>{detail}</small></span><IconChevronRight size={18} /></button>;
}
function State({ title, detail, action }: { title: string; detail: string; action?: ReactNode }) {
  return <div className={styles.state}><span className={styles.emptyIcon}><IconFileText size={28} /></span><h2>{title}</h2><p>{detail}</p>{action}</div>;
}
function parseApplication(value: string | null): Application {
  return value === 'billing' || value === 'claims' ? value : 'policy';
}
function parseCase(value: string | null): CaseCode {
  return value === 'DUI_RENEWAL' || value === 'CLAIM_PARTIAL_CHECK' || value === 'KEMPER_KCC_CHECK' ? value : 'BILLING_DELINQUENCY';
}
function value(row: Row | undefined, key: string): string {
  const raw = row?.[key]; return raw == null || raw === '' ? '—' : String(raw);
}
function displayDate(raw: unknown): string {
  if (raw == null || raw === '') return '—';
  const text = String(raw);
  const match = /^(\d{4})-(\d{2})-(\d{2})/.exec(text);
  return match ? `${match[2]}/${match[3]}/${match[1]}` : text;
}
function currency(amount: number): string {
  return Number.isFinite(amount) ? new Intl.NumberFormat('en-US', { style: 'currency', currency: 'USD' }).format(amount) : '—';
}
