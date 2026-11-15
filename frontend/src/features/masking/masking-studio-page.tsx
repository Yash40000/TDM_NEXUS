'use client';

import { useEffect, useMemo, useRef, useState } from 'react';
import { ActionIcon, Alert, Badge, Button, Checkbox, Drawer, Group, Paper, SegmentedControl, SimpleGrid, Stack, Text, Textarea, TextInput, Title, Tooltip } from '@mantine/core';
import { IconPlayerPlay, IconSearch, IconStar, IconStarFilled, IconTrash } from '@tabler/icons-react';
import { useQueryClient } from '@tanstack/react-query';
import { useLocalStorage } from '@mantine/hooks';
import { useRouter } from 'next/navigation';

import { apiFetch } from '@/lib/api';
import { keys } from '@/lib/keys';
import { usePermissions, type AuthMe } from '@/lib/use-permissions';
import { QueryErrorBanner } from '@/components/query-error-banner';
import type { MaskPreview } from '@/lib/types';
import { EmptyPanel, isLookupOptionsFunction, LookupOptionsBuilder, ParamControl, PreviewResult } from './components';
import { useMaskingFunctions, useMaskingLookupReferences, useMaskingScripts, useMaskingValueLists } from './hooks';
import type { StudioPreviewDraft } from './types';
import { defaultMaskParamsForMap, functionCategory, functionSummary, maskParamLabel, technicalInputProps } from './utils';
import { studioHandoffKey } from './studio-handoff';
import styles from './masking-studio.module.css';
import { useMaskingWorkspace } from './workspace-context';

const sampleValues: Record<string, string> = {
  SSN: '123-45-6789',
  CREDIT_CARD: '4111 1111 1111 1111',
  EMAIL: 'jane.doe@example.test',
  PHONE: '+1 (415) 555-0182',
  ADDRESS_US: '12 Rosewood Ave, Austin, TX 73301, USA',
  FULL_NAME: 'Jane Q Doe',
  FIRST_NAME: 'Yash',
  LAST_NAME: 'Patel',
  COMPANY: 'Forge Bank',
  DATE_SHIFT: '2026-11-05',
  AGE: '2026-11-15',
  DOB_AGE_BAND: '1987-04-12',
  CITY_STATE_ZIP: 'Austin, TX 73301',
  CHARACTER_MAP: 'DL-8451-2298',
  TOKENIZE: 'customer-10025',
  SECURE_LOOKUP: 'Preferred',
  DIRECT_LOOKUP: 'A',
  HASH_LOOKUP: 'customer-10025',
  REDACT: '9988776655443322',
  NUMERIC_NOISE: '924.41',
  MIN_MAX: '924.41',
  BANK_ACCOUNT: '003456789012',
  IBAN: 'GB82 WEST 1234 5698 7654 32',
  SWIFT_BIC: 'BOFAUS3NXXX',
  ABA_ROUTING: '021000021',
  NATIONAL_ID: '123-45-6789',
  IP_ADDRESS: '192.168.10.24',
  MAC_ADDRESS: '00:1A:2B:3C:4D:5E',
  UUID: '550e8400-e29b-41d4-a716-446655440000',
  SCRIPT: 'yash1234',
  SWIFT_MT: [
    '{1:F01BANKBEBBAXXX0000000000}{2:I103DEUTDEFFXXXXN}{4:',
    ':20:REF20240719',
    ':23B:CRED',
    ':32A:240719USD1500,00',
    ':50K:/12345678',
    'JOHN DOE',
    '123 MAIN STREET',
    ':59:/87654321',
    'JANE SMITH',
    ':70:INVOICE 998877',
    ':71A:SHA',
    '-}'
  ].join('\n')
};

type Sample = { id: number; value: string; isNull: boolean };
type Outcome = { id: number; original: string | null; masked?: string | null; error?: string };

