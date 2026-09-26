'use client';
import { useState } from 'react';
import { useRouter, useSearchParams } from 'next/navigation';
import { Tabs, Title } from '@mantine/core';
import { IconShieldCheck, IconCode, IconScript } from '@tabler/icons-react';
import { MaskingPoliciesPage } from './masking-policies-page';
import { MaskingStudioPage } from './masking-studio-page';
import { MaskingScriptsPage } from './masking-scripts-page';
import { MaskingWorkspaceContext, type MaskingTab } from './workspace-context';
import styles from './masking-workspace.module.css';

export function MaskingWorkspace() {
  const router = useRouter();
  const params = useSearchParams();
  const selected = params.get('tab');
  const tab: MaskingTab = selected === 'functions' || selected === 'scripts' ? selected : 'policies';
  const [visited, setVisited] = useState<MaskingTab[]>([tab]);
  if (!visited.includes(tab)) setVisited([...visited, tab]);
  const navigate = (next: MaskingTab) => {
    const query = new URLSearchParams(params.toString());
    if (next === 'policies') query.delete('tab'); else query.set('tab', next);
    router.push(`/masking${query.size ? `?${query}` : ''}`, { scroll: false });
  };
  return <MaskingWorkspaceContext.Provider value={{ tab, navigate }}>
    <main className={`forge-page ${styles.workspace}`}>
      <Tabs value={tab} onChange={value => { if (value) navigate(value as MaskingTab); }} keepMounted>
        <div className={styles.header}><Title order={1} size="h3">Data Masking</Title>
        <Tabs.List aria-label="Masking workspace" className={styles.tabs}>
          <Tabs.Tab value="policies" leftSection={<IconShieldCheck size={16} />}>Masking policies</Tabs.Tab>
          <Tabs.Tab value="functions" leftSection={<IconCode size={16} />}>Masking functions</Tabs.Tab>
          <Tabs.Tab value="scripts" leftSection={<IconScript size={16} />}>Custom scripts</Tabs.Tab>
        </Tabs.List>
        </div>
        <Tabs.Panel value="policies" pt="xs" className={styles.panel}>{visited.includes('policies') && <MaskingPoliciesPage embedded />}</Tabs.Panel>
        <Tabs.Panel value="functions" pt="xs" className={styles.panel}>{visited.includes('functions') && <MaskingStudioPage embedded />}</Tabs.Panel>
        <Tabs.Panel value="scripts" pt="xs" className={styles.panel}>{visited.includes('scripts') && <MaskingScriptsPage embedded />}</Tabs.Panel>
      </Tabs>
    </main>
  </MaskingWorkspaceContext.Provider>;
}
