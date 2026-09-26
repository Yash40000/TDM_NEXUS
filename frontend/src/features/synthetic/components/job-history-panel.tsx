'use client';

import { useMemo, useState } from 'react';
import { ActionIcon, Badge, Button, Group, Modal, Progress, ScrollArea, Stack, Text, Tooltip } from '@mantine/core';
import { notifications } from '@mantine/notifications';
import { useQueryClient } from '@tanstack/react-query';
import { IconArrowsMaximize, IconDownload, IconFileText, IconHistory, IconRefresh, IconX } from '@tabler/icons-react';

import { apiPost } from '@/lib/api';
import { useConfirm } from '@/components/confirm';
import { keys } from '@/lib/keys';
import { usePermissions } from '@/lib/use-permissions';
import type { SyntheticJob, SyntheticPlan } from '../types';
import { downloadJobOutput, formatRows, formatTime, hasJobOutput, isJobDone, jobTone } from '../utils';
import { FootballProgress } from './football-progress';
import { RunOutputCard } from './run-output-card';
import { RunLogPanel } from './run-transaction-log';

type JobHistoryPanelProps = {
  jobs: SyntheticJob[];
  selectedJobId?: string | null;
  activePlan?: SyntheticPlan | null;
  onSelectJob: (id: string) => void;
};

