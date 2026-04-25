import type { BrowserAnnotationResponse, BackendAnnotationRequest, PageSnapshot } from '../shared/contracts/annotate';
import type {
  BrowserEventEnvelope,
  BrowserEventsBatchResponse,
  BrowserRejectedEvent,
} from '../shared/contracts/events';
import type { BrowserConfig } from '../shared/contracts/config';
import { isDevBuild } from '../shared/utils/environment';

export interface BackendClient {
  annotatePage(snapshot: PageSnapshot, context: Omit<BackendAnnotationRequest, 'snapshot'>): Promise<BrowserAnnotationResponse>;
  sendEvents(events: BrowserEventEnvelope[]): Promise<void>;
}

export class BackendAuthRequiredError extends Error {
  readonly status = 401;

  constructor(
    readonly requestUrl: string,
    readonly signInUrl: string,
  ) {
    super('Authentication required. Sign in to TechPulse Alpha and retry.');
    this.name = 'BackendAuthRequiredError';
  }
}

const isRejectedEvent = (value: unknown): value is BrowserRejectedEvent => {
  if (typeof value !== 'object' || value === null) {
    return false;
  }
  const candidate = value as { eventId?: unknown; reason?: unknown };
  return typeof candidate.eventId === 'string' && typeof candidate.reason === 'string';
};

const parseEventsBatchResponse = (value: unknown): BrowserEventsBatchResponse => {
  if (typeof value !== 'object' || value === null) {
    throw new Error('Invalid events:batch response: expected object');
  }

  const candidate = value as { accepted?: unknown; rejected?: unknown };
  if (typeof candidate.accepted !== 'number') {
    throw new Error('Invalid events:batch response: accepted must be a number');
  }
  if (!Array.isArray(candidate.rejected) || !candidate.rejected.every(isRejectedEvent)) {
    throw new Error('Invalid events:batch response: rejected must be {eventId, reason}[]');
  }

  return {
    accepted: candidate.accepted,
    rejected: candidate.rejected,
  };
};

const toSignInUrl = (backendBaseUrl: string): string => {
  try {
    return new URL('/', backendBaseUrl).origin;
  } catch {
    return backendBaseUrl;
  }
};

const isAccessRedirect = (response: Response): boolean => {
  const responseUrl = response.url || '';
  return response.redirected || responseUrl.includes('/cdn-cgi/access/');
};

const isHtmlResponse = (response: Response): boolean => {
  const contentType = response.headers?.get('content-type') ?? '';
  return contentType.toLowerCase().includes('text/html');
};

const parseJsonResponse = async <T>(
  response: Response,
  requestUrl: string,
  backendBaseUrl: string,
): Promise<T> => {
  if (isAccessRedirect(response) || isHtmlResponse(response)) {
    throw new BackendAuthRequiredError(requestUrl, toSignInUrl(backendBaseUrl));
  }

  try {
    return (await response.json()) as T;
  } catch (cause) {
    const detail = cause instanceof Error ? cause.message : String(cause);
    throw new Error(`Backend ${requestUrl} returned invalid JSON: ${detail}`);
  }
};

export const createBackendClient = (configProvider: () => Promise<BrowserConfig>): BackendClient => {
  const postJson = async <T>(url: string, body: unknown, backendBaseUrl: string): Promise<T> => {
    let response: Response;
    try {
      response = await fetch(url, {
        method: 'POST',
        credentials: 'include',
        headers: {
          accept: 'application/json',
          'content-type': 'application/json',
        },
        body: JSON.stringify(body),
      });
    } catch (cause) {
      const detail = cause instanceof Error ? cause.message : String(cause);
      throw new Error(
        `Network error reaching backend at ${url}: ${detail}. Check that the gateway is running, reachable from this machine, and that host_permissions includes its origin (rebuild with WXT_PUBLIC_TECHPULSE_BACKEND_BASE / WXT_PUBLIC_TECHPULSE_BACKEND_HOSTS set).`,
      );
    }
    if (response.status === 401) {
      throw new BackendAuthRequiredError(url, toSignInUrl(backendBaseUrl));
    }
    if (!response.ok) {
      const bodyText = await response.text().catch(() => '');
      throw new Error(
        `Backend ${url} returned HTTP ${response.status}${bodyText ? `: ${bodyText.slice(0, 500)}` : ''}`,
      );
    }
    return await parseJsonResponse<T>(response, url, backendBaseUrl);
  };

  return {
    async annotatePage(snapshot, context) {
      const config = await configProvider();
      const payload: BackendAnnotationRequest = { snapshot, ...context };
      return await postJson<BrowserAnnotationResponse>(
        `${config.backendBaseUrl}/api/browser/annotate-page`,
        payload,
        config.backendBaseUrl,
      );
    },
    async sendEvents(events) {
      if (!events.length) {
        return;
      }
      const config = await configProvider();
      const response = parseEventsBatchResponse(
        await postJson(`${config.backendBaseUrl}/api/browser/events:batch`, {
          events,
        }, config.backendBaseUrl),
      );
      if (isDevBuild() && response.rejected.length > 0) {
        console.warn('[events:batch] rejected', response.rejected);
      }
    },
  };
};
