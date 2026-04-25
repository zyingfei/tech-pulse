import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import App from '../../entrypoints/sidepanel/App';

const createAnnotationData = (overrides: Record<string, unknown> = {}) => ({
  headStatus: 'complete' as const,
  pageEntities: [{ id: 'e1', label: 'React', score: 0.9, description: 'desc', source: 'backend' as const }],
  alternatives: [],
  graphRelations: [{ id: 'g1', from: 'React', to: 'Vite', type: 'ecosystem' }],
  bridgeSuggestions: [],
  memoryRecall: [],
  searchLinks: [{ id: 'search:e1', title: 'Search React', url: 'https://google.com?q=react' }],
  recommendations: [],
  metadata: {
    requestId: 'req-123',
    generatedAt: '2026-04-22T12:00:00Z',
    surfaceScope: 'browser_sidepanel' as const,
    modelFamily: 'browser_ranker' as const,
    modelVersion: '2026.04.22',
    scorerFallback: false,
  },
  ...overrides,
});

const createSnapshotDiagnostics = () => ({
  url: 'https://example.com',
  canonicalUrl: 'https://example.com',
  domain: 'example.com',
  title: 'React and Vite',
  contentHash: 'hash-1',
  extractionMeta: {
    visibleTextLength: 1_600,
    selectedTextLength: 0,
    headingsCollected: 3,
    linksCollected: 4,
    visibleTextTruncated: false,
    selectedTextTruncated: false,
    headingsTruncated: false,
    linksTruncated: false,
  },
  headingPreview: [{ level: 1, text: 'React and Vite' }],
  linkPreview: [{ href: 'https://example.com/react', text: 'React' }],
  readabilityProbe: {
    isProbablyReaderable: true,
    articleLength: 1_500,
    articleTextLength: 1_600,
    parseSucceeded: true,
  },
  pageShape: {
    shape: 'article_like',
    reason: 'readable_long_article',
    signals: {},
  },
  capture: {
    kind: 'coherent_article',
    reason: 'readable_long_article',
    confidence: 0.92,
    signals: {
      titleWordCount: 3,
      visibleTextLength: 1_600,
      selectedTextLength: 0,
      headingCount: 3,
      linkCount: 4,
      textPerLinkRatio: 400,
      articleLength: 1_500,
      articleTextLength: 1_600,
      isProbablyReaderable: true,
      parseSucceeded: true,
    },
  },
});

const createDiagnostics = () => ({
  access: {
    urlVisible: true,
    policyAllowed: true,
    reason: null,
    details: null,
  },
  capture: createSnapshotDiagnostics().capture,
  pageShape: createSnapshotDiagnostics().pageShape,
  sanityFilter: {
    suppressed: false,
    reason: 'none' as const,
    topEntityScore: 0.9,
    resultDiversity: 3,
    appliedMinTopEntityScore: 0.4,
    corroboratedEntityCount: 1,
    supportingSurfaceCount: 2,
    topEntityCorroborated: true,
    captureKind: 'coherent_article' as const,
  },
});

const buildChromeMock = ({
  annotationData = createAnnotationData(),
  storageGet = vi.fn(async () => ({ techpulse_debug: false })),
  storageSet = vi.fn(async () => undefined),
}: {
  annotationData?: ReturnType<typeof createAnnotationData>;
  storageGet?: ReturnType<typeof vi.fn>;
  storageSet?: ReturnType<typeof vi.fn>;
} = {}) => {
  const sendMessage = vi.fn(async (message: { type: string }) => {
    if (message.type === 'GET_SESSION_CONTEXT') {
      return { status: 'ok', identity: { visitorId: 'visitor-1', sessionId: 'session-1' } };
    }
    if (message.type === 'ANALYZE_ACTIVE_PAGE') {
      return {
        status: 'ok',
        uiStatus: 'ready',
        data: annotationData,
        tabId: 7,
        tabSessionId: 'tab-session-1',
        snapshot: createSnapshotDiagnostics(),
        diagnostics: createDiagnostics(),
      };
    }
    if (message.type === 'TRACK_EVENT') {
      return { status: 'ok' };
    }
    return { status: 'error', reason: 'unknown' };
  });

  return {
    runtime: {
      sendMessage,
    },
    permissions: {
      request: vi.fn(async () => true),
    },
    downloads: {
      download: vi.fn(async () => 1),
    },
    storage: {
      local: {
        get: storageGet,
        set: storageSet,
      },
    },
    sidePanel: {
      setPanelBehavior: vi.fn(async () => undefined),
    },
    tabs: {
      query: async () => [{ id: 1 }],
    },
    alarms: { create: vi.fn() },
    scripting: { executeScript: vi.fn() },
  };
};

