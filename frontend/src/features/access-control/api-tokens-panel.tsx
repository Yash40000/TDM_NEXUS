'use client';

import { useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { Alert, Badge, Button, Code, Group, Paper, Stack, Table, Text, TextInput } from '@mantine/core';
import { IconCopy, IconKey, IconPlus, IconTrash } from '@tabler/icons-react';

import { apiFetch, apiPost } from '@/lib/api';
import { useConfirm } from '@/components/confirm';

type ApiTokenView = {
  id: string;
  name: string;
  tokenPrefix: string;
  createdAt: string;
  expiresAt: string | null;
  lastUsedAt: string | null;
  revokedAt: string | null;
};

type ApiTokenCreated = {
  id: string;
  name: string;
  token: string;
};

const queryKey = ['access-control', 'api-tokens'];

export function ApiTokensPanel() {
  const queryClient = useQueryClient();
  const { confirm, confirmElement } = useConfirm();
  const [name, setName] = useState('TDM Nexus DataConnect MCP');
  const [created, setCreated] = useState<ApiTokenCreated | null>(null);
  const [copyError, setCopyError] = useState('');
  const [createError, setCreateError] = useState('');
  const [creating, setCreating] = useState(false);
  const tokens = useQuery({
    queryKey,
    queryFn: () => apiFetch<ApiTokenView[]>('/api/auth/tokens')
  });
  const createToken = async () => {
    setCreating(true);
    setCreateError('');
    try {
      const expiresAt = new Date(Date.now() + 30 * 24 * 60 * 60 * 1000).toISOString();
      const value = await apiPost<ApiTokenCreated>('/api/auth/tokens', { name: name.trim(), expiresAt });
      setCreated(value);
      setCopyError('');
      void queryClient.invalidateQueries({ queryKey });
    } catch (error) {
      setCreateError(error instanceof Error ? error.message : 'Could not create token');
    } finally {
      setCreating(false);
    }
  };
  const revoke = useMutation({
    mutationFn: (id: string) => apiFetch<void>(`/api/auth/tokens/${id}`, { method: 'DELETE' }),
    onSuccess: () => void queryClient.invalidateQueries({ queryKey })
  });

  const revokeToken = async (token: ApiTokenView) => {
    if (!(await confirm({
      title: 'Revoke API token',
      message: `Revoke ${token.name}? Any MCP connection using it will stop working.`,
      okText: 'Revoke',
      danger: true
    }))) return;
    revoke.mutate(token.id);
  };

  return (
    <Stack gap="md">
      {confirmElement}
      <Text size="sm" c="dimmed">
        Connect an MCP client to reviewed synthetic data designs. Tokens use your account permissions and are shown only once.
      </Text>
      {created ? (
        <Alert color="blue" title="Copy this token now">
          <Stack gap="xs">
            <Text size="sm">Save it in your MCP client&apos;s secret settings as <Code>TDM_NEXUS_API_TOKEN</Code>. Leaving this tab or selecting “I have saved it” clears the displayed value.</Text>
            <Code style={{ display: 'block', overflowWrap: 'anywhere', userSelect: 'all' }}>{created.token}</Code>
            <Group gap="xs">
              <Button size="xs" leftSection={<IconCopy size={14} />} onClick={() => {
                void navigator.clipboard.writeText(created.token).then(() => setCopyError('')).catch(() => setCopyError('Copy failed. Select the token above manually.'));
              }}>Copy token</Button>
              <Button size="xs" variant="subtle" onClick={() => setCreated(null)}>I have saved it</Button>
            </Group>
            {copyError ? <Text size="xs" c="red">{copyError}</Text> : null}
          </Stack>
        </Alert>
      ) : null}
      <Paper className="forge-card" p="md">
        <Group align="end" gap="sm">
          <TextInput label="Token name" value={name} onChange={(event) => setName(event.currentTarget.value)} maxLength={160} style={{ flex: 1, minWidth: 220 }} />
          <Button leftSection={<IconPlus size={16} />} loading={creating} disabled={!name.trim() || !!created} onClick={() => void createToken()}>Create token</Button>
        </Group>
        {createError ? <Text size="sm" c="red" mt="sm">{createError}</Text> : null}
        <Text size="xs" c="dimmed" mt="xs">The token expires after 30 days and has your current permissions. Use a dedicated account with provision.read and provision.run for generation.</Text>
      </Paper>
      {tokens.error ? <Alert color="red" title="Tokens could not load">{tokens.error.message} <Button size="xs" variant="subtle" onClick={() => void tokens.refetch()}>Retry</Button></Alert> : null}
      <Paper className="forge-card" p={0}>
        <Table verticalSpacing="sm" horizontalSpacing="md">
          <Table.Thead><Table.Tr><Table.Th>Name</Table.Th><Table.Th>Prefix</Table.Th><Table.Th>Last used</Table.Th><Table.Th>Expires</Table.Th><Table.Th>Status</Table.Th><Table.Th /></Table.Tr></Table.Thead>
          <Table.Tbody>
            {(tokens.data || []).map((token) => (
              <Table.Tr key={token.id}>
                <Table.Td><Group gap="xs"><IconKey size={15} /><Text fw={600}>{token.name}</Text></Group></Table.Td>
                <Table.Td><Code>{token.tokenPrefix}…</Code></Table.Td>
                <Table.Td>{token.lastUsedAt ? new Date(token.lastUsedAt).toLocaleString() : 'Never'}</Table.Td>
                <Table.Td>{token.expiresAt ? new Date(token.expiresAt).toLocaleDateString() : 'No expiry'}</Table.Td>
                <Table.Td><Badge color={token.revokedAt || (token.expiresAt && new Date(token.expiresAt) < new Date()) ? 'gray' : 'green'} variant="light">{token.revokedAt ? 'Revoked' : token.expiresAt && new Date(token.expiresAt) < new Date() ? 'Expired' : 'Active'}</Badge></Table.Td>
                <Table.Td>{!token.revokedAt ? <Button size="compact-xs" variant="subtle" color="red" leftSection={<IconTrash size={14} />} loading={revoke.isPending} onClick={() => void revokeToken(token)}>Revoke</Button> : null}</Table.Td>
              </Table.Tr>
            ))}
            {!tokens.isLoading && !tokens.data?.length ? <Table.Tr><Table.Td colSpan={6}><Text size="sm" c="dimmed" ta="center" py="md">No API tokens yet.</Text></Table.Td></Table.Tr> : null}
          </Table.Tbody>
        </Table>
      </Paper>
      {revoke.error ? <Text size="sm" c="red">{revoke.error.message}</Text> : null}
    </Stack>
  );
}
