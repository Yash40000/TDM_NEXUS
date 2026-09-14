'use client';

import { useEffect, useMemo, useState } from 'react';
import { ActionIcon, Alert, Badge, Button, Group, Modal, Select, Stack, Switch, Table, Text, TextInput, Textarea, Tooltip } from '@mantine/core';
import { notifications } from '@mantine/notifications';
import { IconAlertTriangle, IconFilter, IconPlus, IconTrash } from '@tabler/icons-react';
import { useQuery } from '@tanstack/react-query';

import { fetchColumns } from '@/features/synthetic/hooks';
import { apiPost } from '@/lib/api';
import { keys } from '@/lib/keys';
import type { DataColumn } from '@/lib/types';
import { ArchitectureSearchChoice } from './architecture-search-choice';
import type { ColumnSelectionCriterion, EntityTablePlan, LoadedApplication, SelectionOperator } from './types';

type Props = {
  opened: boolean;
  application: LoadedApplication | null;
  table: string | null;
  plan: EntityTablePlan | null;
  readOnly: boolean;
  onClose: () => void;
  onSave: (plan: EntityTablePlan) => void;
};

type ValidationResult = {
  valid: boolean;
  normalizedWhereClause?: string | null;
  criterionCount: number;
  message: string;
};

const operators: Array<{ value: SelectionOperator; label: string }> = [
  { value: 'EQ', label: '=  Equals' },
  { value: 'NE', label: '!=  Not equal' },
  { value: 'GT', label: '>  Greater than' },
  { value: 'GTE', label: '>=  Greater or equal' },
  { value: 'LT', label: '<  Less than' },
  { value: 'LTE', label: '<=  Less or equal' },
  { value: 'LIKE', label: 'LIKE  Pattern match' },
  { value: 'NOT_LIKE', label: 'NOT LIKE' },
  { value: 'IN', label: 'IN  Comma-separated values' },
  { value: 'NOT_IN', label: 'NOT IN' },
  { value: 'BETWEEN', label: 'BETWEEN' },
  { value: 'IS_NULL', label: 'IS NULL' },
  { value: 'IS_NOT_NULL', label: 'IS NOT NULL' }
];

