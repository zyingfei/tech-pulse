import { access, mkdtemp, rm } from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import { chromium, type BrowserContext, type Page } from '@playwright/test';

export interface E2eConfig {
  mode: 'stub' | 'alpha';
  backendBaseUrl: string;
  pageBaseUrl: string;
  extensionPath: string;
  executablePath: string;
  headless: boolean;
}

export interface ExtensionRuntime {
  config: E2eConfig;
  context: BrowserContext;
  extensionId: string;
  close(): Promise<void>;
}

const readRequiredEnv = (name: string): string => {
  const value = process.env[name];
  if (!value) {
    throw new Error(`Missing required environment variable: ${name}`);
  }
  return value;
};

export const readE2eConfig = (): E2eConfig => {
  return {
    mode: process.env.TECHPULSE_E2E_MODE === 'alpha' ? 'alpha' : 'stub',
    backendBaseUrl: process.env.TECHPULSE_E2E_BACKEND_BASE ?? 'http://127.0.0.1:33080',
    pageBaseUrl: process.env.TECHPULSE_E2E_PAGE_BASE ?? 'http://127.0.0.1:33173',
    extensionPath: readRequiredEnv('TECHPULSE_EXTENSION_PATH'),
    executablePath: readRequiredEnv('TECHPULSE_CFT_EXECUTABLE_PATH'),
    headless: process.env.TECHPULSE_E2E_HEADLESS === '1',
  };
};

export const parsePort = (urlString: string): number => {
  const url = new URL(urlString);
  if (url.port) {
    return Number(url.port);
  }
  return url.protocol === 'https:' ? 443 : 80;
};

export const launchExtensionRuntime = async (): Promise<ExtensionRuntime> => {
  const config = readE2eConfig();
  await access(config.extensionPath);

  const userDataDir = await mkdtemp(path.join(os.tmpdir(), 'techpulse-cft-'));
  const context = await chromium.launchPersistentContext(userDataDir, {
    executablePath: config.executablePath,
    headless: config.headless,
    viewport: {
      width: 1280,
      height: 900,
    },
    args: [
      '--no-first-run',
      '--no-default-browser-check',
      `--disable-extensions-except=${config.extensionPath}`,
      `--load-extension=${config.extensionPath}`,
    ],
  });

  const serviceWorker = context.serviceWorkers()[0] ?? await context.waitForEvent('serviceworker');
  serviceWorker.on('console', (message) => {
    console.log(`[sw:${message.type()}]`, message.text());
  });
  const extensionId = new URL(serviceWorker.url()).host;

  return {
    config,
    context,
    extensionId,
    async close() {
      await context.close();
      await rm(userDataDir, { recursive: true, force: true });
    },
  };
};

export const openSidepanelPage = async (
  context: BrowserContext,
  extensionId: string,
): Promise<Page> => {
  const page = await context.newPage();
  await page.goto(`chrome-extension://${extensionId}/sidepanel.html`, {
    waitUntil: 'domcontentloaded',
  });
  return page;
};