export function MaskingStudioPage({ embedded = false }: { embedded?: boolean }) {
  const workspace = useMaskingWorkspace();
  const Container = embedded ? 'section' : 'main';
  const router = useRouter();
  const queryClient = useQueryClient();
  const { can } = usePermissions();
  const functionsQuery = useMaskingFunctions();
  const scriptsQuery = useMaskingScripts();
  const valueListsQuery = useMaskingValueLists();
  const lookupReferencesQuery = useMaskingLookupReferences();
  const functions = useMemo(() => functionsQuery.data || [], [functionsQuery.data]);
  const username = queryClient.getQueryData<AuthMe>(keys.auth.me)?.user?.username || 'session';
  const [favorites, setFavorites] = useLocalStorage<string[]>({ key: `scenara.masking.favorites.${encodeURIComponent(username)}`, defaultValue: [] });
  const [recent, setRecent] = useLocalStorage<string[]>({ key: `scenara.masking.recent.${encodeURIComponent(username)}`, defaultValue: [] });
  const safeFavorites = Array.isArray(favorites) ? favorites.filter(value => typeof value === 'string' && functions.includes(value)) : [];
  const safeRecent = Array.isArray(recent) ? recent.filter(value => typeof value === 'string' && functions.includes(value)) : [];
  const [search, setSearch] = useState('');
  const [category, setCategory] = useState('ALL');
  const [library, setLibrary] = useState('all');
  const [tryOpen, setTryOpen] = useState(false);
  const [draft, setDraft] = useState<StudioPreviewDraft>({ functionName: '', value: '', seed: '', param1: '', param2: '' });
  const [samples, setSamples] = useState<Sample[]>([]);
  const nextSample = useRef(1);
  const [outcomes, setOutcomes] = useState<Outcome[]>([]);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const version = useRef(0);
  const request = useRef<AbortController | null>(null);
  useEffect(() => () => { version.current++; request.current?.abort(); }, []);

  const invalidate = () => {
    version.current++;
    request.current?.abort();
    request.current = null;
    setPending(false);
    setOutcomes([]);
    setError(null);
  };
  const updateDraft = (patch: Partial<StudioPreviewDraft>) => { invalidate(); setDraft(current => ({ ...current, ...patch })); };
  const updateSample = (id: number, patch: Partial<Sample>) => {
    invalidate(); setSamples(current => current.map(sample => sample.id === id ? { ...sample, ...patch } : sample));
  };
  const chooseFunction = (fn: string) => {
    if (!functions.includes(fn)) return;
    invalidate();
    const defaults = defaultMaskParamsForMap(fn, null);
    setDraft({ functionName: fn, value: '', seed: '', param1: fn === 'AGE' ? '+5d' : defaults.param1 || '', param2: defaults.param2 || '' });
    setSamples([{ id: nextSample.current++, value: sampleValues[fn] || '', isNull: false }]);
    setRecent([fn, ...safeRecent.filter(value => value !== fn)].slice(0, 8));
    setTryOpen(true);
  };
  const selectedFunction = draft.functionName;
  const available = functions.includes(selectedFunction) && functionsQuery.isSuccess && !functionsQuery.isError;
  const categories = useMemo(() => ['ALL', ...Array.from(new Set(functions.map(functionCategory))).sort()], [functions]);
  const filteredFunctions = functions.filter(fn => {
    const query = search.trim().toLowerCase();
    return (category === 'ALL' || functionCategory(fn) === category)
      && (library !== 'favorites' || safeFavorites.includes(fn))
      && (library !== 'recent' || safeRecent.includes(fn))
      && (!query || `${fn} ${functionCategory(fn)} ${functionSummary(fn)}`.toLowerCase().includes(query));
  }).sort((a, b) => library === 'recent' ? safeRecent.indexOf(a) - safeRecent.indexOf(b) : a.localeCompare(b));
  const tooLarge = samples.some(sample => !sample.isNull && sample.value.length > 10000);
  const success = outcomes.length === samples.length && outcomes.length > 0 && outcomes.every(outcome => !outcome.error);
  const preview = async () => {
    if (!available || !can('policy.read') || pending || tooLarge || !samples.length) return;
    invalidate();
    const currentVersion = version.current;
    const controller = new AbortController();
    request.current = controller;
    setPending(true);
    const config = { ...draft };
    const inputs = samples.map(sample => ({ ...sample }));
    const results: Outcome[] = [];
    for (const sample of inputs) {
      if (currentVersion !== version.current) return;
      const value = sample.isNull ? null : sample.value;
      try {
        const payload = await apiFetch<MaskPreview>('/api/policies/preview', {
          method: 'POST', signal: controller.signal,
          body: JSON.stringify({ function: config.functionName, value, seed: config.seed || null, param1: config.param1 || null, param2: config.param2 || null })
        });
        if (!payload || !Object.prototype.hasOwnProperty.call(payload, 'masked')) throw new Error('Preview response did not include a masked result.');
        results.push({ id: sample.id, original: value, masked: payload.masked });
      } catch (failure) {
        if (currentVersion !== version.current || controller.signal.aborted) return;
        results.push({ id: sample.id, original: value, error: failure instanceof Error ? failure.message : 'Preview failed.' });
      }
    }
    if (currentVersion !== version.current) return;
    setOutcomes(results);
    setPending(false);
    request.current = null;
    const failed = results.filter(result => result.error);
    setError(failed.length ? `${failed.length} of ${inputs.length} samples failed. Review the errors below and adjust the configuration.` : null);
  };

  return <Container className={`${embedded ? '' : 'forge-page'} masking-page ${styles.page}`}>
    <header className={styles.header}>
      <div><Title order={embedded ? 2 : 1} size={embedded ? 'h4' : 'h2'}>{embedded ? 'Function library' : 'Masking Studio'}</Title><Text size="sm" c="dimmed">Browse → configure → test → use in policy. A sample lab, not a database run.</Text></div>
      <Badge variant="light">{functions.length} functions</Badge>
    </header>
    <QueryErrorBanner errors={[functionsQuery.error, scriptsQuery.error, valueListsQuery.error, lookupReferencesQuery.error]}
      onRetry={() => Promise.all([functionsQuery.refetch(), scriptsQuery.refetch(), valueListsQuery.refetch(), lookupReferencesQuery.refetch()])}
      title="Masking Studio could not load its catalog" />
    <Paper p="md" withBorder>
      <Group mb="md" gap="sm" wrap="wrap">
        <TextInput aria-label="Search masking functions" placeholder="Search name, category, or behavior" leftSection={<IconSearch size={16} />} value={search} onChange={event => setSearch(event.currentTarget.value)} style={{ flex: 1, minWidth: 180 }} />
        <SegmentedControl aria-label="Function library" value={library} onChange={setLibrary} data={[{ value: 'all', label: 'All' }, { value: 'favorites', label: 'Favorites' }, { value: 'recent', label: 'Recent' }]} />
        <Badge variant="light">{filteredFunctions.length} shown</Badge>
      </Group>
      <div className={styles.catalog}>
        <nav className={styles.categories} aria-label="Function categories">
          {categories.map(item => <button type="button" key={item} className={styles.category} aria-pressed={category === item} onClick={() => setCategory(item)}>{item === 'ALL' ? 'All categories' : item}</button>)}
        </nav>
        <div className={styles.list}>
          {functionsQuery.isLoading ? <Text p="md" role="status">Loading masking functions…</Text> : functionsQuery.isError ? <Text p="md" c="red">Catalog unavailable. Retry above.</Text> : filteredFunctions.map(fn => <div key={fn} className={styles.row}>
            <button type="button" className={styles.choose} aria-label={`Configure ${fn}`} onClick={() => chooseFunction(fn)}>
              <Text fw={700} size="sm">{fn}</Text><Text size="xs" c="dimmed">{functionSummary(fn)}</Text>
            </button>
            <Badge variant="light" color="gray">{functionCategory(fn)}</Badge>
            <Tooltip label={safeFavorites.includes(fn) ? 'Remove favorite' : 'Add favorite'}>
              <ActionIcon variant="subtle" aria-label={`${safeFavorites.includes(fn) ? 'Unpin' : 'Pin'} ${fn}`} onClick={() => setFavorites(safeFavorites.includes(fn) ? safeFavorites.filter(value => value !== fn) : [...safeFavorites, fn].slice(-50))}>
                {safeFavorites.includes(fn) ? <IconStarFilled size={16} /> : <IconStar size={16} />}
              </ActionIcon>
            </Tooltip>
          </div>)}
          {!functionsQuery.isLoading && !functionsQuery.isError && !filteredFunctions.length ? <EmptyPanel title="No matching function" detail="Change your search/category, or pin a function to add it to Favorites." /> : null}
        </div>
      </div>
    </Paper>

    <Drawer opened={tryOpen && (!workspace || workspace.tab === 'functions')} onClose={() => { invalidate(); setTryOpen(false); }} title={`Configure & test · ${selectedFunction}`} position="right" size="xl">
      <Stack gap="md">
        <Text size="sm" c="dimmed">{functionSummary(selectedFunction)}</Text>
        <Text size="xs" c="dimmed">Use fictional samples. Inputs are sent to the TDM Nexus backend for preview. No source/target records are written by this page. A successful preview does not prove format compliance or referential integrity.</Text>
        {selectedFunction === 'AGE' ? <Text size="xs" c="dimmed">Try +5d or -5d on the sample date. For ambiguous dates such as 03/04/2026, choose the Date format explicitly. Invalid dates now fail preview instead of appearing unchanged.</Text> : null}
        {!available ? <Alert color="red">This function is unavailable. Close this panel and reload the catalog; no substitute function will be used.</Alert> : null}
        <div className={styles.parameters}>
          <Text fw={700} size="sm" mb="sm">Configuration</Text>
          {isLookupOptionsFunction(selectedFunction) ? <LookupOptionsBuilder functionName={selectedFunction} param1={draft.param1} param2={draft.param2} onParam1Change={param1 => updateDraft({ param1 })} onParam2Change={param2 => updateDraft({ param2 })} lookupReferences={lookupReferencesQuery.data || []} />
            : <SimpleGrid cols={{ base: 1, sm: 2 }}>{([1, 2] as const).filter(index => maskParamLabel(selectedFunction, index)).map(index => <ParamControl key={index} functionName={selectedFunction} index={index} value={index === 1 ? draft.param1 : draft.param2} scripts={scriptsQuery.data || []} valueLists={valueListsQuery.data || []} lookupReferences={lookupReferencesQuery.data || []} onChange={value => updateDraft(index === 1 ? { param1: value } : { param2: value })} />)}</SimpleGrid>}
          {!maskParamLabel(selectedFunction, 1) && !maskParamLabel(selectedFunction, 2) ? <Text size="sm" c="dimmed">No parameters required.</Text> : null}
          <TextInput mt="sm" label="Preview seed (optional)" description="Repeatability depends on the function, input and configuration. This seed is not copied into a policy." value={draft.seed} onChange={event => updateDraft({ seed: event.currentTarget.value })} {...technicalInputProps} />
        </div>
        <Group justify="space-between"><Text fw={700}>Fictional samples ({samples.length}/5)</Text><Button size="xs" variant="light" disabled={samples.length >= 5} onClick={() => { invalidate(); setSamples(current => [...current, { id: nextSample.current++, value: '', isNull: false }]); }}>Add sample</Button></Group>
        {samples.map((sample, index) => <Paper key={sample.id} withBorder p="sm">
          <Group justify="space-between" mb="xs"><Checkbox label={`Sample ${index + 1} is null`} checked={sample.isNull} onChange={event => updateSample(sample.id, { isNull: event.currentTarget.checked })} /><ActionIcon aria-label={`Remove sample ${index + 1}`} variant="subtle" disabled={samples.length === 1} onClick={() => { invalidate(); setSamples(current => current.filter(value => value.id !== sample.id)); }}><IconTrash size={15} /></ActionIcon></Group>
          <Textarea label={`Sample ${index + 1}`} description="Blank input tests an empty string. Use the checkbox to test null." autosize minRows={2} maxRows={8} disabled={sample.isNull} value={sample.value} error={!sample.isNull && sample.value.length > 10000 ? 'Maximum 10,000 characters per sample.' : undefined} onChange={event => updateSample(sample.id, { value: event.currentTarget.value })} {...technicalInputProps} />
        </Paper>)}
        {error ? <Alert color="red" title="Preview needs attention" withCloseButton onClose={() => setError(null)}>{error}</Alert> : null}
        <div className={styles.results} aria-live="polite">
          {outcomes.map((outcome, index) => <Paper withBorder p="sm" key={outcome.id}>
            <Group justify="space-between"><Text size="sm" fw={700}>Sample {index + 1} result</Text><Badge color={outcome.error ? 'red' : outcome.original === outcome.masked ? 'yellow' : 'blue'}>{outcome.error ? 'Failed' : outcome.original === outcome.masked ? 'Unchanged' : 'Changed'}</Badge></Group>
            {outcome.error ? <Text size="sm" c="red" mt="sm">{outcome.error}</Text> : <><PreviewResult original={outcome.original} masked={outcome.masked} /><Text size="xs" c="dimmed">{outcome.original == null ? 'Null input' : `${outcome.original.length} input characters`} → {outcome.masked == null ? 'null output' : `${outcome.masked.length} output characters`}</Text></>}
          </Paper>)}
          {!outcomes.length && !pending ? <Text size="sm" c="dimmed">Preview the current configuration to see results. Editing any setting clears earlier results.</Text> : null}
        </div>
        <Group justify="space-between" className={styles.actions}>
          <Button leftSection={<IconPlayerPlay size={16} />} loading={pending} disabled={!available || !can('policy.read') || tooLarge || !samples.length} onClick={() => void preview()}>Preview {samples.length} {samples.length === 1 ? 'sample' : 'samples'}</Button>
          {can('policy.manage') ? <Button variant="light" disabled={!success || pending || !available} onClick={() => { if (!success || !available) return; queryClient.setQueryData(studioHandoffKey, { functionName: draft.functionName, param1: draft.param1, param2: draft.param2 }); setTryOpen(false); if (workspace) workspace.navigate('policies'); else router.push('/masking'); }}>Use in policy</Button> : null}
        </Group>
      </Stack>
    </Drawer>
  </Container>;
}
