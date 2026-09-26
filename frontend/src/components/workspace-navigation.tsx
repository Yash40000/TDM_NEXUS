'use client';

import { useCallback, useEffect, useId, useMemo, useRef, useState, useSyncExternalStore } from 'react';
import Link from 'next/link';
import { useRouter } from 'next/navigation';
import { ActionIcon, Badge, Button, Group, Menu, Modal, NavLink, ScrollArea, Stack, Text, TextInput, Tooltip, UnstyledButton } from '@mantine/core';
import { IconChevronDown, IconChevronRight, IconClock, IconLayoutSidebarLeftCollapse, IconLayoutSidebarLeftExpand, IconSearch, IconStar, IconStarFilled } from '@tabler/icons-react';
import { canonicalNavigationPath, matchesNavigationPath, type NavigationGroup, type NavigationItem } from './navigation-model';
import styles from './workspace-navigation.module.css';

type Preferences = { favorites: string[]; recent: string[]; expanded: Record<string, boolean>; lastPath?: string };
const memoryPreferences = new Map<string, string>();
const preferencesEvent = 'scenara-navigation-preferences';
function readPreferences(key: string) {
  if (memoryPreferences.has(key)) return memoryPreferences.get(key)!;
  try { return localStorage.getItem(key) || '{}'; } catch { return '{}'; }
}
function writePreferences(key: string, value: Preferences) {
  const serialized = JSON.stringify(value);
  try { localStorage.setItem(key, serialized); memoryPreferences.delete(key); }
  catch { memoryPreferences.set(key, serialized); }
  window.dispatchEvent(new Event(preferencesEvent));
}
function subscribePreferences(notify: () => void) {
  window.addEventListener('storage', notify);
  window.addEventListener(preferencesEvent, notify);
  return () => { window.removeEventListener('storage', notify); window.removeEventListener(preferencesEvent, notify); };
}
// Curated task vocabulary, not AI suggestions or access to protected resources.
const aliases: Record<string, string> = {
  '/datasources': 'connect database oracle postgres credentials connections',
  '/data-explorer': 'browse tables query sql records',
  '/entity-architecture': 'compose design graph canvas relationship tables application',
  '/business-entities': 'saved entity library lifecycle members',
  '/synthetic': 'generate records generators synthetic data',
  '/pii-discovery': 'find sensitive personal information scan classify',
  '/masking': 'mask XML JSON fields rules functions masking studio policies scripts Lua',
  '/temenos-masking': 'temenos tafj transact oracle XML customer account',
  '/unstructured-masking': 'unstructured masking mask documents files text',
  '/run-diagnostics': 'find logs error trace debug failed run troubleshooting',
  '/audit': 'audit trail who changed history governance',
  '/self-service': 'request extract download spreadsheet requirements mine data',
  '/test-data': 'request data provisioning request form',
  '/datascope': 'subset filter extract load saved jobs',
  '/virtualization': 'snapshot bookmark reserve release rewind refresh environments',
  '/cdc': 'change data capture sync replication',
  '/flow-studio': 'api http rest web services flow automation',
  '/agent-studio': 'ai agent model rag prompt memory chatbot flow',
  '/test-studio': 'bdd given when then feature business requirements test cases',
  '/test-library': 'playwright selenium performance automation testing projects',
  '/intelligence-store': 'knowledge documents rag search data store',
  '/mapping-designer': 'source target column mapping',
  '/access-control': 'users roles groups permissions security'
};

