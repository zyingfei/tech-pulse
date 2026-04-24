import { mkdtemp, rm, writeFile } from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import { chromium, type BrowserContext, type Route, type Worker } from '@playwright/test';
import type { BrowserAnnotationResponse, PageSnapshot } from '../shared/contracts/annotate';
import type { AnalyzeFlowResult } from '../background/tabAnalysisCoordinator';
import {
  type BrowserCaptureFixture,
  type Regression,
  createRunId,
  findRepoRoot,
  readFixtureFiles,
  writeQualityRun,
} from './fixtureHarness';

interface CapturedAnnotateExchange {
  snapshot: PageSnapshot | null;
  response: BrowserAnnotationResponse | null;
}

const readExtensionPath = (): string => {
  const extensionPath = process.env.TECHPULSE_EXTENSION_PATH ?? path.join(process.cwd(), '.output', 'chrome-mv3');
  return path.resolve(extensionPath);
};

const launchExtension = async (): Promise<{
  context: BrowserContext;
  serviceWorker: Worker;
  close(): Promise<void>;
}> => {
  const userDataDir = await mkdtemp(path.join(os.tmpdir(), 'techpulse-quality-capture-'));
  const extensionPath = readExtensionPath();
  const context = await chromium.launchPersistentContext(userDataDir, {
    executablePath: process.env.TECHPULSE_CFT_EXECUTABLE_PATH,
    headless: process.env.TECHPULSE_QUALITY_HEADLESS === '1',
    viewport: {
      width: 1280,
      height: 900,
    },
    args: [
      '--no-first-run',
      '--no-default-browser-check',
      `--disable-extensions-except=${extensionPath}`,
      `--load-extension=${extensionPath}`,
    ],
  });
  const serviceWorker = context.serviceWorkers()[0] ?? await context.waitForEvent('serviceworker');
  return {
    context,
    serviceWorker,
    async close() {
      await context.close();
      await rm(userDataDir, { recursive: true, force: true });
    },
  };
};

const installAnnotateRecorder = async (
  context: BrowserContext,
  exchange: CapturedAnnotateExchange,
) => {
  await context.route('**/api/browser/annotate-page', async (route: Route) => {
    const request = route.request();
    try {
      const body = request.postDataJSON() as { snapshot?: PageSnapshot };
      exchange.snapshot = body.snapshot ?? null;
    } catch {
      exchange.snapshot = null;
    }

    const response = await route.fetch();
    try {
      exchange.response = (await response.json()) as BrowserAnnotationResponse;
    } catch {
      exchange.response = null;
    }
    await route.fulfill({ response });
  });
};

const analyzeActivePage = async (
  serviceWorker: Worker,
): Promise<AnalyzeFlowResult> =>
  (await serviceWorker.evaluate(async () => {
    const activeTabs = await chrome.tabs.query({ active: true, currentWindow: true });
    const tabId = activeTabs[0]?.id;
    if (!tabId) {
      return { status: 'error', reason: 'No active tab found.' };
    }
    const globals = globalThis as typeof globalThis & {
      __techpulseE2E?: {
        analyzeTab(tabId: number): Promise<unknown>;
      };
    };
    if (!globals.__techpulseE2E) {
      return {
        status: 'error',
        reason: 'E2E analyze hook unavailable. Build with WXT_PUBLIC_TECHPULSE_E2E=1.',
      };
    }
    return await globals.__techpulseE2E.analyzeTab(tabId);
  })) as AnalyzeFlowResult;

const persistCapture = async (filePath: string, fixture: BrowserCaptureFixture) => {
  await writeFile(filePath, `${JSON.stringify(fixture, null, 2)}\n`, 'utf8');
};

