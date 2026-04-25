import { mkdir, mkdtemp, rm } from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import { chromium, type BrowserContext, type Route, type Worker } from '@playwright/test';
import type { AnalyzeFlowResult } from '../background/tabAnalysisCoordinator';
import {
  type PanelState,
  type Regression,
  type UiE2eFixture,
  buildSyntheticAnnotationResponse,
  createRunId,
  expectedPanelState,
  findRepoRoot,
  readFixtureFiles,
  writeQualityRun,
} from './fixtureHarness';

const QUALITY_PAGE_BASE = 'https://quality.local';

const htmlEscape = (value: string): string =>
  value
    .replaceAll('&', '&amp;')
    .replaceAll('<', '&lt;')
    .replaceAll('>', '&gt;')
    .replaceAll('"', '&quot;');

const fixtureHtml = (fixture: UiE2eFixture): string => {
  const title = fixture.input.page?.title ?? fixture.id;
  const anchors = fixture.expect.expectedAnchors ?? fixture.input.page?.anchorTitles ?? [];
  if (fixture.expect.outcome === 'block') {
    const links = Array.from({ length: 48 }, (_, index) => {
      const label = ['new', 'past', 'comments', 'ask', 'show', 'jobs', 'submit'][index % 7];
      return `<a href="/fixture/${fixture.id}?item=${index}">${label} ${index + 1}</a>`;
    }).join(' ');
    return `<!doctype html><html><head><title>${htmlEscape(title)}</title></head><body><main>${links}</main></body></html>`;
  }

  const paragraphs = Array.from({ length: 10 }, (_, index) => (
    `<p>${htmlEscape(title)} section ${index + 1}. ${anchors.map(htmlEscape).join(', ')} are discussed in detail for browser quality evaluation. The article body is intentionally coherent and long enough for readability extraction.</p>`
  )).join('\n');
  return [
    '<!doctype html>',
    '<html>',
    `<head><title>${htmlEscape(title)}</title></head>`,
    '<body>',
    '<article>',
    `<h1>${htmlEscape(title)}</h1>`,
    anchors.map((anchor) => `<h2>${htmlEscape(anchor)}</h2>`).join('\n'),
    paragraphs,
    '</article>',
    '</body>',
    '</html>',
  ].join('\n');
};

const installFixturePages = async (context: BrowserContext, fixtures: UiE2eFixture[]) => {
  const byId = new Map(fixtures.map((fixture) => [fixture.id, fixture] as const));
  await context.route(`${QUALITY_PAGE_BASE}/fixture/**`, async (route: Route) => {
    const url = new URL(route.request().url());
    const match = /^\/fixture\/([^/?]+)$/.exec(url.pathname);
    if (!match) {
      await route.fulfill({ status: 404, body: 'Not found' });
      return;
    }
    const fixture = byId.get(match[1]);
    if (!fixture) {
      await route.fulfill({ status: 404, body: 'Unknown fixture' });
      return;
    }
    await route.fulfill({
      status: 200,
      contentType: 'text/html; charset=utf-8',
      body: fixtureHtml(fixture),
    });
  });
};

const readExtensionPath = (): string => {
  const extensionPath = process.env.TECHPULSE_EXTENSION_PATH ?? path.join(process.cwd(), '.output', 'chrome-mv3');
  return path.resolve(extensionPath);
};

const launchExtension = async (): Promise<{
  context: BrowserContext;
  serviceWorker: Worker;
  close(): Promise<void>;
}> => {
  const userDataDir = await mkdtemp(path.join(os.tmpdir(), 'techpulse-quality-e2e-'));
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

const installStubBackend = async (context: BrowserContext, getFixture: () => UiE2eFixture | null) => {
  await context.route('**/api/browser/config', async (route: Route) => {
    await route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({
        backendBaseUrl: 'https://api.techpulse.example',
        backendHostPatterns: ['https://api.techpulse.example/*'],
        userExcludedDomains: [],
        extractionDefaults: {
          visibleTextMaxChars: 40_000,
          selectedTextMaxChars: 5_000,
          headingsMaxCount: 50,
          linksMaxCount: 100,
        },
        features: {
          debug: false,
          pageShapeGuard: true,
          groupedTab: true,
          sanityFilter: true,
        },
      }),
    });
  });
  await context.route('**/api/browser/annotate-page', async (route: Route) => {
    const fixture = getFixture();
    if (!fixture) {
      await route.fulfill({ status: 500, body: 'No active fixture' });
      return;
    }
    await route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify(buildSyntheticAnnotationResponse({
        id: fixture.id,
        anchors: fixture.input.page?.anchorTitles ?? fixture.expect.expectedAnchors,
        headStatus: fixture.input.page?.expectedResponseHeadStatus ?? (
          fixture.expect.outcome === 'partial' ? 'partial' : 'complete'
        ),
        requestId: fixture.input.page?.requestId,
      })),
    });
  });
  await context.route('**/api/browser/events:batch', async (route: Route) => {
    await route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({ accepted: 0, rejected: [] }),
    });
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

const toPanelState = (result: AnalyzeFlowResult): PanelState => {
  if (result.status === 'blocked') {
    return 'blocked';
  }
  if (result.status === 'error') {
    return 'error';
  }
  return result.uiStatus;
};

