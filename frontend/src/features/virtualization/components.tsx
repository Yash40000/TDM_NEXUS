'use client';

import { useState } from 'react';
import {
  ActionIcon,
  Alert,
  Badge,
  Button,
  Drawer,
  Group,
  Loader,
  Modal,
  NumberInput,
  Paper,
  Progress,
  ScrollArea,
  Select,
  Stack,
  Text,
  TextInput,
  ThemeIcon,
  Tooltip
} from '@mantine/core';
import { IconCircleCheck, IconPlayerStop, IconSearch, IconX } from '@tabler/icons-react';

import type { DataSource } from '@/lib/types';
import { useVirtSchemas } from './hooks';
import { schemaNames } from './utils';
import type {
  VirtDocker,
  VirtEngineTest,
  VirtEnvironment,
  VirtOperation,
  VirtPool,
  VirtSnapshot,
  VirtTimeflow,
  VirtVdb,
  VirtZfs
} from './types';
import { formatBytes, formatWhen, opStatusColor } from './utils';

function Metric({ label, value, detail, tone }: { label: string; value: string | number; detail?: string; tone?: string }) {
  return (
    <Paper className="forge-card virt-metric" p="md">
      <Text size="xs" tt="uppercase" fw={800} c="dimmed">
        {label}
      </Text>
      <Text size="xl" fw={850} c={tone}>
        {value}
      </Text>
      {detail ? (
        <Text size="xs" c="dimmed">
          {detail}
        </Text>
      ) : null}
    </Paper>
  );
}

export function EngineHealth({
  pool,
  zfs,
  docker,
  onEngineTest,
  engineTesting,
  engineResult
}: {
  pool?: VirtPool;
  zfs?: VirtZfs;
  docker?: VirtDocker;
  onEngineTest: () => void;
  engineTesting: boolean;
  engineResult?: VirtEngineTest | null;
}) {
  const stored = Number(pool?.storedBytes || 0);
  const logical = Number(pool?.logicalBytes || 0);
  const dedup = pool?.dedupRatio ? Number(pool.dedupRatio).toFixed(1) : '1.0';
  const savedPct = logical > 0 ? Math.min(100, Math.round((1 - stored / logical) * 100)) : 0;
  const scopedStorage = pool?.physicalMetricsScope === 'ADMIN_ONLY';

  return (
    <Stack gap="sm">
      <div className="virt-health-grid">
        <Paper className="forge-card virt-metric" p="md">
          <Group justify="space-between" mb={4}>
            <Text size="xs" tt="uppercase" fw={800} c="dimmed">
              Storage pool
            </Text>
            <Group gap={6}>
              {scopedStorage ? <Badge variant="light" color="gray">Visible inventory</Badge> : <><Badge variant="light" color={pool?.encryptedAtRest ? 'green' : 'yellow'}>
                {pool?.encryptedAtRest ? 'AES-256-GCM' : 'unencrypted'}
              </Badge>
              <Badge variant="light" color="blue">
                {dedup}× dedup
              </Badge></>}
            </Group>
          </Group>
          <Text size="xl" fw={850}>
            {formatBytes(scopedStorage ? logical : stored)}
          </Text>
          <Text size="xs" c="dimmed">
            {scopedStorage ? 'Visible logical data. Physical storage metrics are restricted to administrators.' : <>stored for {formatBytes(logical)} logical · {savedPct}% saved</>}
          </Text>
          {!scopedStorage ? <Progress value={savedPct} size="sm" color="green" mt={8} /> : null}
        </Paper>

        <Paper className="forge-card virt-metric" p="md">
          <Group justify="space-between" mb={4}>
            <Text size="xs" tt="uppercase" fw={800} c="dimmed">
              ZFS engine
            </Text>
            <Badge variant="light" color={zfs?.available ? 'green' : 'gray'}>
              {zfs?.available ? (zfs.health || 'online') : 'unavailable'}
            </Badge>
          </Group>
          <Text size="xl" fw={850}>
            {zfs?.available && zfs.freeBytes != null ? formatBytes(zfs.freeBytes) : '—'}
          </Text>
          <Text size="xs" c="dimmed">
            {zfs?.available ? `free on ${zfs.pool || 'pool'} · ${zfs.engineHost || 'local'}` : 'ZFS host not reachable'}
          </Text>
        </Paper>

        <Paper className="forge-card virt-metric" p="md">
          <Group justify="space-between" mb={4}>
            <Text size="xs" tt="uppercase" fw={800} c="dimmed">
              Container engine
            </Text>
            <Badge variant="light" color={docker?.available ? 'green' : 'gray'}>
              {docker?.available ? 'online' : 'unavailable'}
            </Badge>
          </Group>
          <Text size="xl" fw={850}>
            {docker?.available ? 'Docker' : '—'}
          </Text>
          <Text size="xs" c="dimmed">
            {docker?.serverVersion ? `server ${docker.serverVersion}` : 'no container engine detected'}
          </Text>
        </Paper>

        <Metric label="Snapshots" value={pool?.snapshots ?? 0} detail={`${pool?.vdbs ?? 0} VDBs · ${pool?.timeflows ?? 0} timeflows`} />
      </div>

      <Group>
        <Button variant="light" loading={engineTesting} onClick={onEngineTest}>
          Test engine
        </Button>
        {engineResult ? (
          <Text size="sm" c={engineResult.ready ? 'green' : 'red'} fw={600}>
            {engineResult.ready ? 'Engine ready' : 'Engine not ready'} — {engineResult.message || engineResult.mode}
          </Text>
        ) : null}
      </Group>
      {engineResult?.checks?.length ? (
        <Paper className="forge-card" p="sm">
          <Stack gap={4}>
            {engineResult.checks.map((check) => (
              <Group key={check.name} gap={8} wrap="nowrap">
                <ThemeIcon size={18} variant="light" color={check.ok ? 'green' : check.required ? 'red' : 'yellow'}>
                  {check.ok ? <IconCircleCheck size={12} /> : <IconX size={12} />}
                </ThemeIcon>
                <Text size="xs" fw={650}>
                  {check.name}
                </Text>
                <Text size="xs" c="dimmed" className="virt-mono">
                  {check.detail}
                </Text>
              </Group>
            ))}
          </Stack>
        </Paper>
      ) : null}
    </Stack>
  );
}

