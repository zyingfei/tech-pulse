import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import App from '../../entrypoints/sidepanel/App';

const buildChromeMock = () => {
  const sendMessage = vi.fn(async (message: { type: string }) => {
    if (message.type === 'GET_SESSION_CONTEXT') {
      return { status: 'ok', identity: { visitorId: 'visitor-1', sessionId: 'session-1' } };
    }
    if (message.type === 'ANALYZE_ACTIVE_PAGE') {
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
        tabSessionId: 'tab-session-1',
        snapshot: { url: 'https://example.com' },
      };
    }
    return { status: 'error', reason: 'unknown' };
  });

  return {
    runtime: {
      sendMessage,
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
  beforeEach(() => {
    vi.resetAllMocks();
    globalThis.chrome = buildChromeMock() as unknown as typeof globalThis.chrome;
  });

  it('renders idle state with fixture data and analyze button', async () => {
    render(<App />);
    await waitFor(() => {
      expect(screen.getByText('TechPulse Browser Companion')).toBeInTheDocument();
      expect(screen.getByText('Analyze this page')).toBeInTheDocument();
      expect(screen.getByText('React')).toBeInTheDocument();
    });
  });

  it('moves to blocked state when analyze returns blocked result', async () => {
    const runtime = buildChromeMock();
    runtime.runtime.sendMessage = vi.fn(async (message: { type: string }) => {
      if (message.type === 'GET_SESSION_CONTEXT') {
        return { status: 'ok', identity: { visitorId: 'visitor-1', sessionId: 'session-1' } };
      }
      return { status: 'blocked', reason: 'policy blocked', tabSessionId: undefined, data: undefined, snapshot: undefined };
    }) as typeof runtime.runtime.sendMessage;
    globalThis.chrome = runtime as unknown as typeof globalThis.chrome;

    render(<App />);
    fireEvent.click(screen.getByRole('button', { name: /Analyze this page/i }));

    await waitFor(() => {
      expect(screen.getByText('policy blocked')).toBeInTheDocument();
      expect(screen.getByText('Page blocked by policy before extraction.')).toBeInTheDocument();
    });
  });
});
