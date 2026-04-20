import { sendAnalyticsEventRaw } from './graphql';
import type { RecordAnalyticsEventMutationVariables } from '../generated/graphql';

const LS_KEY = 'tp_analytics_queue';
const BATCH_SIZE = 10;
const FLUSH_INTERVAL_MS = 5000;
const MAX_RETRIES = 3;
const BACKOFF_BASE_MS = 200;

class AnalyticsQueue {
  private pending: RecordAnalyticsEventMutationVariables[] = [];
  private flushing = false;

  constructor() {
    this.pending = this.loadFromStorage();
    setInterval(() => this.flush(), FLUSH_INTERVAL_MS);
    window.addEventListener('beforeunload', () => this.persistToStorage(this.pending));
  }

  enqueue(vars: RecordAnalyticsEventMutationVariables): void {
    this.pending.push(vars);
    if (this.pending.length >= BATCH_SIZE) this.flush();
  }

  async flush(): Promise<void> {
    if (this.flushing || this.pending.length === 0) return;
    this.flushing = true;
    const batch = this.pending.splice(0);
    const failed: RecordAnalyticsEventMutationVariables[] = [];

    for (const vars of batch) {
      const sent = await this.sendWithRetry(vars);
      if (!sent) failed.push(vars);
    }

    if (failed.length > 0) {
      this.pending.unshift(...failed);
      this.persistToStorage(failed);
    } else {
      this.clearStorage();
    }
    this.flushing = false;
  }

  private async sendWithRetry(vars: RecordAnalyticsEventMutationVariables): Promise<boolean> {
    for (let attempt = 0; attempt <= MAX_RETRIES; attempt++) {
      try {
        await sendAnalyticsEventRaw(vars);
        return true;
      } catch {
        if (attempt < MAX_RETRIES) {
          await new Promise(r => setTimeout(r, BACKOFF_BASE_MS * 2 ** attempt));
        }
      }
    }
    return false;
  }

  private loadFromStorage(): RecordAnalyticsEventMutationVariables[] {
    try {
      return JSON.parse(localStorage.getItem(LS_KEY) ?? '[]');
    } catch { return []; }
  }

  private persistToStorage(events: RecordAnalyticsEventMutationVariables[]): void {
    try { localStorage.setItem(LS_KEY, JSON.stringify(events)); } catch {}
  }

  private clearStorage(): void {
    try { localStorage.removeItem(LS_KEY); } catch {}
  }
}

export const analyticsQueue = new AnalyticsQueue();
