import '@testing-library/jest-dom';
import { vi } from 'vitest';

export const createChromeStorageMock = () => {
  const storage: Record<string, unknown> = {};
  return {
    async get<T>(keys: string | string[] | Record<string, unknown> | null): Promise<T> {
      if (keys === null) {
        return storage as unknown as T;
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
      for (const [key, value] of Object.entries(template)) {
        result[key] = storage[key] ?? value;
      }
      return result as T;
    },
    async set(values: Record<string, unknown>): Promise<void> {
      Object.assign(storage, values);
    },
  };
};

export const createChromeMock = () => {
  const storageLocal = createChromeStorageMock();
  const storageSession = createChromeStorageMock();
  const activeTabId = { value: 1 };

  return {
    storage: {
      local: storageLocal,
      session: storageSession,
      onChanged: { addListener: () => {} },
    },
    runtime: {
      onInstalled: { addListener: vi.fn() },
      onStartup: { addListener: vi.fn() },
      sendMessage: vi.fn(),
      onMessage: { addListener: vi.fn() },
      onConnect: { addListener: vi.fn() },
    },
    permissions: {
      request: vi.fn(async () => true),
    },
    sidePanel: {
      setPanelBehavior: vi.fn(async () => undefined),
    },
    tabs: {
      query: vi.fn(async () => [{ id: activeTabId.value }]),
      get: vi.fn(async (tabId: number) => ({ id: tabId, url: `https://example.com/${tabId}` })),
    },
    scripting: {
      executeScript: vi.fn(),
    },
    alarms: {
      create: vi.fn(),
      onAlarm: { addListener: vi.fn() },
    },
  };
};