describe('sidepanel App', () => {
  const openSpy = vi.fn();

  beforeEach(() => {
    vi.resetAllMocks();
    vi.stubGlobal('open', openSpy);
    globalThis.chrome = buildChromeMock() as unknown as typeof globalThis.chrome;
  });

  afterEach(() => {
    vi.unstubAllEnvs();
  });

  it('renders idle state without fixture cards and shows the analyze button', async () => {
    render(<App />);
    await waitFor(() => {
      expect(screen.getByText('TechPulse Browser Companion')).toBeInTheDocument();
      expect(screen.getByText('Analyze this page')).toBeInTheDocument();
    });
    expect(screen.queryByText('React')).not.toBeInTheDocument();
  });

  it('seeds debug visibility from the build-time env when storage is unset', async () => {
    vi.stubEnv('WXT_PUBLIC_TECHPULSE_BROWSER_DEBUG', 'TrUe');
    const storageGet = vi.fn(async () => ({ techpulse_debug: null }));
    const storageSet = vi.fn(async () => undefined);
    globalThis.chrome = buildChromeMock({ storageGet, storageSet }) as unknown as typeof globalThis.chrome;

    render(<App />);

    await waitFor(() => {
      expect(storageGet).toHaveBeenCalledWith({ techpulse_debug: null });
      expect(storageSet).toHaveBeenCalledWith({ techpulse_debug: true });
      expect(screen.getByText(/Debug identity:/)).not.toHaveClass('hidden');
    });
  });

  it('does not overwrite an explicit debug-off choice when the build-time env is enabled', async () => {
    vi.stubEnv('WXT_PUBLIC_TECHPULSE_BROWSER_DEBUG', '1');
    const storageGet = vi.fn(async () => ({ techpulse_debug: false }));
    const storageSet = vi.fn(async () => undefined);
    globalThis.chrome = buildChromeMock({ storageGet, storageSet }) as unknown as typeof globalThis.chrome;

    render(<App />);

    await waitFor(() => {
      expect(storageGet).toHaveBeenCalledWith({ techpulse_debug: null });
      expect(screen.getByText(/Debug identity:/)).toHaveClass('hidden');
    });
    expect(storageSet).not.toHaveBeenCalled();
  });

  it('moves to blocked state when analyze returns blocked result', async () => {
    const runtime = buildChromeMock();
    runtime.runtime.sendMessage = vi.fn(async (message: { type: string }) => {
      if (message.type === 'GET_SESSION_CONTEXT') {
        return { status: 'ok', identity: { visitorId: 'visitor-1', sessionId: 'session-1' } };
      }
      return {
        status: 'blocked',
        reason: 'policy blocked',
        blockedReason: 'policy',
      };
    }) as typeof runtime.runtime.sendMessage;
    globalThis.chrome = runtime as unknown as typeof globalThis.chrome;

    render(<App />);
    fireEvent.click(screen.getByRole('button', { name: /Analyze this page/i }));

    await waitFor(() => {
      expect(screen.getByText('policy blocked')).toBeInTheDocument();
      expect(
        screen.getByText(
          'Analysis stopped before extraction because the page did not meet policy or permission requirements.',
        ),
      ).toBeInTheDocument();
    });
    expect(screen.queryByText('React')).not.toBeInTheDocument();
  });

  it('renders an inline auth-needed card only for auth-required analyze errors', async () => {
    const runtime = buildChromeMock();
    runtime.runtime.sendMessage = vi.fn(async (message: { type: string }) => {
      if (message.type === 'GET_SESSION_CONTEXT') {
        return { status: 'ok', identity: { visitorId: 'visitor-1', sessionId: 'session-1' } };
      }
      if (message.type === 'ANALYZE_ACTIVE_PAGE') {
        return {
          status: 'error',
          reason: 'Authentication required. Sign in to TechPulse Alpha and retry.',
          authRequired: true,
          signInUrl: 'https://alpha.techpulse.example',
        };
      }
      return { status: 'ok' };
    }) as typeof runtime.runtime.sendMessage;
    globalThis.chrome = runtime as unknown as typeof globalThis.chrome;

    render(<App />);
    fireEvent.click(screen.getByRole('button', { name: /Analyze this page/i }));

    const signInButton = await screen.findByRole('button', {
      name: 'Sign in to TechPulse Alpha',
    });
    expect(screen.getByText('Your Cloudflare Access session is missing or expired.')).toBeInTheDocument();

    fireEvent.click(signInButton);

    expect(openSpy).toHaveBeenCalledWith(
      'https://alpha.techpulse.example',
      '_blank',
      'noopener,noreferrer',
    );
  });

  it('retries an auth-required analyze request once when the side panel becomes visible', async () => {
    Object.defineProperty(document, 'visibilityState', {
      configurable: true,
      value: 'hidden',
    });
    const runtime = buildChromeMock();
    let analyzeAttempts = 0;
    runtime.runtime.sendMessage = vi.fn(async (message: { type: string }) => {
      if (message.type === 'GET_SESSION_CONTEXT') {
        return { status: 'ok', identity: { visitorId: 'visitor-1', sessionId: 'session-1' } };
      }
      if (message.type === 'ANALYZE_ACTIVE_PAGE') {
        analyzeAttempts += 1;
        return {
          status: 'error',
          reason: 'Authentication required. Sign in to TechPulse Alpha and retry.',
          authRequired: true,
          signInUrl: 'https://alpha.techpulse.example',
        };
      }
      return { status: 'ok' };
    }) as typeof runtime.runtime.sendMessage;
    globalThis.chrome = runtime as unknown as typeof globalThis.chrome;

    render(<App />);
    fireEvent.click(screen.getByRole('button', { name: /Analyze this page/i }));

    await screen.findByRole('button', { name: 'Sign in to TechPulse Alpha' });
    expect(analyzeAttempts).toBe(1);

    Object.defineProperty(document, 'visibilityState', {
      configurable: true,
      value: 'visible',
    });
    await act(async () => {
      document.dispatchEvent(new Event('visibilitychange'));
    });

    await waitFor(() => {
      expect(analyzeAttempts).toBe(2);
    });

    await act(async () => {
      document.dispatchEvent(new Event('visibilitychange'));
    });
    await waitFor(() => {
      expect(analyzeAttempts).toBe(2);
    });
  });

  it('requests page access and retries when Chrome hides the active tab URL', async () => {
    const runtime = buildChromeMock();
    let analyzeAttempts = 0;
    runtime.runtime.sendMessage = vi.fn(async (message: { type: string }) => {
      if (message.type === 'GET_SESSION_CONTEXT') {
        return { status: 'ok', identity: { visitorId: 'visitor-1', sessionId: 'session-1' } };
      }
      if (message.type === 'ANALYZE_ACTIVE_PAGE') {
        analyzeAttempts += 1;
        if (analyzeAttempts === 1) {
          return {
            status: 'blocked',
            reason: 'pageAccessMissing: Chrome did not expose the active tab URL. Grant site access and retry.',
          };
        }
        return {
          status: 'ok',
          uiStatus: 'ready',
          data: createAnnotationData(),
          tabId: 7,
          tabSessionId: 'tab-session-1',
          snapshot: createSnapshotDiagnostics(),
          diagnostics: createDiagnostics(),
        };
      }
      return { status: 'ok' };
    }) as typeof runtime.runtime.sendMessage;
    globalThis.chrome = runtime as unknown as typeof globalThis.chrome;

    render(<App />);
    fireEvent.click(screen.getByRole('button', { name: /Analyze this page/i }));

    const grantButton = await screen.findByRole('button', { name: /Grant page access/i });
    fireEvent.click(grantButton);

    await waitFor(() => {
      expect(runtime.permissions.request).toHaveBeenCalledWith({
        origins: ['http://*/*', 'https://*/*'],
      });
    });

    await waitFor(() => {
      expect(
        screen.getByText(
          'Analysis complete. Review the map first, then use Details if you need the evidence trail.',
        ),
      ).toBeInTheDocument();
      expect(screen.getAllByText('React').length).toBeGreaterThan(0);
    });
  });

  it('opens card actions and preserves the analyzed tab context for tracking', async () => {
    const runtime = buildChromeMock();
    globalThis.chrome = runtime as unknown as typeof globalThis.chrome;

    render(<App />);
    fireEvent.click(screen.getByRole('button', { name: /Analyze this page/i }));

    const [openButton] = await screen.findAllByRole('button', { name: 'Open' });
    expect(screen.getByText('Anchor')).toBeInTheDocument();
    fireEvent.click(openButton);

    await waitFor(() => {
      expect(openSpy).toHaveBeenCalledWith(
        'https://www.google.com/search?q=React',
        '_blank',
        'noopener,noreferrer',
      );
    });

    await waitFor(() => {
      expect(runtime.runtime.sendMessage).toHaveBeenCalledWith(
        expect.objectContaining({
          type: 'TRACK_EVENT',
          event: expect.objectContaining({
            type: 'entity_click',
            tabId: 7,
            tabSessionId: 'tab-session-1',
            pageUrl: 'https://example.com',
            requestId: 'req-123',
            payload: expect.objectContaining({
              cardId: 'e1',
              source: 'pageEntities',
              tab: 'grouped',
            }),
          }),
        }),
      );
    });
  });

  it('warns once and falls back to null requestId when annotate metadata is missing', async () => {
    const runtime = buildChromeMock();
    runtime.runtime.sendMessage = vi.fn(async (message: { type: string }) => {
      if (message.type === 'GET_SESSION_CONTEXT') {
        return { status: 'ok', identity: { visitorId: 'visitor-1', sessionId: 'session-1' } };
      }
      if (message.type === 'ANALYZE_ACTIVE_PAGE') {
        const data = createAnnotationData() as { metadata?: unknown };
        delete data.metadata;
        return {
          status: 'ok',
          uiStatus: 'ready',
          data,
          tabId: 7,
          tabSessionId: 'tab-session-1',
          snapshot: createSnapshotDiagnostics(),
          diagnostics: createDiagnostics(),
        };
      }
      if (message.type === 'TRACK_EVENT') {
        return { status: 'ok' };
      }
      return { status: 'error', reason: 'unknown' };
    }) as typeof runtime.runtime.sendMessage;
    globalThis.chrome = runtime as unknown as typeof globalThis.chrome;
    const warnSpy = vi.spyOn(console, 'warn').mockImplementation(() => undefined);

    render(<App />);
    fireEvent.click(screen.getByRole('button', { name: /Analyze this page/i }));

    const [openButton] = await screen.findAllByRole('button', { name: 'Open' });
    fireEvent.click(openButton);

    await waitFor(() => {
      expect(runtime.runtime.sendMessage).toHaveBeenCalledWith(
        expect.objectContaining({
          type: 'TRACK_EVENT',
          event: expect.objectContaining({
            type: 'entity_click',
            requestId: null,
          }),
        }),
      );
    });

    expect(warnSpy).toHaveBeenCalledTimes(1);
    expect(warnSpy).toHaveBeenCalledWith(
      'annotate response missing metadata.requestId — update gateway',
    );
  });

  it('renders grouped cards under the map tab without minting new card ids', async () => {
    const runtime = buildChromeMock();
    globalThis.chrome = runtime as unknown as typeof globalThis.chrome;

    render(<App />);
    fireEvent.click(screen.getByRole('button', { name: /Analyze this page/i }));

    await waitFor(() => {
      expect(screen.getByText('Anchor')).toBeInTheDocument();
      expect(screen.getByRole('heading', { name: 'React' })).toBeInTheDocument();
      expect(screen.getByText('React → Vite')).toBeInTheDocument();
      expect(screen.getByText('Search React')).toBeInTheDocument();
    });

    expect(screen.getByRole('button', { name: 'Map' })).toHaveClass('tabButtonActive');
  });

  it('shows the page-shape blocked copy in the redesigned shell', async () => {
    const runtime = buildChromeMock();
    runtime.runtime.sendMessage = vi.fn(async (message: { type: string }) => {
      if (message.type === 'GET_SESSION_CONTEXT') {
        return { status: 'ok', identity: { visitorId: 'visitor-1', sessionId: 'session-1' } };
      }
      return {
        status: 'blocked',
        reason: 'This page looks like a link index rather than a single technical article.',
        blockedReason: 'page_shape_index',
      };
    }) as typeof runtime.runtime.sendMessage;
    globalThis.chrome = runtime as unknown as typeof globalThis.chrome;

    render(<App />);
    fireEvent.click(screen.getByRole('button', { name: /Analyze this page/i }));

    await waitFor(() => {
      expect(
        screen.getByText('This page looks more like an index or feed than a single technical article.'),
      ).toBeInTheDocument();
      expect(screen.getByText(/Select a focused passage and retry if needed/)).toBeInTheDocument();
    });
  });

  it('downloads a debug report after an analysis attempt', async () => {
    const runtime = buildChromeMock();
    globalThis.chrome = runtime as unknown as typeof globalThis.chrome;
    const originalCreateObjectURL = URL.createObjectURL;
    const originalRevokeObjectURL = URL.revokeObjectURL;
    Object.defineProperty(URL, 'createObjectURL', {
      configurable: true,
      value: vi.fn(() => 'blob:debug-report'),
    });
    Object.defineProperty(URL, 'revokeObjectURL', {
      configurable: true,
      value: vi.fn(() => undefined),
    });

    render(<App />);
    fireEvent.click(screen.getByRole('button', { name: /Analyze this page/i }));

    await screen.findByRole('heading', { name: 'React' });

    const downloadButton = screen.getByRole('button', { name: /Download Debug Report/i });
    expect(downloadButton).toBeEnabled();
    fireEvent.click(downloadButton);

    await waitFor(() => {
      expect(runtime.downloads.download).toHaveBeenCalledWith(
        expect.objectContaining({
          url: 'blob:debug-report',
          filename: expect.stringMatching(/^techpulse-debug-example\.com-/),
          saveAs: false,
        }),
      );
    });

    Object.defineProperty(URL, 'createObjectURL', {
      configurable: true,
      value: originalCreateObjectURL,
    });
    Object.defineProperty(URL, 'revokeObjectURL', {
      configurable: true,
      value: originalRevokeObjectURL,
    });
  });

  it('renders provenance tooltip controls when debug is on and reason codes are present', async () => {
    const runtime = buildChromeMock({
      annotationData: createAnnotationData({
        pageEntities: [
          {
            id: 'e1',
            label: 'React',
            score: 0.9,
            description: 'desc',
            source: 'backend' as const,
            reasonCodes: ['heading×1', 'body×3'],
          },
        ],
      }),
      storageGet: vi.fn(async () => ({ techpulse_debug: true })),
    });
    globalThis.chrome = runtime as unknown as typeof globalThis.chrome;

    render(<App />);
    fireEvent.click(screen.getByRole('button', { name: /Analyze this page/i }));

    await waitFor(() => {
      expect(screen.getByRole('button', { name: 'Show provenance for React' })).toBeInTheDocument();
      expect(screen.getAllByText('heading×1 • body×3').length).toBeGreaterThan(0);
    });
  });

  it('omits provenance tooltip controls when debug is off', async () => {
    const runtime = buildChromeMock({
      annotationData: createAnnotationData({
        pageEntities: [
          {
            id: 'e1',
            label: 'React',
            score: 0.9,
            description: 'desc',
            source: 'backend' as const,
            reasonCodes: ['heading×1', 'body×3'],
          },
        ],
      }),
      storageGet: vi.fn(async () => ({ techpulse_debug: false })),
    });
    globalThis.chrome = runtime as unknown as typeof globalThis.chrome;

    render(<App />);
    fireEvent.click(screen.getByRole('button', { name: /Analyze this page/i }));

    await waitFor(() => {
      expect(screen.getAllByText('React').length).toBeGreaterThan(0);
    });
    expect(screen.queryByRole('button', { name: 'Show provenance for React' })).not.toBeInTheDocument();
    expect(screen.queryByText('heading×1 • body×3')).not.toBeInTheDocument();
  });

  it('renders provenance tooltip controls from candidate sources when reason codes are absent', async () => {
    const runtime = buildChromeMock({
      annotationData: createAnnotationData({
        debug: {
          candidateSources: {
            e1: ['meili_title', 'ac_body'],
          },
        },
      }),
      storageGet: vi.fn(async () => ({ techpulse_debug: true })),
    });
    globalThis.chrome = runtime as unknown as typeof globalThis.chrome;

    render(<App />);
    fireEvent.click(screen.getByRole('button', { name: /Analyze this page/i }));

    await waitFor(() => {
      expect(screen.getByRole('button', { name: 'Show provenance for React' })).toBeInTheDocument();
      expect(screen.getAllByText('meili_title • ac_body').length).toBeGreaterThan(0);
    });
  });

  it('omits provenance tooltip controls when reason codes are empty', async () => {
    const runtime = buildChromeMock({
      annotationData: createAnnotationData({
        pageEntities: [
          {
            id: 'e1',
            label: 'React',
            score: 0.9,
            description: 'desc',
            source: 'backend' as const,
            reasonCodes: [],
          },
        ],
      }),
      storageGet: vi.fn(async () => ({ techpulse_debug: true })),
    });
    globalThis.chrome = runtime as unknown as typeof globalThis.chrome;

    render(<App />);
    fireEvent.click(screen.getByRole('button', { name: /Analyze this page/i }));

    await waitFor(() => {
      expect(screen.getAllByText('React').length).toBeGreaterThan(0);
    });
    expect(screen.queryByRole('button', { name: 'Show provenance for React' })).not.toBeInTheDocument();
  });
});
