import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  BackendAuthRequiredError,
  createBackendClient,
} from '../../../src/background/backendClient';
import * as environment from '../../../src/shared/utils/environment';
import type { BrowserEventEnvelope } from '../../../src/shared/contracts/events';
import { DEFAULT_BROWSER_CONFIG } from '../../../src/shared/contracts/config';

const configProvider = async () => ({
  ...DEFAULT_BROWSER_CONFIG,
  backendBaseUrl: 'https://backend.example',
  backendHostPatterns: ['https://backend.example/*'],
  userExcludedDomains: [],
  features: {
    ...DEFAULT_BROWSER_CONFIG.features,
    debug: false,
  },
});

const sampleEvent: BrowserEventEnvelope = {
  eventId: 'evt-1',
  type: 'entity_click',
  occurredAt: '2026-04-22T12:00:00Z',
  visitorId: 'visitor-1',
  sessionId: 'session-1',
  tabSessionId: 'tab-session-1',
  tabId: 7,
  pageUrl: 'https://example.com',
  requestId: 'req-123',
  payload: {
    cardId: 'card-1',
    source: 'pageEntities',
  },
};

describe('backendClient.sendEvents', () => {
  afterEach(() => {
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
  });

  it('logs structured rejections in dev builds and accepts the new shape', async () => {
    vi.spyOn(environment, 'isDevBuild').mockReturnValue(true);
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => ({
        ok: true,
        json: async () => ({
          accepted: 0,
          rejected: [{ eventId: 'evt-1', reason: 'requestId_required' }],
        }),
      })),
    );
    const warnSpy = vi.spyOn(console, 'warn').mockImplementation(() => undefined);

    const client = createBackendClient(configProvider);

    await expect(client.sendEvents([sampleEvent])).resolves.toBeUndefined();
    expect(fetch).toHaveBeenCalledWith(
      'https://backend.example/api/browser/events:batch',
      expect.objectContaining({
        credentials: 'include',
      }),
    );
    expect(warnSpy).toHaveBeenCalledWith('[events:batch] rejected', [
      { eventId: 'evt-1', reason: 'requestId_required' },
    ]);
  });

  it('throws a typed auth-required error for gateway 401 responses', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => ({
        ok: false,
        status: 401,
        text: async () => 'unauthorized',
      })),
    );

    const client = createBackendClient(configProvider);

    await expect(client.sendEvents([sampleEvent])).rejects.toMatchObject({
      name: 'BackendAuthRequiredError',
      requestUrl: 'https://backend.example/api/browser/events:batch',
      signInUrl: 'https://backend.example',
      status: 401,
    } satisfies Partial<BackendAuthRequiredError>);
  });

  it('throws a typed auth-required error for Cloudflare Access HTML redirects', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => ({
        ok: true,
        redirected: true,
        url: 'https://zyingfei.cloudflareaccess.com/cdn-cgi/access/login/backend.example',
        headers: new Headers({ 'content-type': 'text/html; charset=UTF-8' }),
        text: async () => '<!DOCTYPE html><html><body>Cloudflare Access</body></html>',
        json: async () => {
          throw new SyntaxError("Unexpected token '<'");
        },
      })),
    );

    const client = createBackendClient(configProvider);

    await expect(client.sendEvents([sampleEvent])).rejects.toMatchObject({
      name: 'BackendAuthRequiredError',
      requestUrl: 'https://backend.example/api/browser/events:batch',
      signInUrl: 'https://backend.example',
      status: 401,
    } satisfies Partial<BackendAuthRequiredError>);
  });

  it('surfaces non-HTML invalid JSON responses with backend context', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => ({
        ok: true,
        redirected: false,
        url: 'https://backend.example/api/browser/events:batch',
        headers: new Headers({ 'content-type': 'application/json' }),
        json: async () => {
          throw new SyntaxError('Unexpected end of JSON input');
        },
      })),
    );

    const client = createBackendClient(configProvider);

    await expect(client.sendEvents([sampleEvent])).rejects.toThrow(
      /Backend https:\/\/backend\.example\/api\/browser\/events:batch returned invalid JSON: Unexpected end of JSON input/,
    );
  });

  it('keeps rejected-event logging quiet outside dev builds', async () => {
    vi.spyOn(environment, 'isDevBuild').mockReturnValue(false);
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => ({
        ok: true,
        json: async () => ({
          accepted: 0,
          rejected: [{ eventId: 'evt-1', reason: 'requestId_required' }],
        }),
      })),
    );
    const warnSpy = vi.spyOn(console, 'warn').mockImplementation(() => undefined);

    const client = createBackendClient(configProvider);

    await expect(client.sendEvents([sampleEvent])).resolves.toBeUndefined();
    expect(warnSpy).not.toHaveBeenCalled();
  });

  it('rejects legacy string rejected payloads as a type error', async () => {
    vi.spyOn(environment, 'isDevBuild').mockReturnValue(true);
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => ({
        ok: true,
        json: async () => ({
          accepted: 0,
          rejected: ['opaque-string'],
        }),
      })),
    );

    const client = createBackendClient(configProvider);

    await expect(client.sendEvents([sampleEvent])).rejects.toThrow(
      'Invalid events:batch response: rejected must be {eventId, reason}[]',
    );
  });

  it('surfaces the backend URL when fetch rejects with a network error', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => {
        throw new TypeError('Failed to fetch');
      }),
    );

    const client = createBackendClient(configProvider);

    await expect(client.sendEvents([sampleEvent])).rejects.toThrow(
      /Network error reaching backend at https:\/\/backend\.example\/api\/browser\/events:batch.*Failed to fetch/,
    );
  });

  it('surfaces the backend URL and status on HTTP errors', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => ({
        ok: false,
        status: 503,
        text: async () => 'gateway unavailable',
      })),
    );

    const client = createBackendClient(configProvider);

    await expect(client.sendEvents([sampleEvent])).rejects.toThrow(
      /Backend https:\/\/backend\.example\/api\/browser\/events:batch returned HTTP 503: gateway unavailable/,
    );
  });
});
