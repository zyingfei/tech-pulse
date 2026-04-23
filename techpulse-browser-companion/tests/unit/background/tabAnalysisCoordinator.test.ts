import { describe, expect, it, vi } from 'vitest';
import { createTabAnalysisCoordinator } from '../../../src/background/tabAnalysisCoordinator';
import { DEFAULT_BROWSER_CONFIG } from '../../../src/shared/contracts/config';
import type { ContentScriptResponse } from '../../../src/shared/contracts/internalMessaging';

describe('tabAnalysisCoordinator', () => {
  it('returns a permission-specific blocked state when Chrome hides the tab URL', async () => {
    globalThis.chrome = {
      tabs: {
        get: vi.fn(async () => ({ id: 7 })),
      },
      scripting: {
        executeScript: vi.fn(),
      },
    } as unknown as typeof globalThis.chrome;

    const coordinator = createTabAnalysisCoordinator({
      backendClient: {
        annotatePage: vi.fn(),
        sendEvents: vi.fn(),
      },
      configClient: {
        getConfig: vi.fn(async () => ({
          ...DEFAULT_BROWSER_CONFIG,
          backendBaseUrl: 'http://127.0.0.1:33080',
          backendHostPatterns: ['http://127.0.0.1:33080/*'],
          features: {
            ...DEFAULT_BROWSER_CONFIG.features,
            debug: false,
          },
        })),
        refreshConfig: vi.fn(),
        getExtractionDefaults: vi.fn(),
      },
      sessionManager: {
        getSessionIdentity: vi.fn(),
        startTabSession: vi.fn(),
        getActiveTabSession: vi.fn(),
      },
      eventQueue: {
        enqueueDwell: vi.fn(),
        enqueueImpression: vi.fn(),
        enqueueImmediate: vi.fn(),
        loadPersisted: vi.fn(),
        flushNow: vi.fn(),
        startPeriodicFlush: vi.fn(),
      },
    });

    await expect(coordinator.analyze(7)).resolves.toMatchObject({
      status: 'blocked',
      blockedReason: 'policy',
      reason: 'pageAccessMissing: Chrome did not expose the active tab URL. Grant site access and retry.',
      diagnostics: {
        access: {
          urlVisible: false,
          policyAllowed: false,
          reason: 'pageAccessMissing',
        },
      },
    });
  });

  it('injects the packaged content script and retries extraction when the first message misses', async () => {
    const sendMessage = vi
      .fn()
      .mockRejectedValueOnce(new Error('Receiving end does not exist.'))
      .mockResolvedValueOnce({
        snapshot: {
          url: 'https://example.com/article',
          canonicalUrl: 'https://example.com/article',
          domain: 'example.com',
          title: 'Example article',
          visibleText:
            'React and Vite work well together in modern frontend projects. '.repeat(40),
          selectedText: null,
          headings: [{ level: 1, text: 'Example article' }],
          links: [{ href: 'https://react.dev', text: 'React' }],
          hasPasswordInputs: false,
          contentHash: 'hash-article',
          extractionMeta: {
            visibleTextLength: 2400,
            selectedTextLength: 0,
            headingsCollected: 1,
            linksCollected: 1,
            visibleTextTruncated: false,
            selectedTextTruncated: false,
            headingsTruncated: false,
            linksTruncated: false,
          },
        },
        readabilityProbe: {
          isProbablyReaderable: true,
          articleLength: 1800,
          articleTextLength: 1900,
          parseSucceeded: true,
        },
      } satisfies ContentScriptResponse);

    const annotatePage = vi.fn(async () => ({
      headStatus: 'complete' as const,
      pageEntities: [
        {
          id: 'react',
          label: 'React',
          score: 0.9,
          description: 'UI library',
          source: 'backend' as const,
        },
      ],
      alternatives: [],
      graphRelations: [],
      bridgeSuggestions: [],
      memoryRecall: [],
      searchLinks: [],
      recommendations: [],
      metadata: {
        requestId: 'req-1',
        generatedAt: '2026-04-23T06:00:00Z',
        surfaceScope: 'browser_sidepanel' as const,
        modelFamily: 'browser_ranker' as const,
        modelVersion: '2026.04.23',
        scorerFallback: false,
      },
    }));

    globalThis.chrome = {
      tabs: {
        get: vi.fn(async () => ({ id: 7, url: 'https://example.com/article' })),
        sendMessage,
      },
      scripting: {
        executeScript: vi.fn(async () => [{ result: undefined }]),
      },
    } as unknown as typeof globalThis.chrome;

    const coordinator = createTabAnalysisCoordinator({
      backendClient: {
        annotatePage,
        sendEvents: vi.fn(),
      },
      configClient: {
        getConfig: vi.fn(async () => DEFAULT_BROWSER_CONFIG),
        refreshConfig: vi.fn(),
        getExtractionDefaults: vi.fn(),
      },
      sessionManager: {
        getSessionIdentity: vi.fn(async () => ({ visitorId: 'visitor-1', sessionId: 'session-1' })),
        startTabSession: vi.fn(async () => 'tab-session-1'),
        getActiveTabSession: vi.fn(async () => null),
      },
      eventQueue: {
        enqueueDwell: vi.fn(),
        enqueueImpression: vi.fn(),
        enqueueImmediate: vi.fn(),
        loadPersisted: vi.fn(),
        flushNow: vi.fn(),
        startPeriodicFlush: vi.fn(),
      },
    });

    await expect(coordinator.analyze(7)).resolves.toMatchObject({
      status: 'ok',
      tabId: 7,
      tabSessionId: 'tab-session-1',
      data: expect.objectContaining({
        metadata: expect.objectContaining({ requestId: 'req-1' }),
      }),
    });

    expect(chrome.scripting.executeScript).toHaveBeenCalledWith({
      target: { tabId: 7 },
      files: ['content-scripts/content.js'],
    });
    expect(sendMessage).toHaveBeenCalledTimes(2);
    expect(annotatePage).toHaveBeenCalledTimes(1);
  });
});