export function ActivityPanel({ operations, canCancel, onCancel }: { operations: VirtOperation[]; canCancel: boolean; onCancel: (id: string) => void }) {
  if (!operations.length) {
    return (
      <Paper className="forge-card" p="md">
        <Text size="sm" c="dimmed">
          No recent operations. Capturing a snapshot or provisioning a VDB will appear here with live progress.
        </Text>
      </Paper>
    );
  }
  return (
    <Stack gap="xs">
      {operations.slice(0, 8).map((op) => {
        const running = op.status === 'RUNNING';
        const done = op.stages.filter((stage) => stage.status === 'DONE').length;
        const pct = op.stages.length ? Math.round((done / op.stages.length) * 100) : running ? 15 : 100;
        return (
          <Paper key={op.id} className="forge-card virt-op" p="sm">
            <Group justify="space-between" wrap="nowrap" mb={6}>
              <Group gap={8} wrap="nowrap">
                {running ? <Loader size="xs" /> : null}
                <Badge size="sm" variant="light" color={opStatusColor(op.status)}>
                  {op.kind}
                </Badge>
                <Text size="sm" fw={700}>
                  {op.label}
                </Text>
              </Group>
              <Group gap={6} wrap="nowrap">
                <Text size="xs" c="dimmed">
                  {op.message}
                </Text>
                {running && canCancel ? (
                  <Tooltip label="Cancel">
                    <ActionIcon size="sm" variant="subtle" color="red" onClick={() => canCancel && onCancel(op.id)}>
                      <IconPlayerStop size={14} />
                    </ActionIcon>
                  </Tooltip>
                ) : null}
              </Group>
            </Group>
            <Progress value={pct} size="sm" color={opStatusColor(op.status)} striped={running} animated={running} />
            {op.error ? (
              <Text size="xs" c="red" mt={6}>
                {op.error}
              </Text>
            ) : null}
            {op.stages.length ? (
              <Group gap={4} mt={6}>
                {op.stages.map((stage, index) => (
                  <Badge
                    key={`${op.id}-${index}`}
                    size="xs"
                    variant="light"
                    color={stage.status === 'DONE' ? 'green' : stage.status === 'RUNNING' ? 'blue' : stage.status === 'FAILED' ? 'red' : 'gray'}
                  >
                    {stage.name}
                  </Badge>
                ))}
              </Group>
            ) : null}
          </Paper>
        );
      })}
    </Stack>
  );
}

type BrowseItem = { value: string; label: string; detail?: string };

