'use client';

import { useMemo, useState } from 'react';
import Link from 'next/link';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import {
  IconArrowLeft, IconArrowRight, IconBolt, IconCalendarEvent, IconCheck,
  IconChevronRight, IconCircleCheck, IconDatabase, IconDownload, IconFileInvoice,
  IconPlayerPlay, IconRefresh, IconSearch, IconShield, IconX
} from '@tabler/icons-react';
import { apiFetch, apiPost } from '@/lib/api';
import { usePermissions } from '@/lib/use-permissions';
import styles from './insurance-lifecycle.module.css';

type Scenario = {
  code: string; sequence: string; family: string; transactionType: string; title: string;
  validation: string; prerequisite: string; operation: string; startingUnits: number;
  unitChange: number; effectiveDay: number; processedDay: number;
};
type Vehicle = { id: string; vin: string; type: string; eligible: boolean };
type Policy = { number: string; predecessor: string | null; status: string; pattern: string;
  termStart: string; termEnd: string; vehicles: Vehicle[]; feeBalance: number };
type Ledger = { id: string; policyNumber: string; transaction: string; effectiveDate: string;
  processedDate: string; attributedTerm: string; amount: number; explanation: string };
type Invoice = { id: string; kind: string; dueDate: string; amount: number;
  installment: number; installmentCount: number };
type Check = { label: string; passed: boolean; evidence: string };
type Run = { id: string; scenarioCode: string; parentRunId: string | null; status: string; createdAt: string; executedAt: string | null;
  before: Policy; after: Policy | null; ledger: Ledger[]; invoices: Invoice[]; checks: Check[] };
type Catalog = { installed: boolean; scenarios: Scenario[];
  followUps: Record<string, string[]>;
  rules: { annualPowerUnitFee: number; term: string; proration: string; status: string } };
type History = { id: string; scenarioCode: string; status: string; createdAt: string };
type RunAll = { total: number; passed: number; failed: number;
  runs: { code: string; runId: string; status: string; checks: number }[] };

const base = '/api/demo/guidewire/lifecycle';

