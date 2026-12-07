'use client';

import { useState } from 'react';
import { Alert, Button, FileInput, Group, Modal, ScrollArea, Stack, Table, Text } from '@mantine/core';
import { apiFormPost, apiPost } from '@/lib/api';

type Preview = { digest: string; rows: number; applied: boolean; errors: string[]; changes: Array<{
  row: number; id: number; table: string; column: string; fromStatus: string; toStatus: string;
  fromType: string; toType: string; comment: string;
}> };

export function ReviewWorkbook({ source, schema, ids, onApplied }: {
  source: number; schema: string | null; ids: number[]; onApplied: () => void;
}) {
  const [opened, setOpened] = useState(false);
  const [file, setFile] = useState<File | null>(null);
  const [preview, setPreview] = useState<Preview | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [done, setDone] = useState('');
  const download = async () => {
    setBusy(true); setError('');
    try {
      const result = await apiPost<{ fileName: string; contentBase64: string }>(`/api/discovery/review-workbook/${source}/export`, { schema, ids });
      const bytes = Uint8Array.from(atob(result.contentBase64), c => c.charCodeAt(0));
      const url = URL.createObjectURL(new Blob([bytes], { type: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet' }));
      const link = document.createElement('a'); link.href = url; link.download = result.fileName; link.click();
      setTimeout(() => URL.revokeObjectURL(url), 1000);
    } catch (e) { setError(e instanceof Error ? e.message : 'Export failed'); }
    finally { setBusy(false); }
  };
  const upload = async (apply: boolean) => {
    if (!file) return;
    setBusy(true); setError(''); setDone('');
    try {
      const query = new URLSearchParams({ schema: schema || '', apply: String(apply) });
      if (apply && preview) query.set('previewDigest', preview.digest);
      const body = new FormData(); body.append('file', file);
      const result = await apiFormPost<Preview>(`/api/discovery/review-workbook/${source}/import?${query}`, body);
      setPreview(result);
      if (result.applied) { setDone(`Applied ${result.changes.length} review decisions. Existing policies were not changed.`); setFile(null); onApplied(); }
    } catch (e) { setError(e instanceof Error ? e.message : 'Import failed'); if (apply) setPreview(null); }
    finally { setBusy(false); }
  };
  return <>
    <Button size="xs" variant="default" onClick={() => setOpened(true)}>Review spreadsheet</Button>
    <Modal opened={opened} onClose={() => { if (!busy) setOpened(false); }} title="Review findings in Excel" size="xl" closeOnClickOutside={!busy} closeOnEscape={!busy}>
      <Stack gap="sm">
        <Text size="sm">Download the currently filtered findings, review with your team, then upload the edited XLSX. Source samples are excluded.</Text>
        <Text size="sm" c="dimmed">Includes datatype, declared size and a read-only inventory of all current columns in the selected tables. “Not classified” means no finding exists, not proof that a column is safe. Mark missing findings in online column review before exporting them for review.</Text>
        <Group><Button variant="light" onClick={() => void download()} disabled={busy || !ids.length || ids.length > 5000}>Download {ids.length} findings (.xlsx)</Button><Text size="xs" c="dimmed">Up to 5,000 findings</Text></Group>
        <Text size="sm">Edit Decision, Reviewed PII type, and Reviewer comment. PII approves; NOT_PII rejects; REVIEW leaves it unresolved. KEEP makes no change. Structured-column decisions cover all nested fields; edit individual paths online.</Text>
        <FileInput label="Upload reviewed workbook" description="Use the exported .xlsx, at most 2 MB. CSV reports cannot be imported here." accept=".xlsx" value={file} disabled={busy} onChange={next => { setFile(next); setPreview(null); setError(''); setDone(''); }} clearable />
        {file && file.size > 2 * 1024 * 1024 && <Alert color="red">This workbook exceeds 2 MB. Export a smaller filtered set of findings.</Alert>}
        <Button onClick={() => void upload(false)} disabled={!file || busy || file.size > 2 * 1024 * 1024} loading={busy}>Preview uploaded decisions</Button>
        {error && <Alert color="red" withCloseButton onClose={() => setError('')}>{error}</Alert>}
        {done && <Alert color="green">{done}</Alert>}
        {preview && !preview.applied && <>
          <Text fw={600}>{preview.changes.length} proposed decisions · {preview.errors.length} errors</Text>
          {preview.errors.length > 0 && <Alert color="red">Nothing can be applied until all errors are fixed.<ScrollArea mah={140}>{preview.errors.map((message, i) => <Text size="sm" key={i}>{message}</Text>)}</ScrollArea></Alert>}
          <ScrollArea mah={300}><Table striped><Table.Thead><Table.Tr><Table.Th>Row / column</Table.Th><Table.Th>Status</Table.Th><Table.Th>PII type</Table.Th><Table.Th>Comment</Table.Th></Table.Tr></Table.Thead><Table.Tbody>
            {preview.changes.map(change => <Table.Tr key={change.id}><Table.Td>{change.row}: {change.table}.{change.column}</Table.Td><Table.Td>{change.fromStatus} → {change.toStatus}</Table.Td><Table.Td>{change.fromType} → {change.toType}</Table.Td><Table.Td>{change.comment || '—'}</Table.Td></Table.Tr>)}
          </Table.Tbody></Table></ScrollArea>
          <Text size="xs" c="dimmed">Apply rechecks for concurrent edits. A corrected PII type resets its suggested masking rule. Import updates findings only; it does not edit policies or run masking.</Text>
          <Button color="teal" disabled={busy || !!preview.errors.length || !preview.changes.length || !file} onClick={() => void upload(true)}>Apply {preview.changes.length} reviewed decisions</Button>
        </>}
      </Stack>
    </Modal>
  </>;
}