export function JobHistoryPanel({ jobs, selectedJobId, activePlan, onSelectJob }: JobHistoryPanelProps) {
  const queryClient = useQueryClient();
  const { confirm, confirmElement } = useConfirm();
  const { can } = usePermissions();
  const canCancelJobs = can('synthetic.cancel');
  const canRetryPartitions = can('synthetic.run');
  const canExport = can('synthetic.export');
  const [cancellingId, setCancellingId] = useState<string | null>(null);
  const [historyOpened, setHistoryOpened] = useState(false);
  const [matchJobId, setMatchJobId] = useState<string | null>(null);
  const [logJobId, setLogJobId] = useState<string | null>(null);
  const monitoredJob = useMemo(
    () => jobs.find((job) => !isJobDone(job.status)) || jobs[0] || null,
    [jobs]
  );
  const selectedJob = useMemo(
    () => jobs.find((job) => job.id === selectedJobId) || monitoredJob,
    [jobs, monitoredJob, selectedJobId]
  );
  const matchJob = jobs.find((job) => job.id === matchJobId) || selectedJob;
  const logJob = jobs.find((job) => job.id === logJobId) || selectedJob;

  const cancelJob = async (id: string) => {
    if (!canCancelJobs) return;
    const job = jobs.find((item) => item.id === id);
    const ok = await confirm({
      title: 'Cancel synthetic run',
      message: `Cancel ${job?.dataset || 'synthetic run'} (${id})? Active database work may finish its current batch before stopping.`,
      okText: 'Cancel run',
      danger: true
    });
    if (!ok) return;
    setCancellingId(id);
    try {
      await apiPost(`/api/synthetic/jobs/${encodeURIComponent(id)}/cancel`, {});
      notifications.show({ color: 'yellow', title: 'Cancel requested', message: id });
      await queryClient.invalidateQueries({ queryKey: keys.synthetic.jobs });
    } catch (error) {
      notifications.show({ color: 'red', title: 'Cancel failed', message: error instanceof Error ? error.message : 'Could not cancel job' });
    } finally {
      setCancellingId(null);
    }
  };

  const downloadOutput = async (job: SyntheticJob) => {
    try {
      const name = await downloadJobOutput(job.id);
      notifications.show({ color: 'green', title: 'Download started', message: name });
    } catch (error) {
      notifications.show({ color: 'red', title: 'Download failed', message: error instanceof Error ? error.message : 'Download failed' });
    }
  };

  const partitionAction = async (jobId: string, partitionId: string, action: 'cancel' | 'retry') => {
    if (action === 'cancel' ? !canCancelJobs : !canRetryPartitions) return;
    try {
      await apiPost(`/api/synthetic/jobs/${encodeURIComponent(jobId)}/partitions/${encodeURIComponent(partitionId)}/${action}`, {});
      notifications.show({ color: action === 'retry' ? 'blue' : 'yellow', title: `Partition ${action} requested`, message: partitionId });
      await queryClient.invalidateQueries({ queryKey: keys.synthetic.jobs });
    } catch (error) {
      notifications.show({ color: 'red', title: `Partition ${action} failed`, message: error instanceof Error ? error.message : 'Request failed' });
    }
  };

  return (
    <Stack gap="md">
      {confirmElement}
      <Modal
        opened={historyOpened}
        onClose={() => setHistoryOpened(false)}
        title="Synthetic run history"
        fullScreen
        zIndex={410}
        classNames={{ body: 'syn-history-modal-body' }}
      >
        <Stack gap="md">
          <Group justify="space-between" align="flex-start">
            <div>
              <Text fw={900} size="lg">All synthetic runs</Text>
              <Text size="sm" c="dimmed">Select a run, open its match centre, or inspect its persisted log.</Text>
            </div>
            <Button variant="light" leftSection={<IconRefresh size={16} />} onClick={() => queryClient.invalidateQueries({ queryKey: keys.synthetic.jobs })}>
              Refresh
            </Button>
          </Group>
          <HistoryTable
            jobs={jobs}
            selectedJob={selectedJob}
            cancellingId={cancellingId}
            canCancel={canCancelJobs}
            canExport={canExport}
            onSelectJob={onSelectJob}
            onOpenMatch={(id) => setMatchJobId(id)}
            onOpenLog={(id) => setLogJobId(id)}
            onCancel={(id) => void cancelJob(id)}
            onDownload={(job) => void downloadOutput(job)}
          />
        </Stack>
      </Modal>
      <Modal
        opened={Boolean(matchJobId)}
        onClose={() => setMatchJobId(null)}
        title={matchJob ? `${matchJob.dataset || 'Synthetic'} match centre` : 'Synthetic match centre'}
        fullScreen
        zIndex={420}
        classNames={{ body: 'syn-history-modal-body' }}
      >
        <FootballProgress
          job={matchJob}
          plan={activePlan}
          title={matchJob ? `${matchJob.dataset || 'synthetic'} run` : 'Synthetic generation progress'}
          onOpenLog={matchJob ? () => setLogJobId(matchJob.id) : undefined}
          canCancelPartitions={canCancelJobs}
          canRetryPartitions={canRetryPartitions}
          onPartitionAction={matchJob && (canCancelJobs || canRetryPartitions) ? (partitionId, action) => void partitionAction(matchJob.id, partitionId, action) : undefined}
        />
      </Modal>
      <Modal
        opened={Boolean(logJobId)}
        onClose={() => setLogJobId(null)}
        title={logJob ? `${logJob.dataset || 'Synthetic'} run log` : 'Synthetic run log'}
        fullScreen
        zIndex={440}
        classNames={{ body: 'syn-history-modal-body' }}
      >
        <RunLogPanel job={logJob} canExport={canExport} />
      </Modal>

      <Group justify="space-between" align="flex-start">
        <div>
          <Text fw={850}>Live run monitor</Text>
          <Text size="sm" c="dimmed">
            Shows the active run, or the most recent run when nothing is running.
          </Text>
        </div>
        <Group gap="xs">
          <Button variant="light" leftSection={<IconHistory size={16} />} onClick={() => setHistoryOpened(true)}>
            View run history
          </Button>
          <Button
            variant="light"
            leftSection={<IconFileText size={16} />}
            disabled={!monitoredJob}
            onClick={() => monitoredJob && setLogJobId(monitoredJob.id)}
          >
            Run log
          </Button>
          {canCancelJobs && monitoredJob && !isJobDone(monitoredJob.status) ? (
            <Button
              color="red"
              variant="light"
              leftSection={<IconX size={16} />}
              loading={cancellingId === monitoredJob.id}
              onClick={() => void cancelJob(monitoredJob.id)}
            >
              Cancel run
            </Button>
          ) : null}
          {monitoredJob && isJobDone(monitoredJob.status) && hasJobOutput(monitoredJob) ? (
            <Tooltip label={canExport ? 'Download the generated files' : 'Downloading generated files needs the synthetic.export permission.'}>
              <span>
                <Button
                  variant="light"
                  color="green"
                  leftSection={<IconDownload size={16} />}
                  disabled={!canExport}
                  onClick={() => void downloadOutput(monitoredJob)}
                >
                  Download files
                </Button>
              </span>
            </Tooltip>
          ) : null}
          <Button variant="light" leftSection={<IconRefresh size={16} />} onClick={() => queryClient.invalidateQueries({ queryKey: keys.synthetic.jobs })}>
            Refresh
          </Button>
        </Group>
      </Group>

      <FootballProgress
        job={monitoredJob}
        plan={activePlan}
        mode="compact"
        title={monitoredJob ? `${monitoredJob.dataset || 'synthetic'} run` : 'Synthetic generation progress'}
        onExpand={monitoredJob ? () => setMatchJobId(monitoredJob.id) : undefined}
        onOpenLog={monitoredJob ? () => setLogJobId(monitoredJob.id) : undefined}
        canCancelPartitions={canCancelJobs}
        canRetryPartitions={canRetryPartitions}
        onPartitionAction={monitoredJob && (canCancelJobs || canRetryPartitions) ? (partitionId, action) => void partitionAction(monitoredJob.id, partitionId, action) : undefined}
      />

      <RunOutputCard job={monitoredJob} canExport={canExport} />
    </Stack>
  );
}

