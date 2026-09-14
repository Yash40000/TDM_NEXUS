'use client';

import { Alert, Badge, Button, Group, Loader, Stack, Text, UnstyledButton } from '@mantine/core';
import { IconBrandOpenai, IconPlus } from '@tabler/icons-react';
import { useQuery } from '@tanstack/react-query';
import { apiFetch } from '@/lib/api';
import type { AgentProvider } from './types';

export function ModelProviderIcon({ provider }: { provider: string }) {
  return <span className={`flow-provider-icon is-${provider}`} aria-hidden="true">{provider === 'openai' ? <IconBrandOpenai size={25} /> : <span>g</span>}</span>;
}

/** Only the server's runnable adapters are offered. Presets are not an account entitlement list. */
export function FlowModelBrowser({ search = '', onChoose }: { search?: string; onChoose: (provider: AgentProvider['id'], model: string) => void }) {
  const query = useQuery({ queryKey: ['api-flows', 'agent-providers'], queryFn: () => apiFetch<{ providers: AgentProvider[] }>('/api/api-flows/agent-providers') });
  if (query.isPending) return <Loader size="sm" aria-label="Loading model catalog" />;
  if (query.isError) return <Alert color="red">Model catalog could not load.<Button variant="subtle" size="xs" onClick={() => void query.refetch()}>Retry model catalog</Button></Alert>;
  const needle = search.trim().toLowerCase();
  const providers = (query.data?.providers || []).filter(provider => provider.available);
  const matches = providers.flatMap(provider => provider.models.filter(model => `${provider.label} ${model}`.toLowerCase().includes(needle)).map(model => ({ provider, model })));
  return <Stack gap="xs" aria-label="Model catalog">
    <Text size="xs" c="dimmed">Supported providers and model presets. Availability depends on your provider account. Keys are entered only at launch.</Text>
    {matches.map(({ provider, model }) => <UnstyledButton key={`${provider.id}:${model}`} className="flow-model-choice" aria-label={`Add ${provider.label} model ${model}`} onClick={() => onChoose(provider.id, model)}>
      <ModelProviderIcon provider={provider.id} /><span><strong>{model}</strong><small>{provider.label}</small></span><IconPlus size={16} />
    </UnstyledButton>)}
    {!matches.length ? <Text size="sm" c="dimmed">No presets match. You can enter another model ID for a supported provider below.</Text> : null}
    <Group gap={6} mt="xs">{providers.map(provider => <Button key={provider.id} variant="default" size="xs" leftSection={<ModelProviderIcon provider={provider.id} />} onClick={() => onChoose(provider.id, '')}>Other {provider.label} model</Button>)}</Group>
    <Badge variant="light" color="gray" size="xs">Session-only credentials</Badge>
  </Stack>;
}
