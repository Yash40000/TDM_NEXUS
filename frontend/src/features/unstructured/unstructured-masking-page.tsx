'use client';
import { useEffect, useRef, useState } from 'react';
import { Alert, Badge, Button, FileInput, Group, Paper, Progress, SegmentedControl, Select, SimpleGrid, Stack, Tabs, Text, TextInput, Textarea, Title } from '@mantine/core';
import { IconCloudDownload, IconFile, IconFileAnalytics, IconFileTextShield, IconHistory, IconPlayerPlay, IconSearch, IconShieldLock } from '@tabler/icons-react';
import { useQueryClient } from '@tanstack/react-query';
import { apiFetch, apiFormPost, apiPost } from '@/lib/api';
import { keys } from '@/lib/keys';
import { usePermissions } from '@/lib/use-permissions';
import { useConfirm } from '@/components/confirm';
import { QueryErrorBanner } from '@/components/query-error-banner';
import { useUnstructuredCapabilities, useUnstructuredJobs, useUnstructuredProfiles } from './hooks';
import { ProfileEditor } from './profile-editor';
import { ColumnDiscovery, discoverable } from './column-discovery';
import type { UnstructuredCapabilities, UnstructuredJob, UnstructuredProfile } from './types';
import styles from './unstructured-workspace.module.css';

type Preview = { masked: string; findingsCount: number; findings: Record<string, number> };
const fictional = 'Customer Jane Doe: jane.doe@example.test, SSN 123-45-6789, card 4111 1111 1111 1111.';
const terminal = (job: UnstructuredJob) => ['COMPLETED', 'FAILED', 'CANCELED', 'CANCELLED'].includes(job.status);

