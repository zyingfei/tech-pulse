import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { defineConfig } from 'wxt';

// wxt.config.ts runs in Node at build time; `import.meta.env` is populated
// only for client code. Load dotenv files manually so the manifest picks up
// WXT_PUBLIC_TECHPULSE_BACKEND_HOSTS / _BASE at build time.
const loadDotenv = (file: string): Record<string, string> => {
  try {
    const content = readFileSync(resolve(process.cwd(), file), 'utf8');
    const parsed: Record<string, string> = {};
    for (const line of content.split(/\r?\n/)) {
      if (!line || line.startsWith('#')) continue;
      const match = /^\s*([A-Z0-9_]+)\s*=\s*(.*)\s*$/i.exec(line);
      if (!match) continue;
      parsed[match[1]] = match[2].replace(/^['"]|['"]$/g, '');
    }
    return parsed;
  } catch {
    return {};
  }
};

const wxtMode = process.env.WXT_MODE?.trim() ?? '';
const dotenvFiles = ['.env', '.env.local'];
if (wxtMode) {
  dotenvFiles.push(`.env.${wxtMode}`, `.env.${wxtMode}.local`);
}
const dotenv = Object.assign({}, ...dotenvFiles.map((file) => loadDotenv(file)));
const readEnv = (name: string): string =>
  process.env[name] ?? dotenv[name] ?? '';
const readOptionalEnv = (name: string): string | null => {
  const value = readEnv(name).trim();
  return value.length > 0 ? value : null;
};
const defineOptionalEnv = (name: string): string => {
  const value = readOptionalEnv(name);
  return value === null ? 'undefined' : JSON.stringify(value);
};
const buildTarget = readOptionalEnv('WXT_PUBLIC_TECHPULSE_BUILD_TARGET') ?? 'local';
const alphaDomain = readOptionalEnv('WXT_PUBLIC_TECHPULSE_ALPHA_DOMAIN');
const alphaHostBase =
  readOptionalEnv('WXT_PUBLIC_TECHPULSE_ALPHA_HOST_BASE') ??
  (alphaDomain ? `https://alpha.techpulse.${alphaDomain}` : 'https://alpha.techpulse.example');
const backendBase =
  readOptionalEnv('WXT_PUBLIC_TECHPULSE_BACKEND_BASE') ??
  (buildTarget === 'alpha' ? alphaHostBase : 'https://api.techpulse.example');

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
  const raw = readEnv('WXT_PUBLIC_TECHPULSE_BACKEND_HOSTS');
  const parsed = raw
    .split(',')
    .map((entry) => entry.trim())
    .map((entry) => normalizeHostPermission(entry))
    .filter((entry) => entry.length > 0);
  return parsed.length > 0
    ? parsed
    : [normalizeHostPermission(backendBase)];
};

export default defineConfig({
  outDir: buildTarget === 'alpha' ? '.output-alpha' : '.output',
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
  vite: () => ({
    define: {
      __TECHPULSE_BUILD_TARGET__: JSON.stringify(buildTarget),
      __TECHPULSE_ALPHA_HOST_BASE__: JSON.stringify(alphaHostBase),
      'import.meta.env.WXT_PUBLIC_TECHPULSE_ALPHA_HOST_BASE': JSON.stringify(alphaHostBase),
      'import.meta.env.WXT_PUBLIC_TECHPULSE_BACKEND_BASE': JSON.stringify(backendBase),
      'import.meta.env.WXT_PUBLIC_TECHPULSE_BROWSER_DEBUG': defineOptionalEnv(
        'WXT_PUBLIC_TECHPULSE_BROWSER_DEBUG',
      ),
      'import.meta.env.WXT_PUBLIC_TECHPULSE_BUILD_TARGET': JSON.stringify(buildTarget),
      'import.meta.env.WXT_PUBLIC_TECHPULSE_E2E': defineOptionalEnv('WXT_PUBLIC_TECHPULSE_E2E'),
      'import.meta.env.WXT_PUBLIC_TECHPULSE_USER_EXCLUDED_DOMAINS': defineOptionalEnv(
        'WXT_PUBLIC_TECHPULSE_USER_EXCLUDED_DOMAINS',
      ),
    },
  }),
});