export const runBrowserCapture = async (): Promise<number> => {
  const repoRoot = findRepoRoot();
  const runId = process.argv.find((arg) => arg.startsWith('--run-id='))?.slice('--run-id='.length) ??
    createRunId('browser-capture');
  const fixtureFilter = process.argv.find((arg) => arg.startsWith('--fixture='))?.slice('--fixture='.length);
  const fixtureDir = path.join(repoRoot, 'quality', 'fixtures', 'browser-capture');
  const files = readFixtureFiles<BrowserCaptureFixture>(fixtureDir)
    .filter(({ fixture }) => !fixtureFilter || fixture.id.includes(fixtureFilter));

  if (files.length === 0) {
    console.error(fixtureFilter ? `No browser capture fixtures matched ${fixtureFilter}` : 'No browser capture fixtures found');
    return 1;
  }

  const runtime = await launchExtension();
  const caseResults = [];

  try {
    for (const { path: filePath, fixture } of files) {
      const exchange: CapturedAnnotateExchange = {
        snapshot: null,
        response: null,
      };
      await installAnnotateRecorder(runtime.context, exchange);
      const page = await runtime.context.newPage();
      const regressions: Regression[] = [];

      try {
        await page.goto(fixture.url, { waitUntil: 'domcontentloaded', timeout: 45_000 });
        await page.bringToFront();
        const result = await analyzeActivePage(runtime.serviceWorker);

        if (result.status === 'error') {
          regressions.push({
            suite: 'browser-capture',
            id: `${fixture.id}:analyze`,
            severity: 'high',
            message: `${fixture.id} analysis failed: ${result.reason}`,
          });
        }

        const resultSnapshot = 'snapshot' in result ? result.snapshot : undefined;
        const nextFixture: BrowserCaptureFixture = {
          ...fixture,
          input: {
            ...fixture.input,
            snapshotPath: 'inline',
            ...(exchange.snapshot ? { snapshot: exchange.snapshot } : {}),
            ...(resultSnapshot?.readabilityProbe
              ? { readabilityProbe: resultSnapshot.readabilityProbe }
              : {}),
            ...(exchange.response ? { backendResponse: exchange.response } : {}),
            analysisResult: result,
          },
        };
        await persistCapture(filePath, nextFixture);

        const expectedBlocked = fixture.expect.outcome === 'block';
        if (expectedBlocked && result.status !== 'blocked') {
          regressions.push({
            suite: 'browser-capture',
            id: `${fixture.id}:expected-block`,
            severity: 'high',
            message: `${fixture.id} expected blocked capture but analyzer returned ${result.status}`,
          });
        }
        if (!expectedBlocked && result.status !== 'ok') {
          regressions.push({
            suite: 'browser-capture',
            id: `${fixture.id}:expected-render`,
            severity: 'high',
            message: `${fixture.id} expected renderable capture but analyzer returned ${result.status}`,
          });
        }
      } catch (error) {
        regressions.push({
          suite: 'browser-capture',
          id: `${fixture.id}:exception`,
          severity: 'critical',
          message: `${fixture.id} capture failed: ${error instanceof Error ? error.message : String(error)}`,
        });
      } finally {
        await runtime.context.unroute('**/api/browser/annotate-page');
        await page.close().catch(() => undefined);
      }

      caseResults.push({
        id: fixture.id,
        status: regressions.length > 0 ? 'fail' as const : 'pass' as const,
        metrics: {
          expectedOutcome: fixture.expect.outcome,
          url: fixture.url,
          refreshed: regressions.length === 0,
        },
        regressions,
      });
    }
  } finally {
    await runtime.close();
  }

  const report = writeQualityRun({
    repoRoot,
    runId,
    suiteName: 'browser-capture',
    owner: 'browser-companion',
    tier: 1,
    command: 'cd techpulse-browser-companion && npm run quality:capture -- --suite golden',
    metrics: {
      refreshedFixtures: caseResults.filter((result) => result.status === 'pass').length,
    },
    caseResults,
  });

  console.log(JSON.stringify({
    runId,
    reportPath: report.reportPath,
    status: report.failed ? 'fail' : 'pass',
    cases: caseResults,
  }, null, 2));

  return report.failed ? 1 : 0;
};

if (
  process.env.TECHPULSE_QUALITY_CLI === 'browser-capture' ||
  process.argv.some((arg) => arg.endsWith('src/quality/capture.ts') || arg.endsWith('capture.ts'))
) {
  runBrowserCapture()
    .then((code) => process.exit(code))
    .catch((error) => {
      console.error(error);
      process.exit(1);
    });
}
