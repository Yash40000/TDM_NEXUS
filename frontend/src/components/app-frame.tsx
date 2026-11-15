'use client';

import type { ReactNode } from 'react';
import { usePathname } from 'next/navigation';

import { ForgeAppShell } from '@/components/app-shell';
import { InsuranceSimulationFrame } from '@/features/guidewire/insurance-simulation-frame';

export function AppFrame({ children }: { children: ReactNode }) {
  const pathname = usePathname();
  if (pathname === '/login') return children;
  if (pathname === '/insurance-sim' || pathname.startsWith('/insurance-sim/')) {
    return <InsuranceSimulationFrame>{children}</InsuranceSimulationFrame>;
  }
  return <ForgeAppShell>{children}</ForgeAppShell>;
}
