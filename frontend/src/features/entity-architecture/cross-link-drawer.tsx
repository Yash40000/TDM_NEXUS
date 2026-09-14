'use client';

import { useEffect, useMemo, useState } from 'react';
import {
  ActionIcon,
  Alert,
  Badge,
  Button,
  Divider,
  Drawer,
  Group,
  Select,
  Stack,
  Text,
  Tooltip
} from '@mantine/core';
import { notifications } from '@mantine/notifications';
import { IconArrowRight, IconInfoCircle, IconLink, IconTrash } from '@tabler/icons-react';
import { useQuery } from '@tanstack/react-query';

import { fetchColumns } from '@/features/synthetic/hooks';
import { keys } from '@/lib/keys';
import { ArchitectureSearchChoice } from './architecture-search-choice';
import type { CrossDatabaseLink, CrossDatabaseLinkKind, LoadedApplication } from './types';

type Props = {
  opened: boolean;
  applications: LoadedApplication[];
  links: CrossDatabaseLink[];
  onClose: () => void;
  onChange: (links: CrossDatabaseLink[]) => void;
};

const LINK_KINDS: Array<{ value: CrossDatabaseLinkKind; label: string }> = [
  { value: 'PARENT_CHILD', label: 'Parent to child' },
  { value: 'SAME_AS', label: 'Same business identity' },
  { value: 'REFERENCE', label: 'Cross-system reference' }
];

