'use client';

import { useEffect, useMemo } from 'react';
import type { ReactNode } from 'react';
import {
  AppShell as MantineAppShell,
  Avatar,
  Burger,
  Button,
  Center,
  Group,
  Loader,
  Menu,
  Stack,
  Text,
  useComputedColorScheme,
  useMantineColorScheme
} from '@mantine/core';
import { useDisclosure, useLocalStorage, useMediaQuery } from '@mantine/hooks';
import { IconChevronDown, IconDeviceDesktop, IconLockAccess, IconLogout, IconMoon, IconPalette, IconBallFootball, IconSun } from '@tabler/icons-react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { usePathname, useRouter } from 'next/navigation';

import { apiFetch, apiPost } from '@/lib/api';
import { keys } from '@/lib/keys';
import { FORGE_THEME_KEY, forgeThemes, isForgeTheme, themeFor, type ForgeTheme } from '@/lib/themes';

import { navigationGroups, overviewItem, permissionForPath, type PermissionRequirement } from './navigation-model';
import { WorkspaceNavigation } from './workspace-navigation';
import { BrandMark } from '@/components/brand-mark';

const SHELL_COLLAPSED_KEY = 'forgetdm.shell.collapsed';

export function ForgeAppShell({ children }: { children: ReactNode }) {
  const pathname = usePathname();
  const router = useRouter();
  const queryClient = useQueryClient();
  const { colorScheme, setColorScheme } = useMantineColorScheme();
  const computedColorScheme = useComputedColorScheme('light', { getInitialValueInEffect: true });
  const [storedForgeTheme, setForgeThemeState] = useLocalStorage<ForgeTheme>({
    key: FORGE_THEME_KEY,
    defaultValue: 'default'
  });
  const forgeTheme = isForgeTheme(storedForgeTheme) ? storedForgeTheme : 'default';
  const [standardCollapsed, setNavCollapsed] = useLocalStorage<boolean>({
    key: SHELL_COLLAPSED_KEY,
    defaultValue: false
  });
  const [canvasCompact, setCanvasCompact] = useLocalStorage<boolean>({ key: 'scenara.navigation.canvasCompact', defaultValue: true });
  const desktop = useMediaQuery('(min-width: 62em)');
  const canvasPage = ['/entity-architecture', '/flow-studio', '/agent-studio', '/mapping-designer'].some(path => pathname === path || pathname.startsWith(path + '/'));
  const navCollapsed = !!desktop && (canvasPage ? canvasCompact : standardCollapsed);
  const [mobileOpened, mobileNav] = useDisclosure(false);
  const meQuery = useQuery({
    queryKey: keys.auth.me,
    queryFn: () => apiFetch<AuthMe>('/api/auth/me'),
    retry: false
  });

  const user = meQuery.data?.authenticated ? meQuery.data.user : null;
  const perms = user?.permissions ?? [];
  const isAdmin = perms.includes('admin.all');
  const canAccess = (requirement: PermissionRequirement) => {
    if (!requirement.permissions.length) return false;
    if (isAdmin) return true;
    return requirement.mode === 'ALL'
      ? requirement.permissions.every((permission) => perms.includes(permission))
      : requirement.permissions.some((permission) => perms.includes(permission));
  };
  const canAccessPage = canAccess(permissionForPath(pathname));
  const visibleNavigationGroups = navigationGroups
    .map((group) => ({ ...group, items: group.items.filter((item) => canAccess(item.permission)) }))
    .filter((group) => group.items.length > 0);
  const displayName = user?.displayName || user?.username || 'User';
  const initials = initialsFor(displayName);
  const themeLabel = colorScheme === 'auto' ? 'System' : computedColorScheme === 'dark' ? 'Dark' : 'Light';
  const activeForgeTheme = useMemo(() => themeFor(forgeTheme), [forgeTheme]);

  useEffect(() => {
    setColorScheme(themeFor(forgeTheme).mode);
  }, [forgeTheme, setColorScheme]);

  useEffect(() => {
    document.documentElement.dataset.forgeSection = sectionForPath(pathname);
  }, [pathname]);

  const setForgeTheme = (nextTheme: ForgeTheme) => {
    const definition = themeFor(nextTheme);
    setForgeThemeState(nextTheme);
    setColorScheme(definition.mode);
  };

  const toggleNav = () => {
    if (canvasPage) setCanvasCompact(current => !current);
    else setNavCollapsed(current => !current);
  };

  useEffect(() => {
    if (forgeTheme === 'default') {
      delete document.documentElement.dataset.forgeTheme;
    } else {
      document.documentElement.dataset.forgeTheme = forgeTheme;
    }
  }, [forgeTheme]);

  useEffect(() => {
    if (!meQuery.isSuccess || meQuery.data?.authenticated) return;
    const next = encodeURIComponent(pathname || '/');
    router.replace(`/login?next=${next}`);
  }, [meQuery.data?.authenticated, meQuery.isSuccess, pathname, router]);

  const signOut = async () => {
    try {
      await apiPost('/api/auth/logout', {});
    } finally {
      queryClient.clear();
      router.replace('/login');
    }
  };

  // Never render protected page content until the session check has positively authenticated the
  // caller. This also covers browser-history restoration after logout: the shell may be restored
  // before /api/auth/me resolves, but its protected children remain outside the rendered tree.
  if (!user) {
    return (
      <Center component="main" h="100vh" role="status" aria-live="polite">
        <Stack align="center" gap="xs">
          <Loader size="sm" />
          <Text size="sm" c="dimmed">
            {meQuery.isError
              ? 'Unable to verify the current session'
              : meQuery.isPending
                ? 'Verifying session'
                : 'Returning to sign in'}
          </Text>
        </Stack>
      </Center>
    );
  }

  return (
    <MantineAppShell
      className={`forge-shell ${navCollapsed ? 'is-nav-collapsed' : ''}`}
      header={{ height: 58 }}
      navbar={{ width: navCollapsed ? 74 : 246, breakpoint: 'md', collapsed: { mobile: !mobileOpened } }}
      padding={0}
    >
      <MantineAppShell.Header px="md" className="forge-shell-header">
        <Group h="100%" justify="space-between" wrap="nowrap" className="forge-shell-header-inner">
          <Group gap="sm" wrap="nowrap" className="forge-shell-brand-group">
            <Burger opened={mobileOpened} onClick={mobileNav.toggle} hiddenFrom="md" size="sm" aria-label={mobileOpened ? 'Close navigation' : 'Open navigation'} />
            <BrandMark />
            <div className="forge-brand-copy">
              <Text fw={800} size="sm" className="forge-brand-name">
                <span className="forge-brand-name-prefix">TDM </span>Nexus
              </Text>
              <Text size="xs" c="dimmed">
                A test data management tool
              </Text>
            </div>
          </Group>
          <Group gap="xs" wrap="nowrap" className="forge-shell-actions">
            <Menu width={270} position="bottom-end" withinPortal>
              <Menu.Target>
                <Button
                  variant="default"
                  size="xs"
                  leftSection={forgeTheme === 'soccer' || forgeTheme === 'soccer-pro' ? <IconBallFootball size={15} /> : <IconPalette size={15} />}
                  rightSection={<IconChevronDown size={13} />}
                >
                  <span className="forge-theme-button-label">{activeForgeTheme.label}</span>
                </Button>
              </Menu.Target>
              <Menu.Dropdown>
                <Menu.Label>TDM Nexus theme</Menu.Label>
                {forgeThemes.map((theme) => (
                  <Menu.Item
                    key={theme.value}
                    leftSection={theme.value === 'soccer' || theme.value === 'soccer-pro' ? <IconBallFootball size={15} /> : <IconPalette size={15} />}
                    rightSection={
                      forgeTheme === theme.value ? (
                        <Text size="xs" fw={700} c="blue">
                          Active
                        </Text>
                      ) : null
                    }
                    onClick={() => setForgeTheme(theme.value)}
                  >
                    <div>
                      <Text size="sm" fw={650}>
                        {theme.label}
                      </Text>
                      <Text size="xs" c="dimmed">
                        {theme.description}
                      </Text>
                    </div>
                  </Menu.Item>
                ))}
                <Menu.Divider />
                <Menu.Label>Color mode</Menu.Label>
                <Menu.Item leftSection={<IconSun size={15} />} onClick={() => setColorScheme('light')}>
                  Light ({themeLabel === 'Light' ? 'active' : 'manual'})
                </Menu.Item>
                <Menu.Item leftSection={<IconMoon size={15} />} onClick={() => setColorScheme('dark')}>
                  Dark ({themeLabel === 'Dark' ? 'active' : 'manual'})
                </Menu.Item>
                <Menu.Item leftSection={<IconDeviceDesktop size={15} />} onClick={() => setColorScheme('auto')}>
                  System
                </Menu.Item>
              </Menu.Dropdown>
            </Menu>
            <Menu width={230} position="bottom-end" withinPortal>
              <Menu.Target>
                <Button variant="subtle" color="gray" size="xs" rightSection={<IconChevronDown size={13} />}>
                  <Group gap={8} wrap="nowrap">
                    <Avatar size={24} radius="xl" color="blue">
                      {initials}
                    </Avatar>
                    <Text size="xs" fw={650} className="forge-shell-user-name">
                      {displayName}
                    </Text>
                  </Group>
                </Button>
              </Menu.Target>
              <Menu.Dropdown>
                <Menu.Label>Signed in</Menu.Label>
                <div className="forge-user-menu-summary">
                  <Text size="sm" fw={650}>
                    {displayName}
                  </Text>
                  <Text size="xs" c="dimmed">
                    {user?.username || 'Current session'}
                  </Text>
                </div>
                <Menu.Divider />
                <Menu.Item color="red" leftSection={<IconLogout size={15} />} onClick={signOut}>
                  Sign out
                </Menu.Item>
              </Menu.Dropdown>
            </Menu>
          </Group>
          <Text size="xs" c="dimmed" className="forge-shell-backend-label">
            Spring Boot API
          </Text>
        </Group>
      </MantineAppShell.Header>
      <MantineAppShell.Navbar p={navCollapsed ? 8 : 'sm'} className="forge-shell-navbar">
        <WorkspaceNavigation
          key={user.username || 'current-user'}
          userKey={user.username || 'current-user'}
          pathname={pathname}
          groups={visibleNavigationGroups}
          home={canAccess(overviewItem.permission) ? overviewItem : undefined}
          collapsed={navCollapsed}
          onToggle={toggleNav}
          onNavigate={mobileNav.close}
        />
      </MantineAppShell.Navbar>
      <MantineAppShell.Main>{canAccessPage ? children : <AccessDenied />}</MantineAppShell.Main>
    </MantineAppShell>
  );
}