export function WorkspaceNavigation({ userKey, pathname, groups, home, collapsed, onToggle, onNavigate }: {
  userKey: string; pathname: string; groups: NavigationGroup[]; home?: NavigationItem;
  collapsed: boolean; onToggle: () => void; onNavigate: () => void;
}) {
  const router = useRouter();
  const uid = useId();
  const [opened, setOpened] = useState(false);
  const [search, setSearch] = useState('');
  const resultsRef = useRef<HTMLDivElement>(null);
  const recordedVisit = useRef('');
  const items = [...(home ? [home] : []), ...groups.flatMap(g => g.items)];
  const allowedKey = items.map(i => i.href).join('|');
  const groupKey = groups.map(g => `${g.label}:${g.items.map(i => i.href).join(',')}`).join('|');
  const storageKey = `scenara.navigation.v1.${encodeURIComponent(userKey)}`;
  const snapshot = useSyncExternalStore(subscribePreferences, useCallback(() => readPreferences(storageKey), [storageKey]), () => '{}');
  const activeItem = items.find(i => matchesNavigationPath(pathname, i.href));
  const activeGroup = groups.find(g => g.items.some(i => matchesNavigationPath(pathname, i.href)))?.label;

  const preferences = useMemo<Preferences>(() => {
    const allowed = new Set(allowedKey.split('|'));
    const labels = new Set(groupKey.split('|').map(g => g.split(':')[0]));
    let next: Preferences = { favorites: [], recent: [], expanded: {} };
    try {
      const stored = JSON.parse(snapshot);
      const clean = (list: unknown, limit: number): string[] => Array.isArray(list)
        ? [...new Set(list.filter((v): v is string => typeof v === 'string').map(canonicalNavigationPath).filter(v => allowed.has(v)))].slice(0, limit) : [];
      const expanded = Object.fromEntries(Object.entries(stored?.expanded || {}).filter(([key, value]) => labels.has(key) && typeof value === 'boolean')) as Record<string, boolean>;
      next = { favorites: clean(stored?.favorites, 8), recent: clean(stored?.recent, 6), expanded, lastPath: stored?.lastPath };
    } catch { /* Storage may be disabled or corrupted; navigation still works. */ }
    return next;
  }, [snapshot, allowedKey, groupKey]);

  useEffect(() => {
    // Avoid writing the server hydration snapshot over existing browser preferences.
    if (snapshot !== readPreferences(storageKey)) return;
    // Record navigation once, not on every storage notification. Two tabs may be
    // on different pages; they must not continuously overwrite each other's history.
    const visit = `${storageKey}|${pathname}|${allowedKey}`;
    if (recordedVisit.current === visit) return;
    recordedVisit.current = visit;
    const next = { ...preferences, expanded: { ...preferences.expanded } };
    const current = allowedKey.split('|').find(href => matchesNavigationPath(pathname, href));
    if (current) {
      next.recent = [current, ...next.recent.filter(href => href !== current)].slice(0, 6);
      if (activeGroup && next.lastPath !== current) next.expanded[activeGroup] = true;
      next.lastPath = current;
    }
    if (JSON.stringify(next) !== snapshot) writePreferences(storageKey, next);
  }, [storageKey, pathname, allowedKey, activeGroup, preferences, snapshot]);

  useEffect(() => {
    const shortcut = (event: KeyboardEvent) => {
      if ((event.ctrlKey || event.metaKey) && event.key.toLowerCase() === 'k' && !event.altKey) {
        event.preventDefault(); setSearch(''); setOpened(value => !value);
      }
    };
    window.addEventListener('keydown', shortcut);
    return () => window.removeEventListener('keydown', shortcut);
  }, []);

  const update = (change: (value: Preferences) => Preferences) => writePreferences(storageKey, change(preferences));
  const favorite = (href: string) => update(p => ({ ...p, favorites: p.favorites.includes(href) ? p.favorites.filter(f => f !== href) : [...p.favorites, href].slice(0, 8) }));
  const openSearch = () => { setSearch(''); setOpened(true); };
  const navigate = () => { setOpened(false); onNavigate(); };
  const byPath = (paths: string[]) => paths.flatMap(path => items.find(i => i.href === path) || []);
  const favorites = byPath(preferences.favorites);
  const recent = byPath(preferences.recent).filter(i => i.href !== activeItem?.href).slice(0, 3);
  const terms = search.toLowerCase().trim().split(/\s+/).filter(Boolean);
  const results = items.filter(i => terms.every(term => `${i.label} ${i.href} ${aliases[i.href] || ''}`.toLowerCase().includes(term)));
  const regularGroups = groups.filter(g => g.label !== 'Administration');
  const adminGroup = groups.find(g => g.label === 'Administration');

  function pageLink(item: NavigationItem, pinnable = false) {
    const pinned = preferences.favorites.includes(item.href);
    return <div key={item.href} className={styles.row}>
      <Tooltip label={item.label} disabled={!collapsed} position="right" withinPortal>
        <NavLink component={Link} href={item.href} label={collapsed ? '' : item.label}
          aria-label={item.label} aria-current={matchesNavigationPath(pathname, item.href) ? 'page' : undefined}
          active={matchesNavigationPath(pathname, item.href)} leftSection={<item.icon size={18}/>}
          className={`forge-nav-link ${styles.link}`} onClick={navigate}/>
      </Tooltip>
      {pinnable && !collapsed && <Tooltip label={pinned ? 'Remove favorite' : favorites.length >= 8 ? 'Limit: 8 favorites' : 'Add favorite'}>
        <ActionIcon variant="subtle" color={pinned ? 'yellow' : 'gray'} size="sm" className={styles.pin}
          aria-label={`${pinned ? 'Unpin' : 'Pin'} ${item.label}`} aria-pressed={pinned}
          disabled={!pinned && favorites.length >= 8} onClick={() => favorite(item.href)}>
          {pinned ? <IconStarFilled size={14}/> : <IconStar size={14}/>}
        </ActionIcon>
      </Tooltip>}
    </div>;
  }

  function groupMenu(group: NavigationGroup) {
    const Icon = group.items[0].icon;
    return <Menu key={group.label} position="right-start" withinPortal width={260}>
      <Menu.Target><Tooltip label={group.label} position="right"><ActionIcon variant={activeGroup === group.label ? 'light' : 'subtle'} size={40} color={activeGroup === group.label ? 'blue' : 'gray'} aria-label={group.label} className={styles.railButton}><Icon size={20}/></ActionIcon></Tooltip></Menu.Target>
      <Menu.Dropdown><Menu.Label>{group.label}</Menu.Label>{group.items.map(item => <Menu.Item component={Link} href={item.href} key={item.href} leftSection={<item.icon size={16}/>} aria-current={matchesNavigationPath(pathname, item.href) ? 'page' : undefined} onClick={navigate}>{item.label}</Menu.Item>)}</Menu.Dropdown>
    </Menu>;
  }

  function groupSection(group: NavigationGroup) {
    if (collapsed) return groupMenu(group);
    const expanded = preferences.expanded[group.label] ?? group.label === activeGroup;
    const id = `${uid}-${group.label.replaceAll(' ', '-')}`;
    return <section key={group.label} className={styles.group} aria-label={group.label}>
      <UnstyledButton className={styles.groupButton} aria-expanded={expanded} aria-controls={id}
        onClick={() => update(p => ({ ...p, expanded: { ...p.expanded, [group.label]: !expanded } }))}>
        <Text size="xs" fw={750}>{group.label}</Text>{expanded ? <IconChevronDown size={14}/> : <IconChevronRight size={14}/>}
      </UnstyledButton>
      <div id={id} hidden={!expanded}>{group.items.map(i => pageLink(i, true))}</div>
    </section>;
  }

  return <>
    <Group justify={collapsed ? 'center' : 'space-between'} gap={4} mb={6}>
      {!collapsed && <Text size="xs" fw={750} c="dimmed">WORKSPACE</Text>}
      <Tooltip label={collapsed ? 'Expand sidebar' : 'Shrink sidebar'} position="right"><ActionIcon visibleFrom="md" variant="subtle" color="gray" aria-label={collapsed ? 'Expand sidebar' : 'Shrink sidebar'} onClick={onToggle}>{collapsed ? <IconLayoutSidebarLeftExpand size={18}/> : <IconLayoutSidebarLeftCollapse size={18}/>}</ActionIcon></Tooltip>
    </Group>
    <Tooltip label="Search navigation · Ctrl+K" position="right" disabled={!collapsed}>
      <Button variant="default" size="xs" mb="xs" className={styles.searchButton} aria-label="Search navigation" onClick={openSearch} leftSection={collapsed ? undefined : <IconSearch size={15}/>}>
        {collapsed ? <IconSearch size={18}/> : <Group gap={8}><span>Find a page</span><Text span size="xs" c="dimmed">Ctrl K</Text></Group>}
      </Button>
    </Tooltip>
    <div className={`forge-nav-scroll ${collapsed ? styles.rail : ''}`}>
      {home && pageLink(home)}
      {favorites.length > 0 && <section aria-label="Favorites" className={styles.shortcuts}>{!collapsed && <Text size="xs" c="dimmed" fw={700} mb={4}><IconStar size={12}/> Favorites</Text>}{favorites.map(i => pageLink(i, true))}</section>}
      {!collapsed && recent.length > 0 && <section aria-label="Recent pages" className={styles.shortcuts}><Group justify="space-between"><Text size="xs" c="dimmed" fw={700}><IconClock size={12}/> Recent pages</Text><Button variant="subtle" color="gray" size="compact-xs" aria-label="Clear recent pages" onClick={() => update(p => ({ ...p, recent: [] }))}>Clear</Button></Group>{recent.map(i => pageLink(i))}</section>}
      {regularGroups.map(groupSection)}
      {!collapsed && !favorites.length && <Text size="xs" c="dimmed" className={styles.hint}>Open a group and use ☆ to pin a page.</Text>}
    </div>
    {adminGroup && <div className={`${styles.footer} ${collapsed ? styles.rail : ''}`}>{collapsed ? groupMenu(adminGroup) : <><Text size="xs" c="dimmed" fw={700} mb={4}>Administration</Text>{adminGroup.items.map(i => pageLink(i))}</>}</div>}
    <Modal opened={opened} onClose={() => setOpened(false)} title="Go to a page" size="lg" centered>
      <Stack gap="sm">
        <TextInput data-autofocus aria-label="Search pages and tasks" placeholder="Try ‘mask XML’, ‘generate records’ or ‘find logs’" leftSection={<IconSearch size={17}/>} value={search}
          onChange={e => setSearch(e.currentTarget.value)} onKeyDown={e => {
            if (e.key === 'ArrowDown') { e.preventDefault(); resultsRef.current?.querySelector<HTMLAnchorElement>('a')?.focus(); }
            if (e.key === 'Enter' && results[0]) { e.preventDefault(); navigate(); router.push(results[0].href); }
          }}/>
        <Group justify="space-between"><Text size="xs" c="dimmed">Pages you have access to · ↑ ↓ to browse · Enter to open</Text><Badge color="gray" size="xs">{results.length} results</Badge></Group>
        <ScrollArea.Autosize mah="55vh"><div ref={resultsRef} onKeyDown={e => {
          if (!['ArrowDown', 'ArrowUp'].includes(e.key)) return;
          const links = Array.from(resultsRef.current?.querySelectorAll<HTMLAnchorElement>('a') || []);
          const index = links.indexOf(document.activeElement as HTMLAnchorElement);
          if (index < 0) return;
          e.preventDefault(); links[(index + (e.key === 'ArrowDown' ? 1 : -1) + links.length) % links.length]?.focus();
        }}>
          {results.map(item => <div className={styles.result} key={item.href}>
            <UnstyledButton component={Link} href={item.href} onClick={navigate} className={styles.resultLink}><item.icon size={20}/><div><Text size="sm" fw={650}>{item.label}</Text><Text size="xs" c="dimmed">{groups.find(g => g.items.some(i => i.href === item.href))?.label || 'Home'}</Text></div></UnstyledButton>
            <ActionIcon variant="subtle" color={preferences.favorites.includes(item.href) ? 'yellow' : 'gray'} aria-label={`${preferences.favorites.includes(item.href) ? 'Unpin' : 'Pin'} ${item.label}`} disabled={!preferences.favorites.includes(item.href) && favorites.length >= 8} onClick={() => favorite(item.href)}>{preferences.favorites.includes(item.href) ? <IconStarFilled size={16}/> : <IconStar size={16}/>}</ActionIcon>
          </div>)}
          {!results.length && <Text p="lg" ta="center" c="dimmed">No matching pages. Try a shorter task or page name.</Text>}
        </div></ScrollArea.Autosize>
        <Text size="xs" c="dimmed">Favorites and recent pages stay in this browser for your account. Search does not search records or credentials.</Text>
      </Stack>
    </Modal>
  </>;
}
