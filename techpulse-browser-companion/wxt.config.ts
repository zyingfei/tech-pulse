import { defineConfig } from 'wxt';

const normalizeHostPermission = (entry: string): string => {
  if (entry.endsWith('/*')) {
    return entry;
  }
  if (/^https?:\/\/[^/]+\/?$/.test(entry)) {
    return `${entry.replace(/\/?$/, '')}/*`;
  }
  return entry;
};

const parseHostPermissions = () => {
  const raw = (import.meta.env.WXT_PUBLIC_TECHPULSE_BACKEND_HOSTS as string | undefined) ?? '';
  const parsed = raw
    .split(',')
    .map((entry) => entry.trim())
    .map((entry) => normalizeHostPermission(entry))
    .filter((entry) => entry.length > 0);
  return parsed.length > 0
    ? parsed
    : [normalizeHostPermission('https://api.techpulse.example')];
};

export default defineConfig({
  modules: ['@wxt-dev/module-react'],
  manifest: {
    name: 'TechPulse Browser Companion',
    description:
      'A thin side-panel extension that analyzes the current technical page with TechPulse.',
    permissions: ['activeTab', 'alarms', 'downloads', 'scripting', 'sidePanel', 'storage', 'tabs'],
    host_permissions: parseHostPermissions(),
    optional_host_permissions: ['http://*/*', 'https://*/*'],
    side_panel: {
      default_path: 'sidepanel.html',
    },
  },
});