function AccessDenied() {
  return (
    <Center component="section" mih="calc(100vh - 58px)" px="md" role="alert">
      <Stack align="center" gap="xs" maw={480} ta="center">
        <IconLockAccess size={36} aria-hidden="true" />
        <Text component="h1" size="xl" fw={800}>
          Access denied
        </Text>
        <Text c="dimmed">Your account does not have permission to view this page.</Text>
      </Stack>
    </Center>
  );
}

function sectionForPath(pathname: string) {
  if (pathname === '/') return 'dashboard';
  if (pathname.startsWith('/datasources')) return 'datasources';
  if (pathname.startsWith('/data-explorer')) return 'datasources';
  if (pathname.startsWith('/topology')) return 'mapping';
  if (pathname.startsWith('/entity-architecture')) return 'business';
  if (pathname.startsWith('/flow-studio')) return 'business';
  if (pathname.startsWith('/agent-studio')) return 'business';
  if (pathname.startsWith('/test-library')) return 'business';
  if (pathname.startsWith('/intelligence-store')) return 'mapping';
  if (pathname.startsWith('/pii-discovery')) return 'pii';
  if (pathname.startsWith('/masking')) return 'masking';
  if (pathname.startsWith('/unstructured-masking')) return 'masking';
  if (pathname.startsWith('/mapping-designer') || pathname.startsWith('/auto-provision')) return 'mapping';
  if (pathname.startsWith('/copybook-studio')) return 'mainframe-copybook';
  if (pathname.startsWith('/mainframe-files')) return 'mainframe-files';
  if (pathname.startsWith('/mf-file-generator')) return 'mainframe-generator';
  if (pathname.startsWith('/datascope')) return 'datascope';
  if (pathname.startsWith('/schema-drift')) return 'datascope';
  if (pathname.startsWith('/self-service')) return 'datascope';
  if (pathname.startsWith('/automation')) return 'default';
  if (pathname.startsWith('/synthetic')) return 'synthetic';
  if (pathname.startsWith('/business-entities')) return 'business';
  return 'default';
}

type AuthMe = {
  authenticated?: boolean;
  user?: {
    username?: string;
    displayName?: string;
    roles?: string[];
    permissions?: string[];
    groups?: { id: number; name: string }[];
  };
};

function initialsFor(value: string) {
  const parts = value
    .trim()
    .split(/\s+/)
    .filter(Boolean);
  if (!parts.length) return 'U';
  if (parts.length === 1) return parts[0].slice(0, 2).toUpperCase();
  return `${parts[0][0]}${parts[1][0]}`.toUpperCase();
}
