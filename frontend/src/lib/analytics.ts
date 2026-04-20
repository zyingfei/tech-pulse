import { ensureVisitorId, touchSessionId } from './cookies';
import { recordAnalyticsEvent } from './graphql';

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
  const timestamp = new Date().toISOString();

  console.info('[tp analytics]', { ...event, visitorId, sessionId, timestamp });

  // Fire-and-forget to backend — ignore errors
  recordAnalyticsEvent({
    input: {
      visitorId,
      sessionId,
      eventType: event.type,
      entityId: 'entityId' in event ? event.entityId : '',
      query: 'query' in event ? event.query : '',
      position: 'position' in event ? event.position : 0,
      occurredAt: timestamp,
    },
  });
}

