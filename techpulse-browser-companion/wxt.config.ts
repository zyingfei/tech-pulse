import { defineConfig } from 'wxt';

const parseBackendHosts = () => {
  const raw = (import.meta.env.WXT_PUBLIC_TECHPULSE_BACKEND_HOSTS as string | undefined) ?? '';
  const parsed = raw
    .split(',')
    .map((entry) => entry.trim())
    .filter((entry) => entry.length > 0);
  return parsed.length > 0
    ? parsed
    : ['https://api.techpulse.example'];
};

export default defineConfig({
  modules: ['@wxt-dev/module-react'],
  manifest: {
    name: 'TechPulse Browser Companion',
    description:
      'A thin side-panel extension that analyzes the current technical page with TechPulse.',
    permissions: ['activeTab', 'scripting', 'sidePanel', 'storage'],
    host_permissions: parseBackendHosts(),
    side_panel: {
      default_path: 'sidepanel.html',
    },
  },
});
