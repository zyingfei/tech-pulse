import { ensureVisitorId, touchSessionId } from './cookies';

export type AnalyticsEvent =
  | {
      type: 'search';
      query: string;
      resultCount: number;
      source: 'live' | 'mock';
    }
  | {
      type: 'click';
      query: string;
      entityId: string;
      entityName: string;
      position: number;
      source: 'live' | 'mock';
    }
  | {
      type: 'view';
      entityId: string;
      entityName: string;
      query: string;
      source: 'live' | 'mock';
    };

export function trackAnalytics(event: AnalyticsEvent): void {
  const visitorId = ensureVisitorId();
  const sessionId = touchSessionId();

  console.info('[tp analytics]', {
    ...event,
    visitorId,
    sessionId,
    timestamp: new Date().toISOString(),
  });
}

