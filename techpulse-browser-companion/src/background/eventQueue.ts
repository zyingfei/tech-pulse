import type { BrowserEventEnvelope, BrowserEventType } from '../shared/contracts/events';
import {
  DWELL_EVENT_TYPES,
  IMPRESSION_EVENT_TYPES,
  IMMEDIATE_EVENT_TYPES,
} from '../shared/contracts/events';
import { createStorageProvider, type JsonValue } from '../shared/storage/extensionStorage';
import type { BackendClient } from './backendClient';

interface QueuedEvent {
  event: BrowserEventEnvelope;
  retries: number;
  nextAttemptAt: number;
}

interface EventQueueStorage {
  queued: QueuedEvent[];
  bufferedImpressions: Record<string, QueuedEvent>;
}

export interface EventQueue {
  enqueueImmediate(event: BrowserEventEnvelope): Promise<void>;
  enqueueImpression(event: BrowserEventEnvelope): Promise<void>;
  enqueueDwell(event: BrowserEventEnvelope): Promise<void>;
  flushNow(force?: boolean): Promise<void>;
  loadPersisted(): Promise<void>;
  startPeriodicFlush(intervalMs: number): void;
}

const QUEUE_STORAGE_KEY = 'techpulse_event_queue';
const ALARM_NAME = 'techpulse_events_flush';

const nowMs = () => Date.now();

const dedupeKey = (event: BrowserEventEnvelope): string =>
  `${event.type}|${event.tabSessionId ?? 'no-tab'}|${typeof event.payload === 'object' && event.payload !== null
    ? (event.payload as { cardId?: string }).cardId ?? 'global'
    : 'global'}`;

const isDue = (item: QueuedEvent, now = nowMs(), force = false) =>
  force || item.nextAttemptAt <= now;

const createId = () =>
  typeof crypto.randomUUID === 'function' ? crypto.randomUUID() : `${nowMs()}-${Math.random()}`;

const nextDelayMs = (retries: number): number => {
  if (retries === 0) {
    return 0;
  }
  return Math.min(60_000, 1_000 * 2 ** retries);
};

const shouldFlushDwell = async (event: BrowserEventEnvelope): Promise<boolean> => {
  if (!event.tabId) {
    return false;
  }
  try {
    const tabs = await chrome.tabs.query({ active: true, currentWindow: true });
    return tabs[0]?.id === event.tabId;
  } catch {
    return false;
  }
};

export const createEventQueue = (backend: BackendClient): EventQueue => {
  const storage = createStorageProvider(chrome.storage.local);
  let state: EventQueueStorage = { queued: [], bufferedImpressions: {} };

  const persist = async () => {
    await storage.set({
      [QUEUE_STORAGE_KEY]: state,
    } as Record<string, JsonValue>);
  };

  const loadPersisted = async () => {
    const raw = await storage.get<Record<string, EventQueueStorage | undefined>>({
      [QUEUE_STORAGE_KEY]: {
        queued: [],
        bufferedImpressions: {},
      },
    });
    const saved = raw[QUEUE_STORAGE_KEY];
    if (saved?.queued) {
      state.queued = saved.queued;
    }
    if (saved?.bufferedImpressions) {
      state.bufferedImpressions = saved.bufferedImpressions;
    }
  };

  const addImmediate = async (event: BrowserEventEnvelope) => {
    state.queued.push({
      event: { ...event, eventId: event.eventId || createId() },
      retries: 0,
      nextAttemptAt: nowMs(),
    });
    await persist();
  };

  const addImpression = async (event: BrowserEventEnvelope) => {
    const key = dedupeKey(event);
    state.bufferedImpressions[key] = {
      event: { ...event, eventId: event.eventId || createId() },
      retries: 0,
      nextAttemptAt: nowMs(),
    };
    await persist();
  };

  const collectReady = async (force = false): Promise<QueuedEvent[]> => {
    const now = nowMs();
    const ready: QueuedEvent[] = [];
    const retained: QueuedEvent[] = [];

    for (const item of state.queued) {
      const due = isDue(item, now, force);
      if (!due) {
        retained.push(item);
        continue;
      }
      if (DWELL_EVENT_TYPES.has(item.event.type as BrowserEventType) && !(await shouldFlushDwell(item.event))) {
        item.nextAttemptAt = now + nextDelayMs(item.retries + 1);
        item.retries += 1;
        retained.push(item);
        continue;
      }
      ready.push(item);
    }

    for (const [key, item] of Object.entries(state.bufferedImpressions)) {
      if (!isDue(item, now, force)) {
        continue;
      }
      if (DWELL_EVENT_TYPES.has(item.event.type as BrowserEventType)) {
        continue;
      }
      ready.push(item);
      delete state.bufferedImpressions[key];
    }

    state.queued = retained;
    return ready;
  };

  const markSuccess = async (sent: QueuedEvent[]) => {
    const sentIds = new Set(sent.map((item) => item.event.eventId));
    state.queued = state.queued.filter((item) => !sentIds.has(item.event.eventId));
    await persist();
  };

  const isImmediateEvent = (type: BrowserEventType) => IMMEDIATE_EVENT_TYPES.has(type);

  const markFailure = async (failed: QueuedEvent[]) => {
    for (const item of failed) {
      item.retries += 1;
      item.nextAttemptAt = nowMs() + nextDelayMs(item.retries);
      state.queued.push(item);
    }
    await persist();
  };

  const flushNow = async (force = false) => {
    const ready = await collectReady(force);
    if (!ready.length) {
      return;
    }
    try {
      const payload = ready.map((entry) => entry.event);
      await backend.sendEvents(payload);
      await markSuccess(ready);
    } catch {
      await markFailure(ready);
    }
  };

  return {
    enqueueImmediate: async (event) => {
      await addImmediate(event);
      if (isImmediateEvent(event.type)) {
        void flushNow(true);
      }
    },
    enqueueImpression: async (event) => addImpression(event),
    enqueueDwell: async (event) => {
      if (!DWELL_EVENT_TYPES.has(event.type as BrowserEventType)) {
        await addImmediate(event);
        return;
      }
      await addImmediate(event);
    },
    loadPersisted,
    flushNow,
    startPeriodicFlush: (intervalMs) => {
      const minutes = Math.max(1, intervalMs / 60_000);
      chrome.alarms.create(ALARM_NAME, {
        periodInMinutes: minutes,
      });
    },
  };
};
