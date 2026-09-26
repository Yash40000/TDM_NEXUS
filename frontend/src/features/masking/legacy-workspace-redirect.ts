import { redirect } from 'next/navigation';
import type { MaskingTab } from './workspace-context';
export async function redirectMasking(tab: MaskingTab, searchParams: Promise<Record<string, string | string[] | undefined>>) {
  const query = new URLSearchParams();
  for (const [key, value] of Object.entries(await searchParams)) {
    if (key === 'tab' || value == null) continue;
    for (const item of Array.isArray(value) ? value : [value]) query.append(key, item);
  }
  if (tab !== 'policies') query.set('tab', tab);
  redirect(`/masking${query.size ? `?${query}` : ''}`);
}
