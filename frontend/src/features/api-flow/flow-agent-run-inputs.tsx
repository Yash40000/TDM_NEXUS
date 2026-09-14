'use client';

import { useEffect, useRef, useState } from 'react';
import { Alert, Button, Checkbox, FileButton, NumberInput, Stack, Text, Textarea, TextInput } from '@mantine/core';
import type { ObjectDraft, ValueDraft } from './flow-editor-fields';

/** Fill the published workflow's fields; running never edits its input schema. */
export function FlowAgentRunInputs({ value, onChange, disabled }: {
  value: ObjectDraft; onChange: (value: ObjectDraft) => void; disabled: boolean;
}) {
  const [uploadError, setUploadError] = useState('');
  const [uploading, setUploading] = useState<string | null>(null);
  const uploadController = useRef<AbortController | null>(null);
  useEffect(() => () => uploadController.current?.abort(), []);
  const latest = useRef({ value, onChange });
  useEffect(() => { latest.current = { value, onChange }; }, [value, onChange]);
  const update = (id: string, next: ValueDraft) => {
    const current = latest.current;
    current.onChange({ ...current.value, rows: current.value.rows.map((row) => row.id === id ? { ...row, value: next } : row) });
  };
  const upload = async (id: string, file: File | null) => {
    if (!file) return;
    uploadController.current?.abort();
    const controller = new AbortController();
    uploadController.current = controller;
    setUploadError(''); setUploading(id);
    try {
      if (file.size > 2 * 1024 * 1024) throw new Error('Choose a document of at most 2 MB.');
      const form = new FormData(); form.append('file', file);
      const response = await fetch('/api/api-flows/documents/text', { method: 'POST', body: form, credentials: 'include', cache: 'no-store', signal: controller.signal });
      if (!response.ok) throw new Error('Document extraction failed. Use an unencrypted text PDF or UTF-8 file, at most 16,000 text characters. Scanned PDFs require OCR first.');
      const document = await response.json() as { source: string; text: string };
      if (controller.signal.aborted) return;
      update(id, { kind: 'text', text: `Source: ${document.source}\n${document.text}` });
    } catch (issue) { if (!controller.signal.aborted) setUploadError(issue instanceof Error ? issue.message : 'Upload failed.'); } finally { if (!controller.signal.aborted) setUploading(null); }
  };
  return <section className="flow-field-section"><Text fw={650} mb={4}>Your input</Text><Text size="xs" c="dimmed" mb="md">Fields defined by this workflow. These values are frozen for approval; API configuration is not required.</Text>
    <Stack gap="md">{uploadError ? <Alert color="red">{uploadError}</Alert> : null}{value.rows.map((row) => {
      const label = row.name === 'message' ? 'Your message' : row.name.replace(/([a-z])([A-Z])/g, '$1 $2').replace(/_/g, ' ').replace(/^./, (letter) => letter.toUpperCase());
      if (row.value.kind === 'boolean') return <Checkbox key={row.id} label={label} checked={row.value.text === 'true'} disabled={disabled} onChange={(event) => update(row.id, { kind: 'boolean', text: String(event.currentTarget.checked) })} />;
      if (row.value.kind === 'number') return <NumberInput key={row.id} label={label} value={row.value.text === '' ? '' : Number(row.value.text)} disabled={disabled} onChange={(number) => update(row.id, { kind: 'number', text: String(number) })} />;
      if (row.value.kind === 'null') return <TextInput key={row.id} label={label} value="Not set (null)" readOnly variant="filled" />;
      if (/documents?/i.test(row.name) && !['json', 'binding'].includes(row.value.kind)) return <Stack key={row.id} gap="xs"><Textarea label={label} description="Paste text or upload a document. Kept with this encrypted run, not the flow definition." autosize minRows={3} maxRows={10} value={row.value.text} disabled={disabled || !!uploading} onChange={(event) => update(row.id, { kind: 'text', text: event.currentTarget.value })} /><FileButton accept=".pdf,.txt,.md,.csv,.json,.xml" onChange={(file) => void upload(row.id, file)}>{(props) => <Button {...props} variant="light" size="xs" disabled={disabled || !!uploading} loading={uploading === row.id}>Upload document for this run</Button>}</FileButton></Stack>;
      return <Textarea key={row.id} label={label} description={row.value.kind === 'json' ? 'Structured value (JSON)' : undefined} placeholder={row.name === 'message' ? 'What would you like the agent to do?' : `Enter ${label.toLowerCase()}`} autosize minRows={row.name === 'message' ? 4 : 2} maxRows={10} value={row.value.text} disabled={disabled} onChange={(event) => update(row.id, { kind: row.value.kind === 'json' ? 'json' : 'text', text: event.currentTarget.value })} />;
    })}{!value.rows.length ? <Text size="sm" c="dimmed">This workflow uses a fixed prompt and does not request user input.</Text> : null}</Stack>
  </section>;
}
