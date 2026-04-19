const VISITOR_COOKIE = 'tp_vid';
const SESSION_COOKIE = 'tp_sid';
const VISITOR_MAX_AGE_SECONDS = 60 * 60 * 24 * 365;
const SESSION_MAX_AGE_SECONDS = 60 * 30;

function readCookie(name: string): string | null {
  if (typeof document === 'undefined') {
    return null;
  }

  const match = document.cookie.match(
    new RegExp(`(?:^|;\\s*)${name.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}=([^;]*)`)
  );
  return match ? decodeURIComponent(match[1]) : null;
}

function writeCookie(name: string, value: string, maxAgeSeconds: number): void {
  document.cookie = `${name}=${encodeURIComponent(value)}; path=/; max-age=${maxAgeSeconds}; samesite=lax`;
}

function createId(): string {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID();
  }

  return `tp_${Date.now().toString(36)}_${Math.random().toString(36).slice(2, 10)}`;
}

export function ensureVisitorId(): string {
  const existing = readCookie(VISITOR_COOKIE);
  if (existing) {
    return existing;
  }

  const nextId = createId();
  writeCookie(VISITOR_COOKIE, nextId, VISITOR_MAX_AGE_SECONDS);
  return nextId;
}

export function touchSessionId(): string {
  const existing = readCookie(SESSION_COOKIE) ?? createId();
  writeCookie(SESSION_COOKIE, existing, SESSION_MAX_AGE_SECONDS);
  return existing;
}