export function BrowseModal({
  opened,
  onClose,
  title,
  items,
  onPick,
  loading,
  emptyText
}: {
  opened: boolean;
  onClose: () => void;
  title: string;
  items: BrowseItem[];
  onPick: (value: string) => void;
  loading?: boolean;
  emptyText?: string;
}) {
  const [query, setQuery] = useState('');
  const close = () => {
    setQuery('');
    onClose();
  };
  const clean = query.trim().toLowerCase();
  const filtered = clean
    ? items.filter((item) => `${item.label} ${item.detail || ''}`.toLowerCase().includes(clean))
    : items;
  return (
    <Modal opened={opened} onClose={close} title={title} size="md" scrollAreaComponent={ScrollArea.Autosize}>
      <Stack gap="xs">
        <TextInput
          leftSection={<IconSearch size={15} />}
          placeholder="Search…"
          value={query}
          onChange={(event) => setQuery(event.currentTarget.value)}
          data-autofocus
        />
        {loading ? (
          <Group gap={8} py="sm">
            <Loader size="xs" />
            <Text size="sm" c="dimmed">
              Loading…
            </Text>
          </Group>
        ) : filtered.length ? (
          <div className="virt-browse-list">
            {filtered.map((item) => (
              <button
                key={item.value}
                type="button"
                className="virt-browse-row"
                onClick={() => {
                  onPick(item.value);
                  close();
                }}
              >
                <Text size="sm" fw={650}>
                  {item.label}
                </Text>
                {item.detail ? (
                  <Text size="xs" c="dimmed" className="virt-mono">
                    {item.detail}
                  </Text>
                ) : null}
              </button>
            ))}
          </div>
        ) : (
          <Text size="sm" c="dimmed" py="sm">
            {emptyText || 'No matches.'}
          </Text>
        )}
      </Stack>
    </Modal>
  );
}

