import { beforeEach, describe, expect, it, vi } from 'vitest';
import { createEventQueue } from '../../../src/background/eventQueue';
import {
  CAUSAL_EVENT_TYPES,
  type BrowserEventEnvelope,
} from '../../../src/shared/contracts/events';

const createTestChrome = (initialActiveTab = 1) => {
  const storage: Record<string, unknown> = {};
  const chromeStub: {
    storage: {
      local: {
        get: (keys: string | string[] | Record<string, unknown> | null) => Promise<unknown>;
        set: (values: Record<string, unknown>) => Promise<void>;
      };
      session: {
        get: () => Promise<Record<string, unknown>>;
        set: () => Promise<void>;
      };
      onChanged: { addListener: () => void };
    };
    tabs: {
      query: () => Promise<Array<{ id: number }>>;
    };
    alarms: { create: () => void };
    scripting: { executeScript: () => Promise<unknown[]> };
  } = {
    storage: {
      local: {
        async get<T>(keys: string | string[] | Record<string, unknown> | null): Promise<T> {
          if (keys === null || keys === undefined) {
            return storage as T;
          }
          if (typeof keys === 'string') {
            return { [keys]: storage[keys] ?? null } as T;
          }
          if (Array.isArray(keys)) {
            const result: Record<string, unknown> = {};
            for (const key of keys) {
              result[key] = storage[key] ?? null;
            }
            return result as T;
          }
          const template = keys;
          const result: Record<string, unknown> = {};
          for (const key of Object.keys(template)) {
            result[key] = storage[key] ?? template[key];
          }
          return result as T;
        },
        async set(values: Record<string, unknown>) {
          Object.assign(storage, values);
        },
      },
      session: {
        async get() {
          return {};
        },
        async set() {},
      },
      onChanged: { addListener: () => {} },
    },
    tabs: {
      async query() {
        return [{ id: initialActiveTab }];
      },
    },
    alarms: {
      create: () => {},
    },
    scripting: {
      executeScript: async () => [],
    },
  };

  return chromeStub;
};

const createEvent = (overrides: Partial<BrowserEventEnvelope> = {}): BrowserEventEnvelope => ({
  eventId: 'evt-1',
  type: 'entity_impression',
  occurredAt: new Date().toISOString(),
  visitorId: 'visitor-1',
  sessionId: 'session-1',
  tabSessionId: 'tab-session-1',
  tabId: 1,
  pageUrl: 'https://example.com',
  requestId: null,
  payload: { cardId: 'card-1', source: 'pageEntities' },
  ...overrides,
});

describe('eventQueue', () => {
  beforeEach(() => {
    vi.resetAllMocks();
  });

  it('dedupes impression events using same card key', async () => {
    const stub = createTestChrome();
    globalThis.chrome = stub as unknown as typeof globalThis.chrome;

    const sendEvents = vi.fn().mockResolvedValue(undefined);
    const backend = {
      annotatePage: async () => {
        throw new Error('not used');
      },
      sendEvents,
    };
    const queue = createEventQueue(backend);
    await queue.loadPersisted();

    await queue.enqueueImpression(createEvent());
    await queue.enqueueImpression(createEvent());
    await queue.flushNow(true);

    expect(sendEvents).toHaveBeenCalledTimes(1);
    expect(sendEvents).toHaveBeenCalledWith([
      expect.objectContaining({
        type: 'entity_impression',
        eventId: 'evt-1',
      }),
    ]);
  });

  it('flushes immediate clicks right away', async () => {
    const stub = createTestChrome();
    globalThis.chrome = stub as unknown as typeof globalThis.chrome;
    const sendEvents = vi.fn().mockResolvedValue(undefined);
    const backend = {
      annotatePage: async () => {
        throw new Error('not used');
      },
      sendEvents,
    };
    const queue = createEventQueue(backend);

    await queue.enqueueImmediate({
      ...createEvent(),
      type: 'entity_click',
      eventId: 'evt-click',
      payload: { cardId: 'card-2', source: 'pageEntities' },
    });

    expect(sendEvents).toHaveBeenCalledTimes(1);
    expect(sendEvents).toHaveBeenCalledWith([
      expect.objectContaining({
        type: 'entity_click',
        eventId: 'evt-click',
      }),
    ]);
  });

  it('preserves dwell event identity when retries happen', async () => {
    const stub = createTestChrome(1);
    globalThis.chrome = stub as unknown as typeof globalThis.chrome;
    const sendEvents = vi.fn().mockResolvedValue(undefined);
    const backend = {
      annotatePage: async () => {
        throw new Error('not used');
      },
      sendEvents,
    };
    const queue = createEventQueue(backend);

    await queue.enqueueDwell({
      ...createEvent({
        eventId: 'dwell-1',
        type: 'page_dwell_10s',
        payload: { seconds: 10 },
        tabId: 2,
      }),
    });

    await queue.flushNow(true);
    expect(sendEvents).toHaveBeenCalledTimes(0);

    const tabs = stub.tabs;
    vi.spyOn(tabs, 'query').mockResolvedValue([{ id: 2 }]);

    await queue.flushNow(true);
    expect(sendEvents).toHaveBeenCalledTimes(1);
    expect(sendEvents).toHaveBeenCalledWith([
      expect.objectContaining({
        eventId: 'dwell-1',
        type: 'page_dwell_10s',
      }),
    ]);
  });

  it('classifies the new event types with the expected causal behavior', () => {
    expect(CAUSAL_EVENT_TYPES.has('weak_result_suppressed')).toBe(true);
    expect(CAUSAL_EVENT_TYPES.has('page_shape_evaluated')).toBe(false);
    expect(CAUSAL_EVENT_TYPES.has('grouped_tab_viewed')).toBe(false);
    expect(CAUSAL_EVENT_TYPES.has('overview_tab_viewed')).toBe(false);
  });
});
