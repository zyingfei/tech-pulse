import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { sendRuntimeMessageWithTimeout } from '../../../src/shared/utils/runtimeMessaging';

describe('sendRuntimeMessageWithTimeout', () => {
  beforeEach(() => {
    vi.useFakeTimers();
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.restoreAllMocks();
  });

  it('resolves when runtime messaging replies before the timeout', async () => {
    globalThis.chrome = {
      runtime: {
        sendMessage: vi.fn(async () => ({ ok: true })),
      },
    } as unknown as typeof globalThis.chrome;

    await expect(sendRuntimeMessageWithTimeout<{ ok: boolean }>({ type: 'PING' }, 1_000)).resolves.toEqual({
      ok: true,
    });
  });

  it('rejects when runtime messaging hangs past the timeout', async () => {
    globalThis.chrome = {
      runtime: {
        sendMessage: vi.fn(() => new Promise(() => undefined)),
      },
    } as unknown as typeof globalThis.chrome;

    const pending = sendRuntimeMessageWithTimeout({ type: 'PING' }, 1_000).catch((error) => error);
    await vi.advanceTimersByTimeAsync(1_000);

    const error = await pending;
    expect(error).toBeInstanceOf(Error);
    expect((error as Error).message).toBe('runtime.sendMessage timed out after 1000ms');
  });

  it('uses a 30 second default timeout for alpha latency', async () => {
    globalThis.chrome = {
      runtime: {
        sendMessage: vi.fn(() => new Promise(() => undefined)),
      },
    } as unknown as typeof globalThis.chrome;

    const pending = sendRuntimeMessageWithTimeout({ type: 'ANALYZE_ACTIVE_PAGE' }).catch((error) => error);
    await vi.advanceTimersByTimeAsync(29_999);

    let settled = false;
    void pending.then(() => {
      settled = true;
    });
    await vi.runOnlyPendingTimersAsync();

    const error = await pending;
    expect(settled).toBe(true);
    expect(error).toBeInstanceOf(Error);
    expect((error as Error).message).toBe('runtime.sendMessage timed out after 30000ms');
  });
});
