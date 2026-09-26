'use client';

import { useState } from 'react';
import { Badge, Button, Group, Paper, Text, Tooltip } from '@mantine/core';
import { notifications } from '@mantine/notifications';
import { useQuery } from '@tanstack/react-query';
import { IconDownload, IconFiles, IconFileZip } from '@tabler/icons-react';

import { apiFetch } from '@/lib/api';
import { keys } from '@/lib/keys';
import type { SyntheticJob, SyntheticJobFiles } from '../types';
import { downloadJobOutput, formatBytes, formatRows, hasJobOutput, isJobDone } from '../utils';

const EXPORT_HINT = 'Downloading generated files needs the synthetic.export permission.';

/**
 * Generated CSV / JSON / SQL files of a file-receiver run. Files are kept with the run on the server
 * and downloaded on demand (one file as-is, all files as a ZIP); database runs show nothing here.
 */
export function RunOutputCard({ job, canExport }: { job: SyntheticJob | null; canExport: boolean }) {
  const receiver = String(job?.receiver || 'DB').toUpperCase();
  const fileRun = receiver !== 'DB';
  const done = isJobDone(job?.status);
  const available = hasJobOutput(job);
  const needsList = Boolean(job?.id && fileRun && done && available && !job?.outputFiles?.length);
  const filesQuery = useQuery({
    queryKey: [...keys.synthetic.job(job?.id), 'files'],
    enabled: needsList,
    queryFn: () => apiFetch<SyntheticJobFiles>(`/api/synthetic/jobs/${encodeURIComponent(job?.id || '')}/files`),
    staleTime: 60_000
  });
  const [busy, setBusy] = useState<string | null>(null);

  if (!job || !fileRun) return null;
  const files = job.outputFiles?.length ? job.outputFiles : filesQuery.data?.files || [];
  const status = String(job.status || '').toUpperCase();

  const download = async (file?: string) => {
    if (!canExport || busy) return;
    setBusy(file || '*');
    try {
      const name = await downloadJobOutput(job.id, file);
      notifications.show({ color: 'green', title: 'Download started', message: name });
    } catch (error) {
      notifications.show({ color: 'red', title: 'Download failed', message: error instanceof Error ? error.message : 'Download failed' });
    } finally {
      setBusy(null);
    }
  };

  const allButton = (
    <Button
      size="xs"
      leftSection={files.length > 1 ? <IconFileZip size={15} /> : <IconDownload size={15} />}
      disabled={!canExport || !available}
      loading={busy === '*'}
      onClick={() => void download()}
    >
      {files.length > 1 ? `Download all ${files.length} files (.zip)` : 'Download file'}
    </Button>
  );

  return (
    <Paper withBorder radius="md" p="md" className="syn-output-card">
      <Group justify="space-between" align="flex-start" gap="sm">
        <Group gap="sm" align="flex-start" wrap="nowrap">
          <IconFiles size={22} style={{ marginTop: 2, flex: 'none' }} />
          <div>
            <Group gap={6}>
              <Text fw={850}>Generated {receiver} output</Text>
              {available && files.length ? <Badge variant="light" color="green">{files.length} file{files.length === 1 ? '' : 's'}</Badge> : null}
            </Group>
            <Text size="sm" c="dimmed">
              {!done
                ? `${receiver} files are built when generation finishes, then appear here for download.`
                : available
                  ? 'Kept with this run on the server. Download one file, or every file as a ZIP.'
                  : status === 'CANCELLED' || status === 'CANCELED'
                    ? 'The run was cancelled, so no files were produced.'
                    : status === 'FAILED'
                      ? 'The run failed before its files were built. Open the run log for the reason.'
                      : 'This run has no generated files.'}
            </Text>
          </div>
        </Group>
        {done && available ? (canExport ? allButton : <Tooltip label={EXPORT_HINT}><span>{allButton}</span></Tooltip>) : null}
      </Group>

      {done && available ? (
        filesQuery.isError ? (
          <Text size="sm" c="red" mt="sm">
            {filesQuery.error instanceof Error ? filesQuery.error.message : 'Could not list the generated files.'} Download all still works.
          </Text>
        ) : files.length ? (
          <div className="forge-grid-panel" style={{ marginTop: 12 }}>
            <table className="forge-table">
              <thead>
                <tr>
                  <th>File</th>
                  <th style={{ textAlign: 'right' }}>Rows</th>
                  <th style={{ textAlign: 'right' }}>Size</th>
                  <th aria-label="Download" />
                </tr>
              </thead>
              <tbody>
                {files.map((file) => (
                  <tr key={file.name}>
                    <td><Text size="sm" fw={700} ff="monospace">{file.name}</Text></td>
                    <td style={{ textAlign: 'right' }}>{file.rows == null ? '-' : formatRows(file.rows)}</td>
                    <td style={{ textAlign: 'right' }}>{formatBytes(file.bytes)}</td>
                    <td style={{ width: 1, whiteSpace: 'nowrap' }}>
                      <Tooltip label={canExport ? `Download ${file.name}` : EXPORT_HINT}>
                        <span>
                          <Button
                            size="compact-xs"
                            variant="light"
                            leftSection={<IconDownload size={13} />}
                            disabled={!canExport}
                            loading={busy === file.name}
                            onClick={() => void download(file.name)}
                          >
                            Download
                          </Button>
                        </span>
                      </Tooltip>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        ) : filesQuery.isLoading ? (
          <Text size="sm" c="dimmed" mt="sm">Listing files…</Text>
        ) : null
      ) : null}
    </Paper>
  );
}