export function InsuranceLifecyclePage() {
  const { ready, can, isAdmin } = usePermissions();
  const queryClient = useQueryClient();
  const [selectedCode, setSelectedCode] = useState('1');
  const [search, setSearch] = useState('');
  const [runId, setRunId] = useState<string | null>(null);
  const [busy, setBusy] = useState<string | null>(null);
  const [error, setError] = useState('');
  const [allResult, setAllResult] = useState<RunAll | null>(null);
  const catalog = useQuery({ queryKey: ['insurance-lifecycle', 'catalog'],
    queryFn: () => apiFetch<Catalog>(`${base}/scenarios`), enabled: ready && can('provision.read') });
  const history = useQuery({ queryKey: ['insurance-lifecycle', 'history'],
    queryFn: () => apiFetch<History[]>(`${base}/runs`), enabled: Boolean(catalog.data?.installed) });
  const run = useQuery({ queryKey: ['insurance-lifecycle', 'run', runId],
    queryFn: () => apiFetch<Run>(`${base}/runs/${runId}`), enabled: Boolean(runId) });
  const scenario = catalog.data?.scenarios.find(item => item.code === selectedCode);
  const visible = useMemo(() => (catalog.data?.scenarios || []).filter(item =>
    [item.sequence, item.family, item.title, item.validation, item.transactionType]
      .join(' ').toLowerCase().includes(search.trim().toLowerCase())), [catalog.data?.scenarios, search]);
  const groups = [...new Set(visible.map(item => item.family))];
  const current = run.data?.scenarioCode === selectedCode ? run.data : null;
  const lastEntry = current?.status === 'COMPLETED' || current?.status === 'FAILED'
    ? current.ledger[current.ledger.length - 1] : null;

  const act = async (action: string, task: () => Promise<void>) => {
    setBusy(action); setError('');
    try { await task(); } catch (cause) {
      setError(cause instanceof Error ? cause.message : 'The fictional application operation failed.');
    } finally { setBusy(null); }
  };
  const prepare = () => void act('prepare', async () => {
    const prepared = await apiPost<Run>(`${base}/runs`, { scenarioCode: selectedCode });
    setRunId(prepared.id); queryClient.setQueryData(['insurance-lifecycle', 'run', prepared.id], prepared);
    setAllResult(null); await queryClient.invalidateQueries({ queryKey: ['insurance-lifecycle', 'history'] });
  });
  const execute = () => {
    if (!current) return;
    void act('execute', async () => {
      const result = await apiPost<Run>(`${base}/runs/${current.id}/execute`, {});
      queryClient.setQueryData(['insurance-lifecycle', 'run', result.id], result);
      await queryClient.invalidateQueries({ queryKey: ['insurance-lifecycle', 'history'] });
    });
  };
  const continuePolicy = (nextCode: string) => {
    if (!current) return;
    void act('continue', async () => {
      const prepared = await apiPost<Run>(`${base}/runs/${current.id}/continue`, { scenarioCode: nextCode });
      setSelectedCode(nextCode); setRunId(prepared.id);
      queryClient.setQueryData(['insurance-lifecycle', 'run', prepared.id], prepared);
      await queryClient.invalidateQueries({ queryKey: ['insurance-lifecycle', 'history'] });
    });
  };
  const install = () => void act('install', async () => {
    await apiPost(`${base}/install`, {});
    await queryClient.invalidateQueries({ queryKey: ['insurance-lifecycle'] });
  });
  const runAll = () => void act('all', async () => {
    const result = await apiPost<RunAll>(`${base}/runs/all`, {});
    setAllResult(result); await queryClient.invalidateQueries({ queryKey: ['insurance-lifecycle', 'history'] });
  });
  const choose = (code: string, id?: string) => {
    setSelectedCode(code); setRunId(id || null); setAllResult(null); setError('');
  };

  return <main className={styles.page}>
    <header className={styles.header}>
      <Link className={styles.brand} href="/insurance-sim"><span className={styles.brandIcon}><IconShield size={20} /></span>
        <span><strong>Northline</strong><small>Insurance suite</small></span></Link>
      <nav className={styles.headerNav} aria-label="Insurance demo navigation">
        <Link href="/insurance-sim">Policy · Billing · Claims</Link>
        <span className={styles.activeNav}>Policy lifecycle</span>
      </nav>
      <span className={styles.fictional}>FICTIONAL APPLICATION</span>
      <Link className={styles.nexusLink} href="/guidewire-demo">TDM Nexus <IconArrowRight size={15} /></Link>
    </header>

    <div className={styles.intro}>
      <div><span className={styles.eyebrow}>APPLICATION TRANSACTION LAB</span>
        <h1>Policy lifecycle</h1><p>Execute the customer’s scenario inventory against an isolated fictional insurer.</p></div>
      <div className={styles.introActions}>
        <span className={styles.ruleTag}><IconBolt size={15} /> Illustrative fee schedule</span>
        {isAdmin && catalog.data?.installed ? <button type="button" className={styles.secondaryButton}
          disabled={Boolean(busy)} onClick={runAll}>Validate all {catalog.data.scenarios.length} variants</button> : null}
      </div>
    </div>
    {error ? <div className={styles.error} role="alert"><span>{error}</span><button type="button" onClick={() => setError('')} aria-label="Dismiss error"><IconX size={17} /></button></div> : null}
    {!ready || catalog.isPending ? <State message="Loading the insurance scenario catalogue…" />
      : !can('provision.read') ? <State message="Provision read access is required for this fictional application." />
      : catalog.isError ? <State message="The insurance scenario catalogue could not load." action={<button type="button" onClick={() => void catalog.refetch()}>Retry</button>} />
      : !catalog.data?.installed ? <State message="The isolated lifecycle demo needs to be installed. It does not alter the TDM source or QA tables."
        action={isAdmin ? <button type="button" onClick={install} disabled={busy === 'install'}>Install fictional lifecycle demo</button> : undefined} />
      : <div className={styles.workbench}>
        <aside className={styles.catalog}>
          <div className={styles.catalogHead}><strong>Scenario library</strong><span>{catalog.data.scenarios.length}</span></div>
          <label className={styles.search}><IconSearch size={17} /><input aria-label="Search lifecycle scenarios"
            placeholder="Search scenario, transaction or result" value={search}
            onChange={event => setSearch(event.target.value)} /></label>
          <div className={styles.scenarioList}>
            {groups.map(group => <section key={group}><h2>{group}</h2>{visible.filter(item => item.family === group).map(item =>
              <button type="button" key={item.code} onClick={() => choose(item.code)}
                className={`${styles.scenarioItem} ${selectedCode === item.code ? styles.selected : ''}`}>
                <span className={styles.sequence}>{item.sequence}</span><span><strong>{item.title}</strong><small>{item.validation}</small></span>
                <IconChevronRight size={15} /></button>)}</section>)}
            {!visible.length ? <p className={styles.noMatches}>No matching scenarios</p> : null}
          </div>
        </aside>

        <div className={styles.mainPanel}>
          {scenario ? <>
            <div className={styles.scenarioHeader}>
              <div><div className={styles.kicker}><span>SCENARIO {scenario.sequence}</span><span>{scenario.family}</span></div>
                <h2>{scenario.title}</h2><p>{scenario.validation}</p></div>
              <a href={`${base}/scenarios`} target="_blank" rel="noopener noreferrer" className={styles.apiLink}>Application API <IconArrowRight size={15} /></a>
            </div>
            <div className={styles.summaryStrip}>
              <div><span>{current?.parentRunId ? 'Carried policy' : 'Starting condition'}</span>
                <strong>{current?.parentRunId
                  ? `${current.before.status.toLowerCase()} policy · ${current.before.vehicles.length} power unit${current.before.vehicles.length === 1 ? '' : 's'}`
                  : scenario.prerequisite}</strong></div>
              <div><span>Transaction</span><strong>{scenario.transactionType}</strong></div>
              <div><span>Effective / processed</span><strong>Day {scenario.effectiveDay} / {scenario.processedDay}</strong></div>
              <div><span>Annual unit fee</span><strong>{money(catalog.data.rules.annualPowerUnitFee)}</strong></div>
            </div>
            <div className={styles.actionBar}>
              <div className={styles.steps} aria-label="Transaction steps"><Step number="1" label="Prepare policy" active={Boolean(current)} />
                <IconChevronRight size={15} /><Step number="2" label="Execute change" active={Boolean(current?.after)} />
                <IconChevronRight size={15} /><Step number="3" label="Check outcome" active={current?.status === 'COMPLETED'} /></div>
              <div className={styles.actions}>
                {isAdmin ? <button type="button" className={styles.secondaryButton} onClick={prepare} disabled={Boolean(busy)}>
                  <IconRefresh size={16} />{current ? 'Prepare fresh run' : 'Prepare policy'}</button> : null}
                {isAdmin && current?.status === 'PREPARED' ? <button type="button" className={styles.primaryButton}
                  onClick={execute} disabled={Boolean(busy)}><IconPlayerPlay size={16} />Execute transaction</button> : null}
              </div>
            </div>
            {!current ? <div className={styles.emptyRun}><IconCalendarEvent size={32} />
              <h3>Ready to run this scenario</h3><p>Prepare creates a clean fictional policy. Execute posts one transaction, its fee adjustment and invoice evidence.</p>
              {!isAdmin ? <span>An administrator can execute fictional transactions; you can review saved runs below.</span> : null}</div>
              : <div className={styles.evidence}>
                <div className={styles.resultBar}><span className={current.status === 'COMPLETED' ? styles.pass : current.status === 'FAILED' ? styles.failed : styles.pending}>
                  {current.status === 'COMPLETED' ? <IconCircleCheck size={17} /> : current.status === 'FAILED' ? <IconX size={17} /> : <IconBolt size={17} />}{current.status.replaceAll('_', ' ')}</span>
                  <span>Run {current.id.slice(0, 8)}{current.parentRunId ? ` · follows ${current.parentRunId.slice(0, 8)}` : ''}</span>
                  <a href={`${base}/runs/${current.id}`} target="_blank" rel="noopener noreferrer">Open JSON evidence <IconDownload size={15} /></a></div>
                {current.status === 'COMPLETED' && (catalog.data.followUps?.[current.scenarioCode] || []).length ?
                  <div className={styles.continueBar}><span>Continue this policy</span>
                    {(catalog.data.followUps[current.scenarioCode] || []).map(nextCode => <button type="button"
                      key={nextCode} disabled={!isAdmin || Boolean(busy)} onClick={() => continuePolicy(nextCode)}>
                      #{nextCode} · {catalog.data?.scenarios.find(item => item.code === nextCode)?.title}<IconArrowRight size={14} />
                    </button>)}</div> : null}
                <div className={styles.snapshots}><PolicyCard title="Before" policy={current.before} />
                  <PolicyCard title="After" policy={current.after} placeholder="Execute the transaction to see its result" /></div>
                {lastEntry ? <div className={styles.financialHero}><span>POSTED ADJUSTMENT</span>
                  <strong className={lastEntry.amount < 0 ? styles.credit : styles.charge}>{signedMoney(lastEntry.amount)}</strong>
                  <p>{lastEntry.explanation}</p><small>Effective {lastEntry.effectiveDate} · processed {lastEntry.processedDate} · {lastEntry.attributedTerm}</small></div> : null}
                <div className={styles.evidenceGrid}>
                  <section className={styles.card}><div className={styles.cardTitle}><IconDatabase size={18} /><h3>Policy fee ledger</h3></div>
                    <div className={styles.tableWrap}><table><thead><tr><th>Event</th><th>Policy</th><th>Effective</th><th>Term</th><th>Amount</th></tr></thead>
                      <tbody>{current.ledger.map(entry => <tr key={entry.id}><td>{entry.transaction}</td><td>{entry.policyNumber}</td>
                        <td>{entry.effectiveDate}</td><td>{entry.attributedTerm}</td><td>{signedMoney(entry.amount)}</td></tr>)}</tbody></table></div></section>
                  <section className={styles.card}><div className={styles.cardTitle}><IconFileInvoice size={18} /><h3>Invoice and credit documents</h3></div>
                    {current.invoices.length ? <div className={styles.tableWrap}><table><thead><tr><th>Document</th><th>Type</th><th>Due</th><th>Amount</th></tr></thead>
                      <tbody>{current.invoices.map(invoice => <tr key={invoice.id}><td>{invoice.id}</td><td>{invoice.kind}</td>
                        <td>{invoice.dueDate}</td><td>{signedMoney(invoice.amount)}</td></tr>)}</tbody></table></div>
                      : <p className={styles.awaiting}>No new document until the transaction executes.</p>}</section>
                </div>
                {current.checks.length ? <section className={styles.card}><div className={styles.cardTitle}><IconCheck size={18} /><h3>Application validation</h3>
                  <span className={styles.checkCount}>{current.checks.filter(check => check.passed).length}/{current.checks.length} passed</span></div>
                  <div className={styles.checks}>{current.checks.map(check => <div key={check.label} className={styles.check}>
                    {check.passed ? <IconCircleCheck size={18} className={styles.goodIcon} /> : <IconX size={18} className={styles.badIcon} />}
                    <span><strong>{check.label}</strong><small>{check.evidence}</small></span></div>)}</div></section> : null}
              </div>}
            <div className={styles.bottomGrid}>
              <section className={styles.card}><div className={styles.cardTitle}><IconBolt size={18} /><h3>Illustrative rules used</h3></div>
                <p>{catalog.data.rules.proration}</p><p>{catalog.data.rules.term}</p><small>{catalog.data.rules.status}</small></section>
              <section className={styles.card}><div className={styles.cardTitle}><IconRefresh size={18} /><h3>Recent application runs</h3></div>
                {history.data?.length ? <div className={styles.recentRuns}>{history.data.slice(0, 8).map(item =>
                  <button key={item.id} type="button" onClick={() => choose(item.scenarioCode, item.id)}>
                    <span>#{item.scenarioCode} · {catalog.data?.scenarios.find(s => s.code === item.scenarioCode)?.title || 'Scenario'}</span>
                    <small>{item.status} <IconChevronRight size={13} /></small></button>)}</div>
                  : <p className={styles.awaiting}>No application transactions have run yet.</p>}</section>
            </div>
          </> : <State message="Choose a lifecycle scenario." />}
        </div>
      </div>}
    {allResult ? <div className={styles.allOverlay} role="dialog" aria-modal="true" aria-label="Full catalogue validation">
      <div className={styles.allDialog}><div className={styles.allTitle}><div><span className={styles.eyebrow}>FULL CATALOGUE</span>
        <h2>{allResult.passed}/{allResult.total} scenario variants passed</h2><p>{allResult.failed} failed · every result is saved as an individual fictional application run.</p></div>
        <button type="button" onClick={() => setAllResult(null)} aria-label="Close full catalogue result"><IconX size={19} /></button></div>
        <div className={styles.allList}>{allResult.runs.map(item => <button key={item.runId} type="button"
          onClick={() => choose(item.code, item.runId)}><span>#{item.code} · {catalog.data?.scenarios.find(s => s.code === item.code)?.title}</span>
            <strong>{item.status}</strong></button>)}</div></div></div> : null}
    <footer className={styles.footer}><Link href="/insurance-sim"><IconArrowLeft size={14} /> Return to Policy, Billing and Claims</Link>
      <span>Northline is fictional. This simulator is not Guidewire and does not execute a carrier’s rating rules.</span></footer>
  </main>;
}