function HistoryTable({
  jobs,
  selectedJob,
  cancellingId,
  canCancel,
  canExport,
  onSelectJob,
  onOpenMatch,
  onOpenLog,
  onCancel,
  onDownload
}: {
  jobs: SyntheticJob[];
  selectedJob: SyntheticJob | null;
  cancellingId: string | null;
  canCancel: boolean;
  canExport: boolean;
  onSelectJob: (id: string) => void;
  onOpenMatch: (id: string) => void;
  onOpenLog: (id: string) => void;
  onCancel: (id: string) => void;
  onDownload: (job: SyntheticJob) => void;
}) {
  return (
    <div className="forge-grid-panel syn-history-table-wrap">
      <ScrollArea h="calc(100vh - 150px)">
        <table className="forge-table">
          <thead>
            <tr>
              <th>Run</th>
              <th>Status</th>
              <th>Progress</th>
              <th>Rows</th>
              <th>Started</th>
              <th>Actions</th>
            </tr>
          </thead>
          <tbody>
            {jobs.length ? (
              jobs.map((job) => (
                <tr key={job.id} className={job.id === selectedJob?.id ? 'is-active' : 'is-clickable'} onClick={() => onSelectJob(job.id)}>
                  <td>
                    <Text fw={750}>{job.dataset || 'synthetic'}</Text>
                    <Text size="xs" c="dimmed">
                      {job.receiver || 'DB'} / {job.executionMode || 'SINGLE'}
                    </Text>
                  </td>
                  <td>
                    <Badge color={jobTone(job.status)} variant="light">
                      {job.status || 'UNKNOWN'}
                    </Badge>
                  </td>
                  <td>
                    <Progress value={Math.max(0, Math.min(100, Number(job.percent || 0)))} size="sm" />
                    <Text size="xs" c="dimmed">
                      {Math.round(Number(job.percent || 0))}%
                    </Text>
                  </td>
                  <td>
                    <Text size="sm">{formatRows(job.plannedRows)} planned</Text>
                    {job.rowsTotal ? (
                      <Text size="xs" c="dimmed">
                        {formatRows(job.rowsDone)} / {formatRows(job.rowsTotal)}
                      </Text>
                    ) : null}
                  </td>
                  <td>{formatTime(job.startedAt)}</td>
                  <td>
                    <Group gap="xs" onClick={(event) => event.stopPropagation()}>
                      <Tooltip label="Open full match centre">
                        <ActionIcon
                          variant="subtle"
                          aria-label={`Open match centre for ${job.dataset || job.id}`}
                          onClick={() => {
                            onSelectJob(job.id);
                            onOpenMatch(job.id);
                          }}
                        >
                          <IconArrowsMaximize size={16} />
                        </ActionIcon>
                      </Tooltip>
                      <Tooltip label="Open run log">
                        <ActionIcon
                          variant="subtle"
                          aria-label={`Open log for ${job.dataset || job.id}`}
                          onClick={() => {
                            onSelectJob(job.id);
                            onOpenLog(job.id);
                          }}
                        >
                          <IconFileText size={16} />
                        </ActionIcon>
                      </Tooltip>
                      {canCancel && !isJobDone(job.status) ? (
                        <ActionIcon
                          color="red"
                          variant="light"
                          title="Cancel job"
                          aria-label={`Cancel ${job.dataset || job.id}`}
                          loading={cancellingId === job.id}
                          onClick={() => onCancel(job.id)}
                        >
                          <IconX size={16} />
                        </ActionIcon>
                      ) : null}
                      {canExport && isJobDone(job.status) && hasJobOutput(job) ? (
                        <Tooltip label="Download generated files">
                          <ActionIcon
                            variant="light"
                            color="green"
                            aria-label={`Download files from ${job.dataset || job.id}`}
                            onClick={() => onDownload(job)}
                          >
                            <IconDownload size={16} />
                          </ActionIcon>
                        </Tooltip>
                      ) : null}
                    </Group>
                  </td>
                </tr>
              ))
            ) : (
              <tr>
                <td colSpan={6}>
                  <Text c="dimmed">No synthetic run history yet.</Text>
                </td>
              </tr>
            )}
          </tbody>
        </table>
      </ScrollArea>
    </div>
  );
}
