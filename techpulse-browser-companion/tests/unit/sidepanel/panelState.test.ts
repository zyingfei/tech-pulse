import { describe, expect, it } from 'vitest';
import { CAUSAL_EVENT_TYPES } from '../../../src/shared/contracts/events';
import { mapEventRequestId } from '../../../src/sidepanel/state/panelState';

describe('panelState requestId mapping', () => {
  it('passes requestId through for causal event types', () => {
    expect(mapEventRequestId('entity_click', { requestId: 'req-123' })).toBe('req-123');
    expect(CAUSAL_EVENT_TYPES.has('entity_click')).toBe(true);
    expect(mapEventRequestId('weak_result_suppressed', { requestId: 'req-123' })).toBe('req-123');
  });

  it('defaults requestId to null for causal events without session requestId', () => {
    expect(mapEventRequestId('entity_click', { requestId: null })).toBeNull();
  });

  it('keeps non-causal event types detached from requestId', () => {
    expect(mapEventRequestId('page_analyzed', { requestId: 'req-123' })).toBeNull();
    expect(CAUSAL_EVENT_TYPES.has('page_analyzed')).toBe(false);
  });
});
