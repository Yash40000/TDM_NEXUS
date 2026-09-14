'use client';

import { useState } from 'react';
import { Alert, Button, Checkbox, Group, NumberInput, Stack, Text, Textarea } from '@mantine/core';
import { apiPost } from '@/lib/api';
import type { FlowRun, Json } from './types';

export function FlowReviewPanel({ run, onReviewed }: { run: FlowRun; onReviewed: (run: FlowRun) => void }) {
  const [values, setValues] = useState<Record<string, Json>>(() => ({ ...run.interrupt?.proposed, needsReview: false }));
  const [comment, setComment] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const interruption = run.interrupt;
  if (!interruption) return null;
  const review = async (decision: 'APPROVE' | 'REJECT') => {
    setBusy(true); setError(null);
    try { onReviewed(await apiPost<FlowRun>(`/api/api-flows/runs/${encodeURIComponent(run.id)}/review`, { interruptId: interruption.id, decision, values, comment })); }
    catch (error) { setError(error instanceof Error ? error.message : 'Review could not be recorded.'); }
    finally { setBusy(false); }
  };
  return <Stack gap="sm" className="flow-field-section" mb="md" aria-label="Review paused agent output">
    <Text fw={700}>Review {interruption.label}</Text>
    <Text size="sm" c="dimmed">Verify or correct the typed output. Approval resumes at the next node after launch; completed model and tool calls are not repeated. Rejection cancels downstream execution.</Text>
    {error ? <Alert color="red" withCloseButton onClose={() => setError(null)}>{error}</Alert> : null}
    {Object.entries(interruption.fields).filter(([name]) => name !== 'needsReview').map(([name, type]) => type === 'boolean'
      ? <Checkbox key={name} label={name} checked={values[name] === true} disabled={busy} onChange={event => setValues({ ...values, [name]: event.currentTarget.checked })} />
      : type === 'number' ? <NumberInput key={name} label={name} value={typeof values[name] === 'number' ? values[name] : ''} disabled={busy} onChange={value => setValues({ ...values, [name]: value })} />
      : <Textarea key={name} label={name} value={String(values[name] ?? '')} maxLength={8000} autosize minRows={2} maxRows={6} disabled={busy} onChange={event => setValues({ ...values, [name]: event.currentTarget.value })} />)}
    <Textarea label="Review comment" value={comment} onChange={event => setComment(event.currentTarget.value)} maxLength={1000} required disabled={busy} />
    <Group justify="flex-end"><Button color="red" variant="subtle" disabled={busy || !comment.trim()} onClick={() => void review('REJECT')}>Reject & stop</Button><Button disabled={busy || !comment.trim()} loading={busy} onClick={() => void review('APPROVE')}>Approve continuation</Button></Group>
  </Stack>;
}