export function CaptureDrawer({
  opened,
  onClose,
  dataSources,
  zfs,
  onSubmit,
  submitting
}: {
  opened: boolean;
  onClose: () => void;
  dataSources: DataSource[];
  zfs?: VirtZfs;
  onSubmit: (body: { dataSourceId: number; schemaName?: string; name?: string; note?: string; provider?: string }) => void;
  submitting: boolean;
}) {
  const [dataSourceId, setDataSourceId] = useState<string | null>(null);
  const [schemaName, setSchemaName] = useState('');
  const [name, setName] = useState('');
  const [note, setNote] = useState('');
  const [provider, setProvider] = useState('POOL');
  const [sourceBrowse, setSourceBrowse] = useState(false);
  const [schemaBrowse, setSchemaBrowse] = useState(false);

  const schemasQuery = useVirtSchemas(dataSourceId ? Number(dataSourceId) : null);
  const selectedSource = dataSources.find((source) => String(source.id) === dataSourceId) || null;
  const selectedKind = (selectedSource?.kind || '').toLowerCase();
  const selectedUrl = (selectedSource?.jdbcUrl || '').toLowerCase();
  const isDb2Zos = selectedKind.includes('db2zos') || selectedKind.includes('db2_zos') || selectedKind.includes('z/os');
  const isPostgres = selectedKind.includes('postgres') || selectedUrl.startsWith('jdbc:postgresql:');
  const isOracle = selectedKind.includes('oracle') || selectedUrl.startsWith('jdbc:oracle:');
  const providerOptions = [
    { value: 'POOL', label: 'Storage pool (portable logical VDB)' },
    { value: 'ZFS', label: isDb2Zos ? 'ZFS manifest clone + isolated Db2 runtime' : isOracle ? 'ZFS logical manifest + Oracle runtime (not RMAN)' : 'ZFS copy-on-write' },
    ...(isPostgres ? [{ value: 'CONTAINER', label: 'Container image' }] : [])
  ];

  const submit = () => {
    if (!dataSourceId) return;
    onSubmit({
      dataSourceId: Number(dataSourceId),
      schemaName: isPostgres && provider === 'ZFS' ? undefined : schemaName.trim() || undefined,
      name: name.trim() || undefined,
      note: note.trim() || undefined,
      provider
    });
  };

  return (
    <Drawer opened={opened} onClose={onClose} position="right" size="md" title="Capture snapshot">
      <Stack gap="md">
        <Text size="sm" c="dimmed">
          Capture a source snapshot. Logical providers read selected tables and deduplicate stored row chunks; this does not eliminate source scans.
        </Text>
        <TextInput
          label="Source database"
          placeholder="Browse to pick a data source"
          value={selectedSource ? `${selectedSource.name} (${selectedSource.kind || 'db'})` : ''}
          readOnly
          onClick={() => setSourceBrowse(true)}
          rightSection={
            <Tooltip label="Browse data sources">
              <ActionIcon variant="subtle" onClick={() => setSourceBrowse(true)} aria-label="Browse data sources">
                <IconSearch size={16} />
              </ActionIcon>
            </Tooltip>
          }
          styles={{ input: { cursor: 'pointer' } }}
        />
        <TextInput
          label="Schema"
          disabled={isPostgres && provider === 'ZFS'}
          description="Optional — blank captures the whole database"
          placeholder="public"
          value={schemaName}
          onChange={(event) => setSchemaName(event.currentTarget.value)}
          rightSection={
            <Tooltip label={dataSourceId ? 'Browse schemas' : 'Pick a source first'}>
              <ActionIcon
                variant="subtle"
                disabled={!dataSourceId || (isPostgres && provider === 'ZFS')}
                onClick={() => setSchemaBrowse(true)}
                aria-label="Browse schemas"
              >
                <IconSearch size={16} />
              </ActionIcon>
            </Tooltip>
          }
        />
        <TextInput label="Snapshot name" placeholder="auto-generated if blank" value={name} onChange={(event) => setName(event.currentTarget.value)} />
        <TextInput label="Note" placeholder="e.g. before Q3 load" value={note} onChange={(event) => setNote(event.currentTarget.value)} />
        <Select
          label="Provider"
          description="Choose the physical storage path used for this snapshot."
          data={providerOptions}
          value={provider}
          onChange={(value) => setProvider(value || 'POOL')}
        />
        {provider === 'ZFS' ? (
          <Alert color={zfs?.available ? 'green' : 'yellow'} title={zfs?.available ? 'ZFS engine ready' : 'ZFS engine required'}>
            {zfs?.available
              ? isOracle ? 'This Oracle path captures tables through JDBC and materializes them into an Oracle runtime. It is not a physical Oracle backup or native database clone.' : `Snapshots and writable clones use block-level copy-on-write on ${zfs.pool || 'the configured ZFS pool'}.`
              : 'Configure a Linux OpenZFS engine over SSH and run Test engine first. This path does not fall back to H2.'}
          </Alert>
        ) : null}
        {provider === 'POOL' ? (
          <Text size="xs" c="dimmed">
            Logical chunk-store snapshots are portable and deduplicated, but they are not storage-level copy-on-write clones.
          </Text>
        ) : null}
        {isPostgres && provider === 'ZFS' ? <Alert color="yellow" title="Experimental PostgreSQL 17 physical recovery">
          {zfs?.postgresNativeEnabled ? 'Enabled for the configured lab. ' : 'Disabled until a dedicated Linux/ZFS lab is qualified. '}
          Captures the whole cluster, not just the selected schema. Full backups are checksum/WAL verified;
          writable clones, clean bookmarks and staged refresh/rewind retain previous branches.
          Timestamp PITR, remote NFS, native incremental capture and automatic retirement are not available on this path.
        </Alert> : null}
        {isOracle ? <Alert color="blue" title="Looking for native Oracle recovery?">Use the Oracle native tab to inspect readiness and prepare an RMAN staging plan. Native execution remains unavailable until the recovery adapter is qualified.</Alert> : null}
        {isDb2Zos ? (
          <Alert color="indigo" title="Db2 for z/OS virtualization path">
            TDM Nexus captures a read-only, schema-aware logical baseline over JDBC. POOL can materialize it into a registered target;
            ZFS thin-clones the governed manifest and starts an isolated writable Db2-compatible test runtime. Neither option claims
            to clone production z/OS DASD or alter the source subsystem.
          </Alert>
        ) : null}
        <Group justify="flex-end">
          <Button variant="default" onClick={onClose}>
            Cancel
          </Button>
          <Button onClick={submit} loading={submitting} disabled={!dataSourceId || (provider === 'ZFS' && (!zfs?.available || (isPostgres && !zfs?.postgresNativeEnabled)))}>
            Capture
          </Button>
        </Group>
      </Stack>

      <BrowseModal
        opened={sourceBrowse}
        onClose={() => setSourceBrowse(false)}
        title="Select source database"
        items={dataSources.map((source) => ({
          value: String(source.id),
          label: source.name,
          detail: `${source.kind || 'db'} · ${source.jdbcUrl || ''}`
        }))}
        onPick={(value) => {
          setDataSourceId(value);
          setSchemaName('');
          const source = dataSources.find((candidate) => String(candidate.id) === value);
          const sourceKind = (source?.kind || '').toLowerCase();
          const sourceUrl = (source?.jdbcUrl || '').toLowerCase();
          const postgres = sourceKind.includes('postgres') || sourceUrl.startsWith('jdbc:postgresql:');
          if (!postgres && provider === 'CONTAINER') setProvider('POOL');
        }}
        emptyText="No data sources found."
      />
      <BrowseModal
        opened={schemaBrowse}
        onClose={() => setSchemaBrowse(false)}
        title="Select schema"
        items={schemaNames(schemasQuery.data).map((schema) => ({ value: schema, label: schema }))}
        onPick={(value) => setSchemaName(value)}
        loading={schemasQuery.isFetching}
        emptyText="No schemas found for this source."
      />
    </Drawer>
  );
}