export function TablePlanningWorkspace({ opened, application, table, plan, readOnly, onClose, onSave }: Props) {
  const [draft, setDraft] = useState<EntityTablePlan | null>(null);
  const [saving, setSaving] = useState(false);
  const columnsQuery = useQuery({
    queryKey: application && table ? keys.dataSources.columns(application.dataSourceId, table, application.schema) : ['entity-table-plan-columns'],
    enabled: opened && Boolean(application && table),
    queryFn: () => fetchColumns(application!.dataSourceId, application!.schema, table!),
    staleTime: 60_000
  });

  useEffect(() => {
    if (!opened || !application || !table) return;
    setDraft(plan || emptyPlan(application.id, table));
  }, [application, opened, plan, table]);

  const columns = (columnsQuery.data || []) as DataColumn[];
  const columnOptions = useMemo(() => columns.map((column) => ({
    value: column.column,
    label: column.column,
    description: columnType(column),
    keywords: columnType(column)
  })), [columns]);
  const dirty = Boolean(draft && plan && JSON.stringify(draft) !== JSON.stringify(plan));

  const updateCriterion = (id: string, change: Partial<ColumnSelectionCriterion>) => {
    setDraft((current) => current ? {
      ...current,
      validatedAt: null,
      criteria: current.criteria.map((criterion) => criterion.id === id ? { ...criterion, ...change } : criterion)
    } : current);
  };

  const save = async () => {
    if (!draft || !application || !table) return;
    const incomplete = draft.criteria.find((criterion) => !criterion.column
      || (!noValueOperator(criterion.operator) && !String(criterion.value || '').trim())
      || (criterion.operator === 'BETWEEN' && !String(criterion.secondValue || '').trim()));
    if (incomplete) {
      notifications.show({ color: 'yellow', title: 'Complete the selection rule', message: 'Choose a column and provide every value required by its operator.' });
      return;
    }
    setSaving(true);
    try {
      const result = await apiPost<ValidationResult>('/api/business-entities/validate-member-filter', {
        dataSourceId: application.dataSourceId,
        schemaName: application.schema,
        tableName: table,
        subsetWhereClause: draft.subsetWhereClause.trim() || null,
        selectionCriteriaJson: draft.criteria.length ? JSON.stringify(draft.criteria) : null
      });
      const validated = {
        ...draft,
        subsetWhereClause: result.normalizedWhereClause || '',
        validatedAt: new Date().toISOString()
      };
      onSave(validated);
      notifications.show({ color: 'green', title: 'Table plan validated', message: result.message || `${result.criterionCount} structured criteria validated against the source table.` });
      onClose();
    } catch (error) {
      notifications.show({ color: 'red', title: 'Table plan is not valid', message: error instanceof Error ? error.message : 'The source database rejected this filter.' });
    } finally {
      setSaving(false);
    }
  };

  return <Modal
    opened={opened}
    onClose={onClose}
    fullScreen
    title={null}
    classNames={{ content: 'entity-table-plan-modal', body: 'entity-table-plan-modal-body' }}
  >
    <div className="entity-table-plan-workspace">
      <header className="entity-table-plan-header">
        <div>
          <Group gap="xs"><IconFilter size={20} /><Text fw={780}>Selection plan · {table || 'table'}</Text>{draft?.validatedAt ? <Badge color="green" variant="light">Validated</Badge> : <Badge color="yellow" variant="light">Needs validation</Badge>}</Group>
          <Text c="dimmed" size="sm">{application?.label} · {application?.dataSourceName} / {application?.schema}. Criteria are checked against live metadata before they can be saved.</Text>
        </div>
        <Group gap="sm">
          <Button variant="subtle" color="red" onClick={onClose}>{dirty ? 'Discard changes' : 'Close'}</Button>
          {!readOnly ? <Button loading={saving} onClick={() => void save()}>Validate, save & close</Button> : null}
        </Group>
      </header>

      {columnsQuery.isError ? <Alert color="red" icon={<IconAlertTriangle size={16} />}>Could not load columns from the selected source table. The plan cannot be validated until the source is reachable.</Alert> : null}

      <section className="entity-table-plan-section">
        <Group justify="space-between" align="flex-start" gap="md">
          <div><Text fw={740}>Column criteria</Text><Text c="dimmed" size="sm">Build parameterized conditions without writing SQL. All rows are combined with AND.</Text></div>
          {!readOnly ? <Button
            variant="light"
            leftSection={<IconPlus size={15} />}
            disabled={!columns.length}
            onClick={() => setDraft((current) => current ? { ...current, validatedAt: null, criteria: [...current.criteria, newCriterion(columns[0]?.column || '')] } : current)}
          >Add criterion</Button> : null}
        </Group>
        <div className="entity-table-plan-grid">
          <Table.ScrollContainer minWidth={900}>
            <Table verticalSpacing="sm" highlightOnHover>
              <Table.Thead><Table.Tr><Table.Th>Column</Table.Th><Table.Th>Operator</Table.Th><Table.Th>Value</Table.Th><Table.Th>Second value</Table.Th><Table.Th w={54}></Table.Th></Table.Tr></Table.Thead>
              <Table.Tbody>
                {(draft?.criteria || []).map((criterion, criterionIndex) => <Table.Tr key={criterion.id}>
                  <Table.Td><ArchitectureSearchChoice label={`Criterion ${criterionIndex + 1} column`} hideLabel options={columnOptions} value={criterion.column || null} disabled={readOnly} placeholder="Choose column" modalTitle={`Choose column for criterion ${criterionIndex + 1}`} searchPlaceholder="Search columns or data types" emptyMessage="No columns match your search." onChange={(value) => {
                    const column = columns.find((candidate) => candidate.column === value);
                    const allowed = operatorOptionsFor(column);
                    updateCriterion(criterion.id, {
                      column: value || '',
                      operator: allowed.some((option) => option.value === criterion.operator) ? criterion.operator : 'EQ',
                      value: '',
                      secondValue: ''
                    });
                  }} /></Table.Td>
                  <Table.Td><Select searchable allowDeselect={false} nothingFoundMessage="No compatible operators match your search" data={operatorOptionsFor(columns.find((column) => column.column === criterion.column))} value={criterion.operator} disabled={readOnly} onChange={(value) => updateCriterion(criterion.id, { operator: (value || 'EQ') as SelectionOperator, value: '', secondValue: '' })} /></Table.Td>
                  <Table.Td><TextInput value={criterion.value || ''} disabled={readOnly || noValueOperator(criterion.operator)} placeholder={criterion.operator === 'IN' || criterion.operator === 'NOT_IN' ? 'A, B, C' : 'value'} onChange={(event) => updateCriterion(criterion.id, { value: event.currentTarget.value })} /></Table.Td>
                  <Table.Td><TextInput value={criterion.secondValue || ''} disabled={readOnly || criterion.operator !== 'BETWEEN'} placeholder="upper value" onChange={(event) => updateCriterion(criterion.id, { secondValue: event.currentTarget.value })} /></Table.Td>
                  <Table.Td>{!readOnly ? <Tooltip label="Remove criterion"><ActionIcon color="red" variant="subtle" onClick={() => setDraft((current) => current ? { ...current, validatedAt: null, criteria: current.criteria.filter((item) => item.id !== criterion.id) } : current)}><IconTrash size={16} /></ActionIcon></Tooltip> : null}</Table.Td>
                </Table.Tr>)}
              </Table.Tbody>
            </Table>
          </Table.ScrollContainer>
          {!draft?.criteria.length ? <div className="entity-table-plan-empty"><Text fw={700}>No column criteria</Text><Text c="dimmed" size="sm">This table currently has no structured row restriction.</Text></div> : null}
        </div>
      </section>

      <section className="entity-table-plan-section">
        <div><Text fw={740}>Relationship traversal</Text><Text c="dimmed" size="sm">Choose whether this table participates in entity walking. Independent tables ignore Q1 and Q2.</Text></div>
        <Group mt="md" align="end">
          <Select
            label="Traversal strategy"
            data={[
              { value: 'INHERIT', label: 'Related · use governed relationships' },
              { value: 'INDEPENDENT', label: 'Independent · no relationship traversal' }
            ]}
            value={draft?.strategy || 'INHERIT'}
            disabled={readOnly}
            allowDeselect={false}
            onChange={(value) => setDraft((current) => current ? {
              ...current,
              strategy: value === 'INDEPENDENT' ? 'INDEPENDENT' : 'INHERIT',
              traverseParents: value === 'INDEPENDENT' ? false : current.traverseParents,
              traverseChildren: value === 'INDEPENDENT' ? false : current.traverseChildren,
              validatedAt: null
            } : current)}
          />
          <Switch
            label="Q1 required parents"
            checked={Boolean(draft?.traverseParents)}
            disabled={readOnly || draft?.strategy === 'INDEPENDENT'}
            onChange={(event) => {
              const checked = event.currentTarget.checked;
              setDraft((current) => current ? { ...current, traverseParents: checked, validatedAt: null } : current);
            }}
          />
          <Switch
            label="Q2 dependent children"
            checked={Boolean(draft?.traverseChildren)}
            disabled={readOnly || draft?.strategy === 'INDEPENDENT'}
            onChange={(event) => {
              const checked = event.currentTarget.checked;
              setDraft((current) => current ? { ...current, traverseChildren: checked, validatedAt: null } : current);
            }}
          />
        </Group>
      </section>

      <section className="entity-table-plan-section is-predicate">
        <div><Text fw={740}>Advanced table predicate</Text><Text c="dimmed" size="sm">Enter only the condition after WHERE. SELECT, WHERE, comments, semicolons, and data-changing statements are rejected.</Text></div>
        <Textarea
          autosize
          minRows={5}
          maxRows={10}
          spellCheck={false}
          disabled={readOnly}
          value={draft?.subsetWhereClause || ''}
          placeholder="status = 'ACTIVE' AND opened_at >= DATE '2025-01-01'"
          onChange={(event) => {
            const value = event.currentTarget.value;
            setDraft((current) => current ? { ...current, subsetWhereClause: value, validatedAt: null } : current);
          }}
        />
        <Text size="xs" c="dimmed">Structured criteria and this predicate are both applied. Validation uses the selected database engine, so invalid identifiers or dialect syntax fail here instead of during a run.</Text>
      </section>
    </div>
  </Modal>;
}

