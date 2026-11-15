import {
  IconBook2,
  IconDatabase,
  IconDatabaseSearch,
  IconTable,
  IconDatabaseExport,
  IconDatabaseImport,
  IconFlask,
  IconFileCode,
  IconFileExport,
  IconForms,
  IconId,
  IconLayoutDashboard,
  IconListDetails,
  IconLockAccess,
  IconApi,
  IconChecklist,
  IconPlugConnected,
  IconShieldCheck,
  IconShieldSearch,
  IconArrowsExchange,
  IconArrowsDiff,
  IconGitMerge,
  IconRobot,
  IconFileTextShield,
  IconServerCog,
  IconSparkles,
  IconWand,
  IconTopologyComplex,
} from '@tabler/icons-react';

export type PermissionRequirement = {
  mode: 'ALL' | 'ANY';
  permissions: readonly string[];
};

const requireAll = (...permissions: string[]): PermissionRequirement => ({ mode: 'ALL', permissions });
const requireAny = (...permissions: string[]): PermissionRequirement => ({ mode: 'ANY', permissions });

export type NavigationItem = {
  label: string;
  href: string;
  icon: typeof IconId;
  /** ALL protects ordinary routes; ANY exposes a composite page when at least one slice is usable. */
  permission: PermissionRequirement;
};

export type NavigationGroup = {
  label: string;
  items: NavigationItem[];
};

export const overviewItem: NavigationItem = {
  label: 'Dashboard',
  href: '/',
  icon: IconLayoutDashboard,
  permission: requireAll('dashboard.read')
};

// Follow the operating workflow: connect, protect, build, deliver, operate, administer.
export const navigationGroups: NavigationGroup[] = [
  {
    label: 'Data & architecture',
    items: [
      { label: 'Data Sources', href: '/datasources', icon: IconPlugConnected, permission: requireAll('datasource.read') },
      { label: 'Data Explorer', href: '/data-explorer', icon: IconTable, permission: requireAll('query.run') },
      { label: 'Data Topology', href: '/topology', icon: IconTopologyComplex, permission: requireAll('topology.read') },
      { label: 'Entity Architecture', href: '/entity-architecture', icon: IconGitMerge, permission: requireAll('datascope.read') },
      { label: 'Business Entities', href: '/business-entities', icon: IconId, permission: requireAll('datascope.read') },
      { label: 'TDM Nexus Data Store', href: '/intelligence-store', icon: IconDatabaseSearch, permission: requireAll('assistant.use') }
    ]
  },
  {
    label: 'Discover & mask',
    items: [
      { label: 'PII Discovery', href: '/pii-discovery', icon: IconShieldSearch, permission: requireAll('discovery.read') },
      { label: 'Temenos Masking', href: '/temenos-masking', icon: IconShieldSearch, permission: requireAll('discovery.read') },
      { label: 'Data Masking', href: '/masking', icon: IconShieldCheck, permission: requireAll('policy.read') },
      { label: 'File & Text Masking', href: '/unstructured-masking', icon: IconFileTextShield, permission: requireAll('unstructured.read') }
    ]
  },
  {
    label: 'Design & automate',
    items: [
      {
        label: 'Design Catalogue',
        href: '/data-catalog',
        icon: IconBook2,
        permission: requireAll('policy.read', 'synthetic.read', 'datascope.read', 'provision.read')
      },
      { label: 'Mapping Designer', href: '/mapping-designer', icon: IconArrowsExchange, permission: requireAll('mapping.read') },
      { label: 'API Flow Studio', href: '/flow-studio', icon: IconApi, permission: requireAll('datascope.read') },
      { label: 'Agent Studio', href: '/agent-studio', icon: IconRobot, permission: requireAll('datascope.read') },
      { label: 'Test Studio', href: '/test-studio', icon: IconFlask, permission: requireAll('provision.read') },
      { label: 'Insurance demo', href: '/guidewire-demo', icon: IconShieldCheck, permission: requireAll('provision.read') },
      { label: 'Test project library', href: '/test-library', icon: IconApi, permission: requireAll('datascope.read') },
      { label: 'Synthetic Data', href: '/synthetic', icon: IconFlask, permission: requireAll('synthetic.read') }
    ]
  },
  {
    label: 'Request & deliver',
    items: [
      { label: 'Request Data', href: '/test-data', icon: IconWand, permission: requireAll('provision.read') },
      { label: 'DataScope', href: '/datascope', icon: IconDatabase, permission: requireAll('datascope.read') },
      { label: 'Tasks', href: '/tasks', icon: IconChecklist, permission: requireAll('datascope.read') },
      { label: 'Environments', href: '/environments', icon: IconServerCog, permission: requireAll('datascope.read') },
      {
        label: 'Auto Provision',
        href: '/auto-provision',
        icon: IconRobot,
        permission: requireAny('assistant.use', 'mapping.read')
      },
      { label: 'Scenario Fabric', href: '/scenario-fabric', icon: IconSparkles, permission: requireAll('scenario.read') },
      { label: 'Self-Service', href: '/self-service', icon: IconForms, permission: requireAny('provision.read', 'datascope.manage', 'assistant.use') },
      { label: 'Virtualization', href: '/virtualization', icon: IconDatabaseExport, permission: requireAll('virtualization.read') },
      { label: 'Change Data Capture', href: '/cdc', icon: IconDatabaseImport, permission: requireAll('virtualization.read') }
    ]
  },
  {
    label: 'Mainframe',
    items: [
      { label: 'Copybook Studio', href: '/copybook-studio', icon: IconFileCode, permission: requireAll('mainframe.read') },
      { label: 'Mainframe Files', href: '/mainframe-files', icon: IconServerCog, permission: requireAll('mainframe.read') },
      { label: 'File Generator', href: '/mf-file-generator', icon: IconFileExport, permission: requireAll('mainframe.read') }
    ]
  },
  {
    label: 'Operations',
    items: [
      { label: 'Schema Drift', href: '/schema-drift', icon: IconArrowsDiff, permission: requireAll('datascope.read') },
      { label: 'Automation', href: '/automation', icon: IconApi, permission: requireAll('integration.read') },
      { label: 'Validation', href: '/validation', icon: IconChecklist, permission: requireAll('validation.read') },
      { label: 'Compliance', href: '/compliance', icon: IconShieldCheck, permission: requireAll('compliance.read') },
      { label: 'Run Diagnostics', href: '/run-diagnostics', icon: IconListDetails, permission: requireAll('audit.read') },
      { label: 'Audit Trail', href: '/audit', icon: IconListDetails, permission: requireAll('audit.read') }
    ]
  },
  {
    label: 'Administration',
    items: [{ label: 'Access Control', href: '/access-control', icon: IconLockAccess, permission: requireAll('security.admin') }]
  }
];

const navigationItems = [overviewItem, ...navigationGroups.flatMap((group) => group.items)];


export function canonicalNavigationPath(pathname: string) {
  return ['/masking-studio', '/masking-scripts', '/masking-policies'].includes(pathname) ? '/masking' : pathname;
}

export function matchesNavigationPath(pathname: string, href: string) {
  pathname = canonicalNavigationPath(pathname);
  href = canonicalNavigationPath(href);
  return href === '/' ? pathname === '/' : pathname === href || pathname.startsWith(`${href}/`);
}

export function permissionForPath(pathname: string): PermissionRequirement {
  const item = navigationItems.find((candidate) => matchesNavigationPath(pathname, candidate.href));
  // AccessControlFilter defaults otherwise-unmapped GET routes to dashboard.read.
  return item?.permission ?? overviewItem.permission;
}