export function ProvisionDrawer({
  opened,
  onClose,
  snapshot,
  dataSources,
  environments,
  onSubmit,
  submitting
}: {
  opened: boolean;
  onClose: () => void;
  snapshot: VirtSnapshot | null;
  dataSources: DataSource[];
  environments: VirtEnvironment[];
  onSubmit: (body: { snapshotId: number; name?: string; targetDataSourceId?: number | null; pointInTime?: string | null; environmentId?: number | null }) => void;
  submitting: boolean;
}) {
  const [name, setName] = useState('');
  const [targetDataSourceId, setTargetDataSourceId] = useState<string | null>(null);
  const [environmentId, setEnvironmentId] = useState<string | null>(null);
  const [pointInTime, setPointInTime] = useState('');
  const [targetBrowse, setTargetBrowse] = useState(false);

  const selectedTarget = dataSources.find((source) => String(source.id) === targetDataSourceId) || null;
  const snapshotSource = dataSources.find((source) => source.id === snapshot?.sourceId) || null;
  const snapshotKind = (snapshotSource?.kind || '').toLowerCase();
  const isDb2ZosSnapshot = snapshotKind.includes('db2zos') || snapshotKind.includes('db2_zos') || snapshotKind.includes('z/os');
  const isPhysicalPostgres = snapshot?.provider === 'ZFS' && (snapshotKind.includes('postgres') || snapshot?.manifestHash?.startsWith('PG17:'));

  const canSubmit = Boolean(snapshot) && name.trim().length > 0;
  const submit = () => {
    if (!snapshot || !name.trim()) return;
    onSubmit({
      snapshotId: snapshot.id,
      name: name.trim(),
      targetDataSourceId: !isPhysicalPostgres && targetDataSourceId ? Number(targetDataSourceId) : null,
      environmentId: !isPhysicalPostgres && environmentId ? Number(environmentId) : null,
      pointInTime: isPhysicalPostgres ? null : pointInTime.trim() || null
    });
  };

  return (
    <Drawer opened={opened} onClose={onClose} position="right" size="md" title="Provision virtual database">
      <Stack gap="md">
        {snapshot ? (
          <Alert color={isDb2ZosSnapshot ? 'indigo' : 'blue'} variant="light">
            {isDb2ZosSnapshot ? (
              <>
                Provision from <b>{snapshot.name}</b> into an isolated writable Db2-compatible runtime. The governed snapshot and ZFS
                manifest are shared; table rows are materialized and verified before the VDB becomes ready.
              </>
            ) : (
              <>
                Provision from <b>{snapshot.name}</b>. Physical providers share storage blocks; logical providers materialize the
                governed snapshot into the selected target.
              </>
            )}
          </Alert>
        ) : null}
        <TextInput
          label="VDB name"
          withAsterisk
          placeholder="e.g. sales-uat-1"
          value={name}
          onChange={(event) => setName(event.currentTarget.value)}
        />
        {isPhysicalPostgres ? <Alert color="yellow" title="Verified snapshot only">
          The database starts on the dedicated engine. Legacy snapshots must be recaptured. Recovery to an arbitrary
          timestamp and remote NFS mounting are blocked until WAL coverage and storage behavior are qualified.
        </Alert> : null}
        <TextInput
          label="Target data source"
          description="Optional — where the clone is mounted/registered"
          placeholder="Default target — browse to pick"
          value={selectedTarget ? `${selectedTarget.name} (${selectedTarget.kind || 'db'})` : ''}
          readOnly
          disabled={Boolean(isPhysicalPostgres) || (isDb2ZosSnapshot && snapshot?.provider === 'ZFS')}
          onClick={() => setTargetBrowse(true)}
          styles={{ input: { cursor: 'pointer' } }}
          rightSectionWidth={targetDataSourceId ? 58 : 34}
          rightSection={
            <Group gap={2} wrap="nowrap">
              {targetDataSourceId ? (
                <Tooltip label="Clear">
                  <ActionIcon variant="subtle" color="gray" onClick={() => setTargetDataSourceId(null)} aria-label="Clear target">
                    <IconX size={14} />
                  </ActionIcon>
                </Tooltip>
              ) : null}
              <Tooltip label="Browse data sources">
                <ActionIcon variant="subtle" onClick={() => setTargetBrowse(true)} aria-label="Browse target data sources">
                  <IconSearch size={16} />
                </ActionIcon>
              </Tooltip>
            </Group>
          }
        />
        <Select
          label="Target environment"
          description={isDb2ZosSnapshot ? 'Not used for a materialized Db2 z/OS logical snapshot' : 'ZFS snapshots only — SSH host that mounts the clone'}
          placeholder="None"
          data={environments.map((env) => ({ value: String(env.id), label: `${env.name} (${env.host})` }))}
          value={environmentId}
          onChange={setEnvironmentId}
          clearable
          disabled={isDb2ZosSnapshot || Boolean(isPhysicalPostgres)}
        />
        <TextInput
          label="Point in time"
          description="Optional — requires a ZFS snapshot with LogSync enabled"
          placeholder="2026-07-12T10:00:00Z"
          value={pointInTime}
          onChange={(event) => setPointInTime(event.currentTarget.value)}
          disabled={isDb2ZosSnapshot || Boolean(isPhysicalPostgres)}
        />
        <Group justify="flex-end">
          <Button variant="default" onClick={onClose}>
            Cancel
          </Button>
          <Button onClick={submit} loading={submitting} disabled={!canSubmit}>
            Provision
          </Button>
        </Group>
      </Stack>

      <BrowseModal
        opened={targetBrowse}
        onClose={() => setTargetBrowse(false)}
        title="Select target data source"
        items={dataSources.map((source) => ({
          value: String(source.id),
          label: source.name,
          detail: `${source.kind || 'db'} · ${source.jdbcUrl || ''}`
        }))}
        onPick={(value) => setTargetDataSourceId(value)}
        emptyText="No data sources found."
      />
    </Drawer>
  );
}