const countCards = (result: AnalyzeFlowResult): number => {
  if (result.status !== 'ok') {
    return 0;
  }
  return [
    result.data.pageEntities,
    result.data.alternatives,
    result.data.graphRelations,
    result.data.bridgeSuggestions,
    result.data.memoryRecall,
    result.data.searchLinks,
  ].reduce((sum, items) => sum + items.length, 0);
};

export const runBrowserE2e = async (): Promise<number> => {
  const repoRoot = findRepoRoot();
  const runId = process.argv.find((arg) => arg.startsWith('--run-id='))?.slice('--run-id='.length) ??
    createRunId('browser-e2e');
  const fixtureDir = path.join(repoRoot, 'quality', 'fixtures', 'ui-e2e');
  const fixtures = readFixtureFiles<UiE2eFixture>(fixtureDir).map((entry) => entry.fixture);
  const runtime = await launchExtension();
  await installFixturePages(runtime.context, fixtures);
  let activeFixture: UiE2eFixture | null = null;
  await installStubBackend(runtime.context, () => activeFixture);
  const reportDir = path.join(repoRoot, 'quality', 'reports', runId);
  await mkdir(reportDir, { recursive: true });
  const caseResults = [];

  try {
    for (const fixture of fixtures) {
      activeFixture = fixture;
      const page = await runtime.context.newPage();
      const regressions: Regression[] = [];

      try {
        await page.goto(`${QUALITY_PAGE_BASE}/fixture/${fixture.id}`, { waitUntil: 'domcontentloaded' });
        await page.bringToFront();
        const startedAt = Date.now();
        const result = await analyzeActivePage(runtime.serviceWorker);
        const timeToReadyMs = Date.now() - startedAt;
        const panelState = toPanelState(result);
        const expectedState = expectedPanelState(fixture.expect.outcome, fixture.expect.panelState);
        const cardCount = countCards(result);
        const screenshotPath = path.join(reportDir, `${fixture.id}.png`);
        await page.screenshot({ path: screenshotPath, fullPage: true });

        if (panelState !== expectedState) {
          regressions.push({
            suite: 'browser-e2e',
            id: `${fixture.id}:panel-state`,
            severity: 'high',
            message: `${fixture.id} expected panel state ${expectedState} but saw ${panelState}`,
          });
        }
        if (fixture.expect.blockedReason && result.status === 'blocked' && result.blockedReason !== fixture.expect.blockedReason) {
          regressions.push({
            suite: 'browser-e2e',
            id: `${fixture.id}:blocked-reason`,
            severity: 'medium',
            message: `${fixture.id} expected blocked reason ${fixture.expect.blockedReason} but saw ${result.blockedReason}`,
          });
        }
        if (fixture.expect.cardCount?.min !== undefined && cardCount < fixture.expect.cardCount.min) {
          regressions.push({
            suite: 'browser-e2e',
            id: `${fixture.id}:card-count-min`,
            severity: 'medium',
            message: `${fixture.id} expected at least ${fixture.expect.cardCount.min} cards but saw ${cardCount}`,
          });
        }
        if (fixture.expect.cardCount?.max !== undefined && cardCount > fixture.expect.cardCount.max) {
          regressions.push({
            suite: 'browser-e2e',
            id: `${fixture.id}:card-count-max`,
            severity: 'medium',
            message: `${fixture.id} expected at most ${fixture.expect.cardCount.max} cards but saw ${cardCount}`,
          });
        }

        caseResults.push({
          id: fixture.id,
          status: regressions.length > 0 ? 'fail' as const : 'pass' as const,
          metrics: {
            panelState,
            expectedState,
            timeToReadyMs,
            cardCount,
            screenshot: path.relative(reportDir, screenshotPath),
          },
          regressions,
        });
      } catch (error) {
        regressions.push({
          suite: 'browser-e2e',
          id: `${fixture.id}:exception`,
          severity: 'critical',
          message: `${fixture.id} e2e failed: ${error instanceof Error ? error.message : String(error)}`,
        });
        caseResults.push({
          id: fixture.id,
          status: 'fail' as const,
          metrics: {
            panelState: 'error',
            expectedState: expectedPanelState(fixture.expect.outcome, fixture.expect.panelState),
            timeToReadyMs: null,
            cardCount: 0,
            screenshot: null,
          },
          regressions,
        });
      } finally {
        await page.close().catch(() => undefined);
      }
    }
  } finally {
    await runtime.close();
  }

  const report = writeQualityRun({
    repoRoot,
    runId,
    suiteName: 'browser-e2e',
    owner: 'browser-companion',
    tier: 4,
    command: 'cd techpulse-browser-companion && npm run quality:e2e',
    metrics: {
      passedCases: caseResults.filter((result) => result.status === 'pass').length,
    },
    caseResults,
    artifacts: [
      { path: 'browser-e2e.json', kind: 'quality-run' },
      ...caseResults.map((result) => ({
        path: String(result.metrics.screenshot),
        kind: 'screenshot',
        description: result.id,
      })).filter((artifact) => artifact.path !== 'null'),
    ],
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
  process.env.TECHPULSE_QUALITY_CLI === 'browser-e2e' ||
  process.argv.some((arg) => arg.endsWith('src/quality/e2e.ts') || arg.endsWith('e2e.ts'))
) {
  runBrowserE2e()
    .then((code) => process.exit(code))
    .catch((error) => {
      console.error(error);
      process.exit(1);
    });
}