export function UnstructuredMaskingPage() {
  const queryClient = useQueryClient();
  const { can } = usePermissions();
  const { confirm, confirmElement } = useConfirm();
  const profilesQuery = useUnstructuredProfiles();
  const jobsQuery = useUnstructuredJobs();
  const capabilitiesQuery = useUnstructuredCapabilities();
  const profiles = profilesQuery.data || [];
  const jobs = jobsQuery.data || [];
  const [tab, setTab] = useState<string | null>('run');
  const [mode, setMode] = useState('file');
  // undefined permits the initial active default; null is an explicitly cleared choice.
  const [profileId, setProfileId] = useState<number | null | undefined>(undefined);
  const [file, setFile] = useState<File | null>(null);
  const [seed, setSeed] = useState('');
  const [text, setText] = useState(fictional);
  const [result, setResult] = useState<{ value: Preview; profileKey: string } | null>(null);
  const [previewing, setPreviewing] = useState(false);
  const [starting, setStarting] = useState(false);
  const [jobBusy, setJobBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [submittedJob, setSubmittedJob] = useState<UnstructuredJob | null>(null);
  const [selectedJobId, setSelectedJobId] = useState<number | null>(null);
  const [jobSearch, setJobSearch] = useState('');
  const revision = useRef(0);
  const controller = useRef<AbortController | null>(null);
  const startLock = useRef(false);
  const effectiveId = profileId === undefined ? profiles.find(p => p.status === 'ACTIVE')?.id : profileId;
  const profile = profiles.find(p => p.id === effectiveId);
  const profileKey = profile ? String(profile.id) + ':' + profile.versionNo + ':' + profile.updatedAt + ':' + profile.status + ':' + profile.rulesJson : '';
  const visibleResult = result?.profileKey === profileKey ? result.value : null;
  const latestProfileKey = useRef(profileKey);
  useEffect(() => { latestProfileKey.current = profileKey; }, [profileKey]);
  useEffect(() => () => { revision.current++; controller.current?.abort(); }, []);
  const invalidatePreview = () => {
    revision.current++; controller.current?.abort(); controller.current = null;
    setPreviewing(false); setResult(null); setError(null);
  };
  const selectProfile = (next: number | null) => { invalidatePreview(); setProfileId(next); };
  const preview = async () => {
    if (!profile?.id || !text.trim() || !can('unstructured.read') || controller.current) return;
    const version = ++revision.current; const request = new AbortController(); controller.current = request;
    const requestedKey = profileKey;
    setPreviewing(true); setResult(null); setError(null);
    try {
      const value = await apiFetch<Preview>('/api/unstructured/preview', { method: 'POST', body: JSON.stringify({ profileId: profile.id, text, seed }), signal: request.signal });
      if (revision.current === version && latestProfileKey.current === requestedKey) setResult({ value, profileKey: requestedKey });
    } catch (failure) { if (revision.current === version && !request.signal.aborted) setError(message(failure)); }
    finally { if (revision.current === version) { setPreviewing(false); controller.current = null; } }
  };
  const start = async () => {
    if (startLock.current || !can('unstructured.run') || !file || !profile?.id || profile.status !== 'ACTIVE') return;
    startLock.current = true; setStarting(true); setError(null);
    try {
      const form = new FormData(); form.append('file', file); form.append('profileId', String(profile.id));
      if (seed) form.append('seed', seed);
      const job = await apiFormPost<UnstructuredJob>('/api/unstructured/jobs', form);
      setSubmittedJob(job); setSelectedJobId(job.id); setFile(null);
      void queryClient.invalidateQueries({ queryKey: keys.unstructured.jobs });
    } catch (failure) { setError(message(failure) + ' Check run history before retrying if the upload may have been accepted.'); }
    finally { startLock.current = false; setStarting(false); }
  };
  const jobAction = async (job: UnstructuredJob, action: 'cancel' | 'delete') => {
    if (jobBusy || !can(action === 'cancel' ? 'unstructured.cancel' : 'unstructured.manage')) return;
    if (!(await confirm({ title: action === 'delete' ? 'Delete run and output?' : 'Cancel this masking run?',
      message: action === 'delete' ? 'Delete "' + job.originalFilename + '" and its stored output? This cannot be undone.' : 'Request cancellation of "' + job.originalFilename + '"? Processing may take a moment to stop.',
      okText: action === 'delete' ? 'Delete run' : 'Request cancellation', danger: true }))) return;
    setJobBusy(true); setError(null);
    try {
      if (action === 'delete') {
        await apiFetch('/api/unstructured/jobs/' + job.id, { method: 'DELETE' });
        if (selectedJobId === job.id) setSelectedJobId(null);
        if (submittedJob?.id === job.id) setSubmittedJob(null);
      } else await apiPost('/api/unstructured/jobs/' + job.id + '/cancel', {});
      void queryClient.invalidateQueries({ queryKey: keys.unstructured.jobs });
    } catch (failure) { setError(message(failure)); }
    finally { setJobBusy(false); }
  };
  const liveJob = submittedJob ? jobs.find(j => j.id === submittedJob.id) || submittedJob : null;
  const historyJob = jobs.find(j => j.id === selectedJobId) || (selectedJobId === null ? jobs[0] : null);
  const profileOptions = profiles.filter(p => mode === 'text' || p.status === 'ACTIVE').map(p => ({ value: String(p.id), label: p.name + ' · v' + p.versionNo + (p.status !== 'ACTIVE' ? ' · ' + p.status : '') }));
  const shownProfileId = profile && (mode === 'text' || profile.status === 'ACTIVE') ? String(profile.id) : null;
  const refreshJobs = () => void jobsQuery.refetch();
  const details = (job: UnstructuredJob) => <RunDetails job={job} busy={jobBusy} canCancel={can('unstructured.cancel')} canDelete={can('unstructured.manage')} onAction={action => void jobAction(job, action)} />;
  return <main className={'forge-page ' + styles.page}>
    {confirmElement}
    <header className={styles.header}>
      <div><Title order={1} size="h3">File &amp; Text Masking</Title><Text size="xs" c="dimmed">Test a profile on fictional text, then mask a file and download the output.</Text></div>
      <Button size="xs" variant="subtle" onClick={() => setTab('formats')}>Supported formats &amp; handling</Button>
    </header>
    {error && <Alert mb="sm" color="red" title="Action needs attention" withCloseButton onClose={() => setError(null)}>{error}</Alert>}
    <Tabs value={tab} onChange={setTab} keepMounted>
      <Tabs.List>
        <Tabs.Tab value="run" leftSection={<IconFileTextShield size={16} />}>Mask &amp; preview</Tabs.Tab>
        <Tabs.Tab value="profiles" leftSection={<IconShieldLock size={16} />}>Masking profiles</Tabs.Tab>
        <Tabs.Tab value="history" leftSection={<IconHistory size={16} />}>Runs &amp; downloads</Tabs.Tab>
        <Tabs.Tab value="formats" leftSection={<IconFileAnalytics size={16} />}>Format support</Tabs.Tab>
      </Tabs.List>
      <Tabs.Panel value="run" pt="sm">
        <QueryErrorBanner title="Profiles could not be loaded" errors={[profilesQuery.error]} onRetry={() => profilesQuery.refetch()} />
        <Paper p="sm" withBorder className={styles.panel}>
          <Group justify="space-between" mb="sm"><Text fw={700}>Choose your input</Text><SegmentedControl aria-label="Input type" value={mode} disabled={starting} onChange={value => { invalidatePreview(); setMode(value); }} data={[{ value: 'file', label: 'Upload file' }, { value: 'text', label: 'Sample text' }]} /></Group>
          <SimpleGrid cols={{ base: 1, sm: 2 }}>
            <Select label={mode === 'file' ? 'Active masking profile' : 'Saved masking profile'} placeholder={profilesQuery.isLoading ? 'Loading profiles…' : 'Search and choose a profile'} searchable clearable nothingFoundMessage="No matching profiles" data={profileOptions} value={shownProfileId} disabled={starting || profilesQuery.isError} onChange={value => selectProfile(value ? Number(value) : null)} />
            <TextInput label="Repeatable seed (optional)" description="Reuses deterministic choices where supported by the function." value={seed} disabled={starting} onChange={e => { invalidatePreview(); setSeed(e.currentTarget.value); }} />
          </SimpleGrid>
          {!profilesQuery.isLoading && !profilesQuery.isError && !profileOptions.length && <Alert mt="sm" color="yellow">No {mode === 'file' ? 'active' : 'saved'} profile is available. {can('unstructured.manage') ? <Button size="compact-xs" variant="subtle" onClick={() => setTab('profiles')}>Configure a profile</Button> : 'Ask a profile administrator for access.'}</Alert>}
          {profile && <Text mt={6} size="xs" c="dimmed">{profile.description || profile.name} · saved version {profile.versionNo}. Preview does not use unsaved profile edits.</Text>}
        </Paper>
        <div className={styles.runGrid}>
          <Paper p="sm" withBorder className={styles.panel}>
            {mode === 'file' ? <>
              <Text fw={700}>Upload a document or data file</Text>
              <Text size="sm" c="dimmed" mt={5}>CSV comes back as CSV and Excel as an .xlsx workbook. For CSV and Excel, discover and approve columns below, as for a table. Some document formats produce masked text; see Format support.</Text>
              <FileInput mt="sm" label="File to mask" placeholder="Choose a file" value={file} onChange={value => { setFile(value); setError(null); }} disabled={!can('unstructured.run') || starting} clearable leftSection={<IconFile size={16} />} />
              {file && <Text size="xs" mt={6}>{(file.size / 1024).toLocaleString(undefined, { maximumFractionDigits: 1 })} KB · upload limits are enforced by the server.</Text>}
              <Button mt="md" leftSection={<IconPlayerPlay size={16} />} loading={starting} disabled={!can('unstructured.run') || !file?.size || profile?.status !== 'ACTIVE' || profilesQuery.isError} onClick={() => void start()}>Start masking</Button>
              <Text size="xs" c="dimmed" mt={8}>{!can('unstructured.run') ? 'Your role can preview saved profiles, but cannot start a file run.' : !file?.size || profile?.status !== 'ACTIVE' ? 'Choose an active profile and a non-empty file to start.' : 'Uploads go to the TDM Nexus backend. Starting creates a tracked masking job.'}</Text>
            </> : <>
              <Textarea label="Fictional sample text" description="Sent to the TDM Nexus backend. Use fictional data only; no file job is created." minRows={6} maxRows={12} autosize maxLength={12000} value={text} spellCheck={false} onChange={e => { invalidatePreview(); setText(e.currentTarget.value); }} />
              <Group gap="xs" mt="sm"><Button leftSection={<IconPlayerPlay size={15} />} loading={previewing} disabled={!profile || !text.trim() || profilesQuery.isError || !can('unstructured.read')} onClick={() => void preview()}>Preview masking</Button><Button variant="subtle" size="xs" onClick={() => { invalidatePreview(); setText(fictional); }}>Use example</Button></Group>
              <Text size="xs" c="dimmed" mt={8}>{text.length.toLocaleString()} / 12,000 characters. Plain-text preview uses the selector “preview”; file-specific selector rules may not match here. Test those with a fictional file.</Text>
            </>}
          </Paper>
          <Paper p="sm" withBorder className={styles.panel} aria-live="polite">
            {mode === 'text' ? <>
              <Group justify="space-between"><Text fw={700}>Preview result</Text>{visibleResult && <Badge color={visibleResult.findingsCount ? 'green' : 'yellow'}>{visibleResult.findingsCount} replacements</Badge>}</Group>
              {previewing ? <Text className={styles.empty}>Applying saved profile…</Text> : visibleResult ? <>
                <pre className={styles.preview}>{visibleResult.masked === '' ? '(empty output)' : visibleResult.masked}</pre>
                <Group gap={5}>{Object.entries(visibleResult.findings || {}).map(([type, count]) => <Badge key={type} variant="light">{type}: {count}</Badge>)}</Group>
                <Text size="xs" c="dimmed" mt="sm">{visibleResult.findingsCount ? 'Preview checks this text only; it does not prove all sensitive content was found.' : 'No matching content was replaced. Check the pattern and selector before using the profile.'} Changing the input, seed or profile clears this result.</Text>
              </> : <Text className={styles.empty}>Your masked sample and replacement counts will appear here.</Text>}
            </> : <>
              <Group justify="space-between"><Text fw={700}>Current file run</Text><Button size="compact-xs" variant="subtle" onClick={() => setTab('history')}>View all runs</Button></Group>
              <QueryErrorBanner title="Run status could not refresh" errors={[jobsQuery.error]} onRetry={refreshJobs} />
              {liveJob ? details(liveJob) : <Text className={styles.empty}>Start masking to see progress and download the completed output. Previous runs stay in Runs &amp; downloads.</Text>}
            </>}
          </Paper>
        </div>
        {mode === 'file' && file && discoverable(file) && <ColumnDiscovery file={file} canScan={can('unstructured.run')} canSave={can('unstructured.manage')}
          onSaved={saved => { void queryClient.invalidateQueries({ queryKey: keys.unstructured.profiles }); selectProfile(saved.id ?? null); }} />}
      </Tabs.Panel>
      <Tabs.Panel value="profiles" pt="sm">
        <QueryErrorBanner title="Profiles could not be loaded" errors={[profilesQuery.error]} onRetry={() => profilesQuery.refetch()} />
        <ProfileEditor profiles={profiles} loading={profilesQuery.isLoading} editable={can('unstructured.manage') && !profilesQuery.isError} active={tab === 'profiles'} onSaved={() => { invalidatePreview(); void queryClient.invalidateQueries({ queryKey: keys.unstructured.profiles }); }} onPreview={(saved: UnstructuredProfile) => { selectProfile(saved.id || null); setMode('text'); setTab('run'); }} />
      </Tabs.Panel>
      <Tabs.Panel value="history" pt="sm">
        <QueryErrorBanner title="Run history could not be loaded" errors={[jobsQuery.error]} onRetry={refreshJobs} />
        <div className={styles.libraryGrid}>
          <Paper p="sm" withBorder className={styles.panel}>
            <Group justify="space-between"><Text fw={700}>Run history</Text><Button size="compact-xs" variant="subtle" onClick={refreshJobs}>Refresh</Button></Group>
            <TextInput mt="sm" aria-label="Search file runs" placeholder="Filename, status or run ID" leftSection={<IconSearch size={14} />} value={jobSearch} onChange={e => setJobSearch(e.currentTarget.value)} />
            <div className={styles.list}>
              {jobsQuery.isLoading && <Text size="sm">Loading runs…</Text>}
              {jobs.filter(job => (job.originalFilename + ' ' + job.id + ' ' + job.status).toLowerCase().includes(jobSearch.toLowerCase().trim())).map(job => <button type="button" key={job.id} className={styles.item} aria-pressed={historyJob?.id === job.id} onClick={() => setSelectedJobId(job.id)}>
                <Text size="sm" fw={700}>{job.originalFilename}</Text><Group gap={6} mt={4}><Badge size="xs" color={statusColor(job.status)}>{human(job.status)}</Badge><Text size="xs">#{job.id}</Text></Group><Text size="xs" c="dimmed" mt={4}>{new Date(job.createdAt).toLocaleString()}</Text>
              </button>)}
              {!jobsQuery.isLoading && !jobsQuery.isError && !jobs.length && <Text size="sm" c="dimmed">No file runs yet.</Text>}
              {!!jobs.length && !jobs.some(job => (job.originalFilename + ' ' + job.id + ' ' + job.status).toLowerCase().includes(jobSearch.toLowerCase().trim())) && <Text size="sm" c="dimmed">No runs match your search.</Text>}
            </div>
          </Paper>
          <Paper p="sm" withBorder className={styles.panel}>{historyJob ? details(historyJob) : <Text className={styles.empty}>Choose a run to inspect its progress, findings and output.</Text>}</Paper>
        </div>
      </Tabs.Panel>
      <Tabs.Panel value="formats" pt="sm">
        <QueryErrorBanner title="Format support could not be loaded" errors={[capabilitiesQuery.error]} onRetry={() => capabilitiesQuery.refetch()} />
        {capabilitiesQuery.isLoading ? <Text size="sm">Loading format support…</Text> : capabilitiesQuery.data ? <FormatCoverage capabilities={capabilitiesQuery.data} /> : null}
      </Tabs.Panel>
    </Tabs>
  </main>;
}

function RunDetails({ job, busy, canCancel, canDelete, onAction }: { job: UnstructuredJob; busy: boolean; canCancel: boolean; canDelete: boolean; onAction: (action: 'cancel' | 'delete') => void }) {
  const findings = safeObject(job.findingsJson);
  return <Stack gap="sm" mt="sm">
    <Group justify="space-between"><Text fw={700}>{job.originalFilename}</Text><Badge color={statusColor(job.status)}>{human(job.status)}</Badge></Group>
    <Text size="sm">{job.message || human(job.stage)}</Text>
    <Progress aria-label="Masking progress" value={Math.min(100, Math.max(0, job.progress))} color={statusColor(job.status)} animated={!terminal(job)} />
    <SimpleGrid cols={{ base: 2, sm: 3 }}><Metric label="Progress" value={job.progress + '%'} /><Metric label="Findings" value={job.findingsCount.toLocaleString()} /><Metric label="Format" value={job.detectedFormat || 'Detecting'} /></SimpleGrid>
    <Text size="xs" c="dimmed">Output handling: {human(job.outputStrategy || 'Pending')}. Profile #{job.profileId} · version {job.profileVersion}.</Text>
    {job.errorMessage && <Alert color="red" title="Run failed">{job.errorMessage}</Alert>}
    <Group gap={6}>{Object.entries(findings).map(([type, count]) => <Badge key={type} variant="light">{type}: {String(count)}</Badge>)}</Group>
    <Group gap={6}>
      {job.status === 'COMPLETED' && job.outputName && <Button component="a" href={'/api/unstructured/jobs/' + job.id + '/download'} size="sm" leftSection={<IconCloudDownload size={16} />}>Download masked output</Button>}
      {!terminal(job) && canCancel && <Button color="red" variant="light" size="xs" disabled={busy || job.cancelRequested} onClick={() => onAction('cancel')}>{job.cancelRequested ? 'Cancellation requested' : 'Cancel run'}</Button>}
      {terminal(job) && canDelete && <Button color="red" variant="subtle" size="xs" disabled={busy} onClick={() => onAction('delete')}>Delete run &amp; output</Button>}
    </Group>
    {job.status === 'COMPLETED' && !job.outputName && <Text size="sm" c="dimmed">No downloadable output is available. It may have expired under the retention policy.</Text>}
    <details className={styles.details}><summary>Run details &amp; checksums</summary>
      <Text size="xs" mt={6}>Run #{job.id} · {job.createdBy} · {new Date(job.createdAt).toLocaleString()}</Text>
      <Text size="xs">Stage: {human(job.stage)} · {job.bytesRead.toLocaleString()} bytes · {job.charsProcessed.toLocaleString()} characters</Text>
      <Text size="xs">Source SHA-256: {job.sourceSha256 || 'Not recorded'}</Text><Text size="xs">Output SHA-256: {job.outputSha256 || 'Not recorded'}</Text>
    </details>
  </Stack>;
}
function FormatCoverage({ capabilities }: { capabilities: UnstructuredCapabilities }) {
  return <Stack gap="sm">
    <Text size="sm">Handling reported by your backend. Review the output type before starting a file run.</Text>
    <SimpleGrid cols={{ base: 1, md: 3 }}>{[
      { title: 'Native structure', color: 'green', rows: capabilities.nativePreserving, detail: 'Mask within the supported logical file structure.' },
      { title: 'Text output', color: 'blue', rows: capabilities.safeTextRebuild, detail: 'Extract and mask text. The original document layout is not retained.' },
      { title: 'Extractor required', color: 'yellow', rows: capabilities.blockedWithoutExtractor, detail: capabilities.guarantee }
    ].map(group => <Paper key={group.title} p="md" withBorder className={styles.panel}><Text fw={700}>{group.title}</Text><Text size="sm" c="dimmed" mt={5}>{group.detail}</Text><Group gap={5} mt="sm">{group.rows.map(row => <Badge key={row} variant="light" color={group.color} style={{ height: 'auto', whiteSpace: 'normal' }}>{row}</Badge>)}</Group></Paper>)}</SimpleGrid>
    <Paper p="sm" withBorder><Text size="sm" fw={700}>Before using real files</Text><Text size="sm" c="dimmed">Test representative fictional samples, including selectors and unmatched text. A completed job confirms processing, not that every sensitive field was detected. Downloads remain subject to server permissions and retention.</Text></Paper>
  </Stack>;
}
function Metric({ label, value }: { label: string; value: string }) { return <div><Text size="xs" c="dimmed">{label}</Text><Text fw={700}>{value}</Text></div>; }
function safeObject(value?: string | null): Record<string, unknown> { try { const parsed = JSON.parse(value || '{}'); return parsed && typeof parsed === 'object' && !Array.isArray(parsed) ? parsed : {}; } catch { return {}; } }
function human(value: string) { return value.replaceAll('_', ' ').toLowerCase().replace(/^./, letter => letter.toUpperCase()); }
function statusColor(status: string) { return status === 'COMPLETED' ? 'green' : status === 'FAILED' ? 'red' : ['CANCELED', 'CANCELLED'].includes(status) ? 'gray' : 'blue'; }
function message(error: unknown) { return error instanceof Error ? error.message : 'The request failed.'; }