export function SnapshotPickerModal({
  opened,
  onClose,
  title,
  description,
  snapshots,
  onPick,
  submitting,
  emptyHint
}: {
  opened: boolean;
  onClose: () => void;
  title: string;
  description: string;
  snapshots: VirtSnapshot[];
  onPick: (snapshotId: number) => void;
  submitting: boolean;
  emptyHint?: string;
}) {
  const [selected, setSelected] = useState<string | null>(null);
  const hasSnapshots = snapshots.length > 0;
  return (
    <Modal opened={opened} onClose={onClose} title={title} size="md">
      <Stack gap="sm">
        <Text size="sm" c="dimmed">
          {description}
        </Text>
        {hasSnapshots ? (
          <Select
            label="Snapshot"
            placeholder="Pick a snapshot"
            data={snapshots.map((snapshot) => ({ value: String(snapshot.id), label: `${snapshot.name} · ${formatWhen(snapshot.createdAt)}` }))}
            value={selected}
            onChange={setSelected}
            searchable
          />
        ) : (
          <Alert color="yellow" variant="light" title="No eligible snapshots">
            {emptyHint || 'There are no snapshots you can use here yet.'}
          </Alert>
        )}
        <Group justify="flex-end">
          <Button variant="default" onClick={onClose}>
            {hasSnapshots ? 'Cancel' : 'Close'}
          </Button>
          {hasSnapshots ? (
            <Button onClick={() => selected && onPick(Number(selected))} loading={submitting} disabled={!selected}>
              Confirm
            </Button>
          ) : null}
        </Group>
      </Stack>
    </Modal>
  );
}

