'use client';

import { useEffect, type ReactNode } from 'react';
import { Center, Loader, Stack, Text } from '@mantine/core';
import { usePathname, useRouter } from 'next/navigation';
import { useQuery } from '@tanstack/react-query';
import { apiFetch } from '@/lib/api';
import { keys } from '@/lib/keys';
import type { AuthMe } from '@/lib/use-permissions';

/** The fictional insurer has its own chrome but shares the platform's authenticated session. */
export function InsuranceSimulationFrame({ children }: { children: ReactNode }) {
  const pathname = usePathname();
  const router = useRouter();
  const session = useQuery({
    queryKey: keys.auth.me,
    queryFn: () => apiFetch<AuthMe>('/api/auth/me'),
    retry: false
  });

  useEffect(() => {
    if (!session.isSuccess || session.data?.authenticated) return;
    const next = `${pathname}${window.location.search}`;
    router.replace(`/login?next=${encodeURIComponent(next)}`);
  }, [pathname, router, session.data?.authenticated, session.isSuccess]);

  if (!session.data?.authenticated) {
    return <Center component="main" h="100vh" role="status" aria-live="polite">
      <Stack align="center" gap="xs"><Loader size="sm" />
        <Text size="sm" c="dimmed">{session.isError ? 'Unable to verify your session' : session.isPending ? 'Verifying session' : 'Returning to sign in'}</Text>
      </Stack>
    </Center>;
  }
  return <>{children}</>;
}