function Step({ number, label, active }: { number: string; label: string; active: boolean }) {
  return <span className={`${styles.step} ${active ? styles.stepActive : ''}`}><b>{active ? <IconCheck size={12} /> : number}</b>{label}</span>;
}

function PolicyCard({ title, policy, placeholder }: { title: string; policy: Policy | null; placeholder?: string }) {
  return <section className={styles.policyCard}><div className={styles.policyCardTitle}><span>{title.toUpperCase()}</span>
    {policy ? <span className={policy.status === 'CANCELLED' ? styles.cancelled : styles.active}>{policy.status}</span> : null}</div>
    {policy ? <><strong className={styles.policyNumber}>{policy.number}</strong>
      {policy.predecessor ? <small>Predecessor: {policy.predecessor}</small> : null}
      <div className={styles.policyFacts}><div><span>Power units</span><b>{policy.vehicles.length}</b></div>
        <div><span>Term</span><b>{policy.termStart} → {policy.termEnd}</b></div>
        <div><span>Cumulative fees posted</span><b>{money(policy.feeBalance)}</b></div>
        <div><span>Pattern</span><b>{policy.pattern.replaceAll('_', ' ')}</b></div></div>
      {policy.vehicles.length ? <div className={styles.vehicleList}>{policy.vehicles.map(vehicle => <span key={vehicle.id}>{vehicle.id}<small>{vehicle.eligible ? 'Eligible power unit' : 'Ineligible'}</small></span>)}</div>
        : <p className={styles.awaiting}>No power units yet.</p>}</>
      : <p className={styles.awaiting}>{placeholder}</p>}
  </section>;
}

function State({ message, action }: { message: string; action?: React.ReactNode }) {
  return <div className={styles.state}><IconShield size={30} /><p>{message}</p>{action}</div>;
}

function money(value: number) { return new Intl.NumberFormat('en-US', { style: 'currency', currency: 'USD' }).format(value); }
function signedMoney(value: number) { return `${value < 0 ? '−' : '+'}${money(Math.abs(value))}`; }