export function emptyPlan(sliceId: string, table: string): EntityTablePlan {
  return { sliceId, table, subsetWhereClause: '', criteria: [], traverseParents: true, traverseChildren: true, strategy: 'INHERIT', validatedAt: null };
}

function newCriterion(column: string): ColumnSelectionCriterion {
  return { id: globalThis.crypto?.randomUUID?.() || `criterion-${Date.now()}`, column, operator: 'EQ', value: '', secondValue: '' };
}

function noValueOperator(operator: SelectionOperator) {
  return operator === 'IS_NULL' || operator === 'IS_NOT_NULL';
}

function columnType(column: DataColumn) {
  const type = String(column.type || 'unknown').toUpperCase();
  const size = Number(column.size);
  if (!Number.isFinite(size) || size <= 0) return type;
  if (size >= 2_147_483_647) return `${type}(MAX)`;
  const scale = Number(column.scale);
  return Number.isFinite(scale) && scale >= 0 && /DECIMAL|NUMERIC|NUMBER/.test(type)
    ? `${type}(${Math.trunc(size)},${Math.trunc(scale)})`
    : `${type}(${Math.trunc(size)})`;
}

function operatorOptionsFor(column?: DataColumn) {
  if (!column) return operators;
  const type = String(column.type || '').toUpperCase();
  const isText = /CHAR|TEXT|CLOB|STRING|XML|JSON/.test(type);
  const isOrdered = /INT|DEC|NUM|REAL|FLOAT|DOUBLE|DATE|TIME|YEAR|MONEY/.test(type);
  const allowed = new Set<SelectionOperator>(['EQ', 'NE', 'IN', 'NOT_IN', 'IS_NULL', 'IS_NOT_NULL']);
  if (isText) {
    allowed.add('LIKE');
    allowed.add('NOT_LIKE');
  }
  if (isOrdered) {
    allowed.add('GT');
    allowed.add('GTE');
    allowed.add('LT');
    allowed.add('LTE');
    allowed.add('BETWEEN');
  }
  return operators.filter((operator) => allowed.has(operator.value));
}