export function EnvironmentDrawer({
  opened,
  onClose,
  onSubmit,
  submitting
}: {
  opened: boolean;
  onClose: () => void;
  onSubmit: (body: Partial<VirtEnvironment>) => void;
  submitting: boolean;
}) {
  const [name, setName] = useState('');
  const [host, setHost] = useState('');
  const [sshUser, setSshUser] = useState('root');
  const [sshPort, setSshPort] = useState<number | string>(22);
  const [mountBase, setMountBase] = useState('/mnt/forgetdm');

  const submit = () =>
    onSubmit({ name: name.trim(), host: host.trim(), sshUser: sshUser.trim(), sshPort: Number(sshPort) || 22, mountBase: mountBase.trim() });

  return (
    <Drawer opened={opened} onClose={onClose} position="right" size="md" title="Add target environment">
      <Stack gap="md">
        <Text size="sm" c="dimmed">
          An SSH-reachable Linux host that mounts NFS-exported clones and runs VDBs.
        </Text>
        <TextInput label="Name" placeholder="uat-host-1" value={name} onChange={(event) => setName(event.currentTarget.value)} />
        <TextInput label="Host" placeholder="10.0.0.21" value={host} onChange={(event) => setHost(event.currentTarget.value)} />
        <Group grow>
          <TextInput label="SSH user" value={sshUser} onChange={(event) => setSshUser(event.currentTarget.value)} />
          <NumberInput label="SSH port" value={sshPort} onChange={setSshPort} min={1} max={65535} />
        </Group>
        <TextInput label="Mount base" value={mountBase} onChange={(event) => setMountBase(event.currentTarget.value)} />
        <Group justify="flex-end">
          <Button variant="default" onClick={onClose}>
            Cancel
          </Button>
          <Button onClick={submit} loading={submitting} disabled={!name.trim() || !host.trim()}>
            Add environment
          </Button>
        </Group>
      </Stack>
    </Drawer>
  );
}

export function TimeflowTimeline({
  timeflows,
  snapshots,
  vdbs
}: {
  timeflows: VirtTimeflow[];
  snapshots: VirtSnapshot[];
  vdbs: VirtVdb[];
}) {
  if (!timeflows.length) {
    return (
      <Paper className="forge-card" p="xl">
        <Text c="dimmed" ta="center">
          No timeflows yet. Capture a snapshot to start a source timeline, then provision a VDB to branch from it.
        </Text>
      </Paper>
    );
  }
  const vdbById = new Map(vdbs.map((vdb) => [vdb.id, vdb]));
  return (
    <div className="virt-timeflow-grid">
      {timeflows.map((flow) => {
        const flowSnaps = snapshots
          .filter((snapshot) => snapshot.timeflowId === flow.id)
          .sort((a, b) => String(a.createdAt || '').localeCompare(String(b.createdAt || '')));
        const isVdb = flow.containerType === 'VDB';
        const currentSnapId = isVdb && flow.vdbId != null ? vdbById.get(flow.vdbId)?.currentSnapshotId : null;
        return (
          <Paper key={flow.id} className="forge-card virt-timeflow" p="md">
            <Group justify="space-between" mb="sm">
              <div>
                <Text fw={800}>{flow.name}</Text>
                <Text size="xs" c="dimmed">
                  {flow.schemaName || '—'}
                </Text>
              </div>
              <Badge variant="light" color={isVdb ? 'grape' : 'blue'}>
                {flow.containerType}
              </Badge>
            </Group>
            <div className="virt-timeline">
              {flowSnaps.length ? (
                flowSnaps.map((snapshot) => (
                  <div key={snapshot.id} className={`virt-timeline-row ${snapshot.id === currentSnapId ? 'is-current' : ''}`}>
                    <span className="virt-timeline-dot" />
                    <div className="virt-timeline-body">
                      <Group gap={6} wrap="nowrap">
                        <Text size="sm" fw={650}>
                          {snapshot.name}
                        </Text>
                        {snapshot.id === currentSnapId ? (
                          <Badge size="xs" variant="light" color="grape">
                            current
                          </Badge>
                        ) : null}
                      </Group>
                      <Text size="xs" c="dimmed">
                        {formatWhen(snapshot.createdAt)} · {formatBytes(snapshot.storedBytes)} stored
                      </Text>
                    </div>
                  </div>
                ))
              ) : (
                <Text size="xs" c="dimmed">
                  No snapshots on this timeline yet.
                </Text>
              )}
            </div>
          </Paper>
        );
      })}
    </div>
  );
}
