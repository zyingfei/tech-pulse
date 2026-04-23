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

export const createBackendClient = (configProvider: () => Promise<BrowserConfig>): BackendClient => {
  const postJson = async <T>(url: string, body: unknown): Promise<T> => {
    const response = await fetch(url, {
      method: 'POST',
      headers: {
        accept: 'application/json',
        'content-type': 'application/json',
      },
      body: JSON.stringify(body),
    });
    if (!response.ok) {
      const bodyText = await response.text();
      throw new Error(`Request failed ${response.status} ${bodyText}`);
    }
    return (await response.json()) as T;
  };

  return {
    async annotatePage(snapshot, context) {
      const config = await configProvider();
      const payload: BackendAnnotationRequest = { snapshot, ...context };
      return await postJson<BrowserAnnotationResponse>(
        `${config.backendBaseUrl}/api/browser/annotate-page`,
        payload,
      );
    },
    async sendEvents(events) {
      if (!events.length) {
        return;
      }
      const config = await configProvider();
      const response = parseEventsBatchResponse(await postJson(`${config.backendBaseUrl}/api/browser/events:batch`, {
        events,
      }));
      if (isDevBuild() && response.rejected.length > 0) {
        console.warn('[events:batch] rejected', response.rejected);
      }
    },
  };
};
