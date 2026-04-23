import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import App from '../../entrypoints/sidepanel/App';

const createAnnotationData = () => ({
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
});

const buildChromeMock = () => {
  const sendMessage = vi.fn(async (message: { type: string }) => {
    if (message.type === 'GET_SESSION_CONTEXT') {
      return { status: 'ok', identity: { visitorId: 'visitor-1', sessionId: 'session-1' } };
    }
    if (message.type === 'ANALYZE_ACTIVE_PAGE') {
      return {
        status: 'ok',
        uiStatus: 'ready',
        data: createAnnotationData(),
        tabId: 7,
        tabSessionId: 'tab-session-1',
        snapshot: {
          url: 'https://example.com',
          readabilityProbe: {
            isProbablyReaderable: true,
            articleLength: 1_500,
            articleTextLength: 1_600,
            parseSucceeded: true,
          },
        },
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
    storage: {
      local: {
        get: async () => ({ techpulse_debug: false }),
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

  it('renders idle state without fixture cards and shows the analyze button', async () => {
    render(<App />);
    await waitFor(() => {
      expect(screen.getByText('TechPulse Browser Companion')).toBeInTheDocument();
      expect(screen.getByText('Analyze this page')).toBeInTheDocument();
    });
    expect(screen.queryByText('React')).not.toBeInTheDocument();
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
        tabSessionId: undefined,
        data: undefined,
        snapshot: undefined,
      };
    }) as typeof runtime.runtime.sendMessage;
    globalThis.chrome = runtime as unknown as typeof globalThis.chrome;

    render(<App />);
    fireEvent.click(screen.getByRole('button', { name: /Analyze this page/i }));

    await waitFor(() => {
      expect(screen.getByText('policy blocked')).toBeInTheDocument();
      expect(screen.getByText('Page blocked by policy before extraction.')).toBeInTheDocument();
    });
    expect(screen.queryByText('React')).not.toBeInTheDocument();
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
          data: {
            headStatus: 'complete',
            pageEntities: [{ id: 'e1', label: 'React', score: 0.9, description: 'desc', source: 'backend' }],
            alternatives: [],
            graphRelations: [],
            bridgeSuggestions: [],
            memoryRecall: [],
            searchLinks: [],
          },
          tabId: 7,
          tabSessionId: 'tab-session-1',
          snapshot: { url: 'https://example.com' },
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
      expect(screen.getByText('Analysis complete.')).toBeInTheDocument();
      expect(screen.getByText('React')).toBeInTheDocument();
    });
  });

  it('opens card actions and preserves the analyzed tab context for tracking', async () => {
    const runtime = buildChromeMock();
    globalThis.chrome = runtime as unknown as typeof globalThis.chrome;

    render(<App />);
    fireEvent.click(screen.getByRole('button', { name: /Analyze this page/i }));

    const [openButton] = await screen.findAllByRole('button', { name: 'Open' });
    expect(screen.getByText('Page Entities')).toBeInTheDocument();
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
              tab: 'overview',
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
          snapshot: {
            url: 'https://example.com',
            readabilityProbe: {
              isProbablyReaderable: true,
              articleLength: 1_500,
              articleTextLength: 1_600,
              parseSucceeded: true,
            },
          },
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

  it('renders grouped cards under the anchor tab without minting new card ids', async () => {
    const runtime = buildChromeMock();
    globalThis.chrome = runtime as unknown as typeof globalThis.chrome;

    render(<App />);
    fireEvent.click(screen.getByRole('button', { name: /Analyze this page/i }));

    const groupedTab = await screen.findByRole('button', { name: 'Grouped' });
    fireEvent.click(groupedTab);

    await waitFor(() => {
      expect(screen.getByRole('heading', { name: 'React' })).toBeInTheDocument();
      expect(screen.getByText('React → Vite')).toBeInTheDocument();
      expect(screen.getByText('Search React')).toBeInTheDocument();
    });

    expect(runtime.runtime.sendMessage).toHaveBeenCalledWith(
      expect.objectContaining({
        type: 'TRACK_EVENT',
        event: expect.objectContaining({
          type: 'grouped_tab_viewed',
        }),
      }),
    );
  });

  it('shows the page-shape blocked copy and retry affordance', async () => {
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
        screen.getByText('This page looks like a link index rather than a single technical article.'),
      ).toBeInTheDocument();
      expect(screen.getByRole('button', { name: 'Select text and re-analyze' })).toBeInTheDocument();
    });
  });
});
