import { createStorageProvider } from '../shared/storage/extensionStorage';

interface IdentityState {
  visitorId: string;
  createdAt: number;
}

interface SessionState {
  sessionId: string;
  startedAt: number;
}

interface TabSession {
  tabSessionId: string;
  tabId: number;
  url: string;
  startedAt: number;
}

const VISITOR_KEY = 'techpulse_identity';
const TAB_SESSION_KEY = 'techpulse_tab_session';
const SESSION_KEY = 'techpulse_session';

export interface SessionIdentity {
  getSessionIdentity(): Promise<{ visitorId: string; sessionId: string }>;
  startTabSession(tabId: number, url: string): Promise<string>;
  getActiveTabSession(): Promise<TabSession | null>;
}

const createId = () => {
  if (typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID();
  }
  return `${Date.now()}-${Math.random().toString(16).slice(2)}`;
};

export const createSessionIdentityManager = (): SessionIdentity => {
  const localStorage = createStorageProvider(chrome.storage.local);
  const sessionStorage = createStorageProvider(chrome.storage.session);
  let visitorCache: IdentityState | null = null;

  const ensureVisitor = async (): Promise<IdentityState> => {
    if (visitorCache) {
      return visitorCache;
    }
    const value = await localStorage.get<Record<string, IdentityState | null>>({
      [VISITOR_KEY]: null,
    });
    const persisted = value?.[VISITOR_KEY];
    if (persisted?.visitorId) {
      visitorCache = persisted;
      return persisted;
    }
    const created = {
      visitorId: createId(),
      createdAt: Date.now(),
    };
    await localStorage.set({ [VISITOR_KEY]: created });
    visitorCache = created;
    return created;
  };

  const ensureSession = async (): Promise<SessionState> => {
    const value = await sessionStorage.get<Record<string, SessionState | null>>({
      [SESSION_KEY]: null,
    });
    const persisted = value?.[SESSION_KEY];
    if (persisted?.sessionId) {
      return persisted;
    }
    const created = {
      sessionId: createId(),
      startedAt: Date.now(),
    };
    await sessionStorage.set({ [SESSION_KEY]: created });
    return created;
  };

  return {
    async getSessionIdentity() {
      const visitor = await ensureVisitor();
      const session = await ensureSession();
      return {
        visitorId: visitor.visitorId,
        sessionId: session.sessionId,
      };
    },
    async startTabSession(tabId, url) {
      const tabSessionId = createId();
      await localStorage.set({
        [TAB_SESSION_KEY]: {
          tabSessionId,
          tabId,
          url,
          startedAt: Date.now(),
        } as TabSession,
      });
      return tabSessionId;
    },
    async getActiveTabSession() {
      const value = await localStorage.get<Record<string, TabSession | null>>({
        [TAB_SESSION_KEY]: null,
      });
      return value?.[TAB_SESSION_KEY] ?? null;
    },
  };
};
