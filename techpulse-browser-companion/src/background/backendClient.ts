import type { BrowserAnnotationResponse, BackendAnnotationRequest, PageSnapshot } from '../shared/contracts/annotate';
import type { BrowserEventEnvelope } from '../shared/contracts/events';
import type { BrowserConfig } from '../shared/contracts/config';

export interface BackendClient {
  annotatePage(snapshot: PageSnapshot, context: Omit<BackendAnnotationRequest, 'snapshot'>): Promise<BrowserAnnotationResponse>;
  sendEvents(events: BrowserEventEnvelope[]): Promise<void>;
}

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
      await postJson(`${config.backendBaseUrl}/api/browser/events:batch`, {
        events,
      });
    },
  };
};
