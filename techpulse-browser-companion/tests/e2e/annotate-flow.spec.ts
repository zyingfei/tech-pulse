import { expect, test } from '@playwright/test';
import {
  launchExtensionRuntime,
  parsePort,
} from './helpers/runtime';
import {
  startStubBackendServer,
  startTechArticleServer,
} from './helpers/testServer';

interface AnalyzeHookResult {
  status: 'ok' | 'blocked' | 'error';
  reason?: string;
  data?: {
    pageEntities?: Array<{ label: string }>;
    alternatives?: Array<{ title: string }>;
  };
  snapshot?: {
    readabilityProbe?: {
      isProbablyReaderable: boolean;
      articleLength: number | null;
      articleTextLength: number | null;
      parseSucceeded: boolean;
    };
  };
}

test('analyze flow extracts the active page and renders results', async () => {
  const runtime = await launchExtensionRuntime();
  const articleServer = await startTechArticleServer(parsePort(runtime.config.pageBaseUrl));
  const backendServer =
    runtime.config.mode === 'stub'
      ? await startStubBackendServer(
          parsePort(runtime.config.backendBaseUrl),
          runtime.config.backendBaseUrl,
        )
      : null;

  try {
    const articlePage = await runtime.context.newPage();
    await articlePage.goto(`${articleServer.baseUrl}/article`, {
      waitUntil: 'domcontentloaded',
    });
    const serviceWorker =
      runtime.context.serviceWorkers()[0] ?? await runtime.context.waitForEvent('serviceworker');

    const analyzeResult = (await serviceWorker.evaluate(async ({ pageBaseUrl }) => {
      const pageOrigin = new URL(pageBaseUrl).origin;
      const candidateTabs = await chrome.tabs.query({
        url: `${pageOrigin}/*`,
      });
      const tabId = candidateTabs[0]?.id;
      if (!tabId) {
        return {
          status: 'error',
          reason: `No article tab found for ${pageOrigin}`,
        };
      }
      const globals = globalThis as typeof globalThis & {
        __techpulseE2E?: {
          analyzeTab(tabId: number): Promise<unknown>;
        };
      };
      if (!globals.__techpulseE2E) {
        return {
          status: 'error',
          reason: 'E2E analyze hook unavailable',
        };
      }
      return await globals.__techpulseE2E.analyzeTab(tabId);
    }, {
      pageBaseUrl: runtime.config.pageBaseUrl,
    })) as AnalyzeHookResult;

    expect(analyzeResult.status).toBe('ok');

    if (backendServer) {
      const annotateRequest = await backendServer.waitForRequest(
        (request) => request.path === '/api/browser/annotate-page' && request.method === 'POST',
      );
      const payload = annotateRequest.body as {
        snapshot: {
          title: string;
          canonicalUrl: string;
          visibleText: string;
        };
      };

      expect(payload.snapshot.title).toBe('React and PostgreSQL in Production');
      expect(payload.snapshot.canonicalUrl).toBe(
        'https://docs.techpulse.local/articles/react-postgres-production',
      );
      expect(payload.snapshot.visibleText).toContain('React is a JavaScript library');
      expect(payload.snapshot).not.toHaveProperty('readabilityProbe');
      expect(analyzeResult.data?.pageEntities?.[0]?.label).toBe('React');
      expect(analyzeResult.data?.alternatives?.[0]?.title).toBe('Vite docs');
      expect(analyzeResult.snapshot?.readabilityProbe).toMatchObject({
        parseSucceeded: true,
      });
      expect(analyzeResult.snapshot?.readabilityProbe?.articleLength).toBeGreaterThan(0);
    } else {
      expect(analyzeResult).toMatchObject({
        status: 'ok',
      });
    }
  } finally {
    await backendServer?.close();
    await articleServer.close();
    await runtime.close();
  }
});