export function CrossLinkDrawer({ opened, applications, links, onClose, onChange }: Props) {
  const [parentSliceId, setParentSliceId] = useState('');
  const [parentTable, setParentTable] = useState('');
  const [parentColumn, setParentColumn] = useState('');
  const [childSliceId, setChildSliceId] = useState('');
  const [childTable, setChildTable] = useState('');
  const [childColumn, setChildColumn] = useState('');
  const [kind, setKind] = useState<CrossDatabaseLinkKind>('PARENT_CHILD');

  useEffect(() => {
    if (!opened) return;
    setParentSliceId((current) => applications.some((item) => item.id === current) ? current : applications[0]?.id || '');
    setChildSliceId((current) => applications.some((item) => item.id === current)
      ? current
      : applications[1]?.id || applications[0]?.id || '');
  }, [applications, opened]);

  const parentApplication = applications.find((item) => item.id === parentSliceId);
  const childApplication = applications.find((item) => item.id === childSliceId);
  const parentColumns = useQuery({
    queryKey: keys.dataSources.columns(parentApplication?.dataSourceId || 0, parentTable, parentApplication?.schema || ''),
    enabled: Boolean(parentApplication && parentTable),
    queryFn: () => fetchColumns(parentApplication!.dataSourceId, parentApplication!.schema, parentTable)
  });
  const childColumns = useQuery({
    queryKey: keys.dataSources.columns(childApplication?.dataSourceId || 0, childTable, childApplication?.schema || ''),
    enabled: Boolean(childApplication && childTable),
    queryFn: () => fetchColumns(childApplication!.dataSourceId, childApplication!.schema, childTable)
  });

  const applicationOptions = applications.map((application) => ({
    value: application.id,
    label: application.label,
    description: `${application.dataSourceName} · ${application.schema}`,
    keywords: `${application.dataSourceName} ${application.schema}`
  }));
  const parentTableOptions = (parentApplication?.tables || []).map((value) => ({
    value,
    label: value,
    description: parentApplication ? `${parentApplication.dataSourceName} · ${parentApplication.schema}` : undefined
  }));
  const childTableOptions = (childApplication?.tables || []).map((value) => ({
    value,
    label: value,
    description: childApplication ? `${childApplication.dataSourceName} · ${childApplication.schema}` : undefined
  }));
  const parentColumnOptions = useMemo(() => (parentColumns.data || []).map((column) => ({
    value: column.column,
    label: column.column,
    description: column.type || undefined,
    keywords: column.type || undefined
  })), [parentColumns.data]);
  const childColumnOptions = useMemo(() => (childColumns.data || []).map((column) => ({
    value: column.column,
    label: column.column,
    description: column.type || undefined,
    keywords: column.type || undefined
  })), [childColumns.data]);

  const ready = Boolean(
    parentApplication && childApplication
    && parentTable && parentColumn && childTable && childColumn
    && (parentSliceId !== childSliceId || normalize(parentTable) !== normalize(childTable))
  );

  const addLink = () => {
    if (!ready) return;
    const duplicate = links.some((link) =>
      link.source !== 'DB_CATALOG'
      &&
      link.parentSliceId === parentSliceId
      && normalize(link.parentTable) === normalize(parentTable)
      && normalize(link.parentColumn) === normalize(parentColumn)
      && link.childSliceId === childSliceId
      && normalize(link.childTable) === normalize(childTable)
      && normalize(link.childColumn) === normalize(childColumn)
    );
    if (duplicate) {
      notifications.show({ color: 'yellow', title: 'Link already exists', message: 'This exact cross-database relationship is already on the canvas.' });
      return;
    }
    const next: CrossDatabaseLink = {
      id: globalThis.crypto?.randomUUID?.() || `cross-${Date.now()}`,
      parentSliceId,
      parentTable,
      parentColumn,
      childSliceId,
      childTable,
      childColumn,
      kind,
      source: 'TOOL_DEFINED',
      preference: 'AUTO',
      q1: true,
      q2: true,
      enabled: true
    };
    onChange([...links, next]);
    setChildTable('');
    setChildColumn('');
  };

  return (
    <Drawer opened={opened} onClose={onClose} position="right" size="xl" title="Governed relationships">
      <Stack gap="lg">
        <Alert icon={<IconInfoCircle size={17} />} color="blue" variant="light">
          Define the authoritative relationship between selected tables. These links drive canvas tracing and are retained as business-entity relationship evidence.
        </Alert>

        <div className="entity-architecture-link-builder">
          <Text fw={760} mb="sm">Source endpoint</Text>
          <Group grow align="start">
            <ArchitectureSearchChoice
              label="Application"
              options={applicationOptions}
              value={parentSliceId}
              modalTitle="Choose source application"
              searchPlaceholder="Search applications, databases, or schemas"
              emptyMessage="No source applications match your search."
              onChange={(value) => {
                setParentSliceId(value || '');
                setParentTable('');
                setParentColumn('');
              }}
            />
            <ArchitectureSearchChoice
              label="Table"
              options={parentTableOptions}
              value={parentTable || null}
              disabled={!parentApplication}
              modalTitle="Choose source table"
              searchPlaceholder="Search source tables"
              emptyMessage="No source tables match your search."
              onChange={(value) => {
                setParentTable(value || '');
                setParentColumn('');
              }}
            />
            <ArchitectureSearchChoice
              label="Source column"
              options={parentColumnOptions}
              value={parentColumn || null}
              disabled={!parentTable || parentColumns.isLoading}
              placeholder={parentColumns.isLoading ? 'Loading columns...' : 'Select column'}
              modalTitle="Choose source column"
              searchPlaceholder="Search source columns or data types"
              emptyMessage="No source columns match your search."
              onChange={(value) => setParentColumn(value || '')}
            />
          </Group>

          <div className="entity-architecture-link-direction" aria-hidden="true">
            <IconArrowRight size={18} />
          </div>

          <Text fw={760} mb="sm">Related endpoint</Text>
          <Group grow align="start">
            <ArchitectureSearchChoice
              label="Application"
              options={applicationOptions}
              value={childSliceId}
              modalTitle="Choose related application"
              searchPlaceholder="Search applications, databases, or schemas"
              emptyMessage="No related applications match your search."
              onChange={(value) => {
                setChildSliceId(value || '');
                setChildTable('');
                setChildColumn('');
              }}
            />
            <ArchitectureSearchChoice
              label="Table"
              options={childTableOptions}
              value={childTable || null}
              disabled={!childApplication}
              modalTitle="Choose related table"
              searchPlaceholder="Search related tables"
              emptyMessage="No related tables match your search."
              onChange={(value) => {
                setChildTable(value || '');
                setChildColumn('');
              }}
            />
            <ArchitectureSearchChoice
              label="Related column"
              options={childColumnOptions}
              value={childColumn || null}
              disabled={!childTable || childColumns.isLoading}
              placeholder={childColumns.isLoading ? 'Loading columns...' : 'Select column'}
              modalTitle="Choose related column"
              searchPlaceholder="Search related columns or data types"
              emptyMessage="No related columns match your search."
              onChange={(value) => setChildColumn(value || '')}
            />
          </Group>

          <Group justify="space-between" align="end" mt="md">
            <Select
              className="entity-architecture-link-kind"
              label="Relationship meaning"
              data={LINK_KINDS}
              value={kind}
              searchable
              allowDeselect={false}
              nothingFoundMessage="No relationship meanings match your search"
              onChange={(value) => setKind((value as CrossDatabaseLinkKind) || 'PARENT_CHILD')}
            />
            <Button leftSection={<IconLink size={16} />} disabled={!ready} onClick={addLink}>Add relationship</Button>
          </Group>
          {parentSliceId && childSliceId && parentSliceId === childSliceId && normalize(parentTable) === normalize(childTable) ? (
            <Text c="red" size="xs" mt="xs">Choose two different tables. Relationships can use any columns and may stay inside one application or cross applications.</Text>
          ) : null}
        </div>

        <Divider label={`Relationships on canvas (${links.length})`} labelPosition="left" />
        {links.length ? (
          <Stack gap="xs">
            {links.map((link) => {
              const parent = applications.find((item) => item.id === link.parentSliceId);
              const child = applications.find((item) => item.id === link.childSliceId);
              return (
                <div className="entity-architecture-link-row" key={link.id}>
                  <div className="entity-architecture-link-endpoint">
                    <Text fw={700} size="sm">{parent?.label || 'Missing application'}</Text>
                    <Text c="dimmed" size="xs">{link.parentTable}.{link.parentColumn}</Text>
                  </div>
                  <div className="entity-architecture-link-middle">
                    <Badge variant="light" color="teal">{linkKindLabel(link.kind)}</Badge>
                    <IconArrowRight size={16} />
                  </div>
                  <div className="entity-architecture-link-endpoint">
                    <Text fw={700} size="sm">{child?.label || 'Missing application'}</Text>
                    <Text c="dimmed" size="xs">{link.childTable}.{link.childColumn}</Text>
                  </div>
                  <div className="entity-architecture-link-policy">
                    <Select
                      size="xs"
                      aria-label={`Relationship source for ${link.parentTable} to ${link.childTable}`}
                      searchable
                      data={[
                        { value: 'AUTO', label: 'Automatic source' },
                        { value: link.source === 'DB_CATALOG' ? 'DB' : 'TOOL', label: link.source === 'DB_CATALOG' ? 'Database catalog' : 'Tool-defined' },
                        { value: 'NONE', label: 'Use none' }
                      ]}
                      value={link.preference || 'AUTO'}
                      allowDeselect={false}
                      nothingFoundMessage="No relationship sources match your search"
                      onChange={(value) => onChange(links.map((item) => item.id === link.id ? {
                        ...item,
                        preference: (value || 'AUTO') as CrossDatabaseLink['preference'],
                        enabled: value !== 'NONE'
                      } : item))}
                    />
                    <Group gap={4} wrap="nowrap">
                      <Button size="compact-xs" variant={link.q1 !== false && link.enabled !== false ? 'filled' : 'default'} disabled={link.enabled === false || link.preference === 'NONE'} onClick={() => onChange(links.map((item) => item.id === link.id ? { ...item, q1: item.q1 === false } : item))}>Q1</Button>
                      <Button size="compact-xs" color="green" variant={link.q2 !== false && link.enabled !== false ? 'filled' : 'default'} disabled={link.enabled === false || link.preference === 'NONE'} onClick={() => onChange(links.map((item) => item.id === link.id ? { ...item, q2: item.q2 === false } : item))}>Q2</Button>
                    </Group>
                  </div>
                  <Tooltip label={link.source === 'DB_CATALOG' ? 'Reset catalog relationship choices' : 'Remove relationship'}>
                    <ActionIcon color="red" variant="subtle" aria-label="Remove cross-database relationship" onClick={() => onChange(links.filter((item) => item.id !== link.id))}>
                      <IconTrash size={16} />
                    </ActionIcon>
                  </Tooltip>
                </div>
              );
            })}
          </Stack>
        ) : (
          <Text c="dimmed" size="sm">No cross-database relationships have been defined.</Text>
        )}

        <Group justify="flex-end">
          <Button variant="default" onClick={onClose}>Close</Button>
        </Group>
      </Stack>
    </Drawer>
  );
}

function normalize(value: string) {
  return value.trim().toLowerCase();
}

function linkKindLabel(kind: CrossDatabaseLinkKind) {
  return LINK_KINDS.find((item) => item.value === kind)?.label || kind;
}
