import { beforeEach, describe, expect, it, vi } from 'vitest';
import { createTabAnalysisCoordinator } from '../../../src/background/tabAnalysisCoordinator';
import { DEFAULT_BROWSER_CONFIG } from '../../../src/shared/contracts/config';
import type { ContentScriptResponse } from '../../../src/shared/contracts/internalMessaging';

const createSnapshot = () => ({
  url: 'https://example.com/index',
  canonicalUrl: 'https://example.com/index',
  domain: 'example.com',
  title: 'Index page',
  visibleText: 'Short text',
  selectedText: null,
  headings: [],
  links: Array.from({ length: 40 }, (_, index) => ({
    href: `https://example.com/${index}`,
    text: `Link ${index}`,
  })),
  hasPasswordInputs: false,
  contentHash: 'hash-1',
  extractionMeta: {
    visibleTextLength: 10,
    selectedTextLength: 0,
    headingsCollected: 0,
    linksCollected: 40,
    visibleTextTruncated: false,
    selectedTextTruncated: false,
    headingsTruncated: false,
    linksTruncated: false,
  },
});

describe('tabAnalysisCoordinator page shape guard', () => {
  beforeEach(() => {
    vi.resetAllMocks();
    globalThis.chrome = {
      tabs: {
        get: vi.fn(async () => ({ id: 7, url: 'https://example.com/index' })),
        sendMessage: vi.fn(async (): Promise<ContentScriptResponse> => ({
          snapshot: createSnapshot(),
          readabilityProbe: {
            isProbablyReaderable: false,
            articleLength: null,
            articleTextLength: null,
            parseSucceeded: false,
            errorKind: 'not_attempted',
          },
        })),
      },
    } as unknown as typeof globalThis.chrome;
  });

  it('blocks backend annotation for multi-topic index pages', async () => {
    const backendClient = {
      annotatePage: vi.fn(),
      sendEvents: vi.fn(),
    };
    const eventQueue = {
      enqueueImmediate: vi.fn(async () => undefined),
      enqueueImpression: vi.fn(async () => undefined),
      enqueueDwell: vi.fn(async () => undefined),
      flushNow: vi.fn(async () => undefined),
      loadPersisted: vi.fn(async () => undefined),
      startPeriodicFlush: vi.fn(),
    };
    const coordinator = createTabAnalysisCoordinator({
      backendClient,
      configClient: {
        getConfig: vi.fn(async () => DEFAULT_BROWSER_CONFIG),
        refreshConfig: vi.fn(async () => DEFAULT_BROWSER_CONFIG),
        getExtractionDefaults: vi.fn(async () => DEFAULT_BROWSER_CONFIG.extractionDefaults),
      },
      sessionManager: {
        getSessionIdentity: vi.fn(async () => ({ visitorId: 'visitor-1', sessionId: 'session-1' })),
        startTabSession: vi.fn(async () => 'tab-session-1'),
        getActiveTabSession: vi.fn(async () => null),
      },
      eventQueue,
    });

    const result = await coordinator.analyze(7);

    expect(result).toMatchObject({
      status: 'blocked',
      blockedReason: 'page_shape_index',
    });
    expect(backendClient.annotatePage).not.toHaveBeenCalled();
    expect(eventQueue.enqueueImmediate).toHaveBeenCalledWith(
      expect.objectContaining({
        type: 'page_analyzed',
        requestId: null,
        payload: expect.objectContaining({
          blockedReason: 'page_shape_index',
          shape: 'multi_topic_index',
        }),
      }),
    );
  });
});
