import { describe, expect, it, vi } from 'vitest';
import { createTabAnalysisCoordinator } from '../../../src/background/tabAnalysisCoordinator';
import { DEFAULT_BROWSER_CONFIG } from '../../../src/shared/contracts/config';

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
});
