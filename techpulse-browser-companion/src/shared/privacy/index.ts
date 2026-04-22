export const DEFAULT_REDACTION_PATTERNS = Object.freeze({
  email: /[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}/g,
  apiToken: /(?:password|api[_-]?key|auth[_-]?token|secret|bearer)\s*[:=]\s*[^\s"]+/gi,
  digits: /\b(?:\d[ -]*?){13,16}\b/g,
});

export const isLikelyPrivatePageDomain = (hostname: string): boolean =>
  /(^|\.)localhost$|(^|\.)internal$|(^|\.)corp\./i.test(hostname);
