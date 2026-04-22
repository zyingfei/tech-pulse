export type PageBlockReason =
  | 'unsupportedProtocol'
  | 'obviousAuthFlow'
  | 'obviousPaymentFlow'
  | 'privateDashboard'
  | 'userExcludedDomain'
  | 'passwordFieldPresent';

export interface AccessDecision {
  allowed: boolean;
  reason?: PageBlockReason;
  details?: string;
}

const AUTH_SEGMENTS = new Set([
  'login',
  'log-in',
  'log_in',
  'signin',
  'sign-in',
  'sign_in',
  'signup',
  'sign-up',
  'sign_up',
  'password',
  'forgot-password',
  'reset-password',
  'password-reset',
  'verify-email',
  'mfa',
  '2fa',
  'otp',
]);

const PAYMENT_SEGMENTS = new Set([
  'billing',
  'checkout',
  'payment',
  'payments',
  'invoice',
  'wallet',
  'subscription',
  'subscriptions',
]);

const PRIVATE_SEGMENTS = new Set([
  'dashboard',
  'admin',
  'settings',
  'profile',
  'account',
  'console',
  'workspace',
]);

const DOCS_HOST_LABELS = new Set([
  'docs',
  'doc',
  'developer',
  'developers',
  'api',
  'reference',
]);

const DOCS_PATH_SEGMENTS = new Set([
  'docs',
  'doc',
  'reference',
  'references',
  'guide',
  'guides',
  'tutorial',
  'tutorials',
  'learn',
  'manual',
]);

const normalizePathSegment = (segment: string): string => {
  try {
    return decodeURIComponent(segment).trim().toLowerCase();
  } catch {
    return segment.trim().toLowerCase();
  }
};

const toPathSegments = (pathname: string): string[] =>
  pathname
    .split('/')
    .map(normalizePathSegment)
    .filter(Boolean);

const toHostnameLabels = (hostname: string): string[] =>
  hostname
    .split('.')
    .map((label) => label.trim().toLowerCase())
    .filter(Boolean);

const matchesAny = (values: string[], expected: Set<string>): boolean =>
  values.some((value) => expected.has(value));

const isDocsLikePage = (hostname: string, pathSegments: string[]): boolean =>
  matchesAny(toHostnameLabels(hostname), DOCS_HOST_LABELS) || matchesAny(pathSegments, DOCS_PATH_SEGMENTS);

const hasAuthPath = (hostname: string, pathSegments: string[]): boolean =>
  matchesAny(pathSegments, AUTH_SEGMENTS) || matchesAny(toHostnameLabels(hostname), AUTH_SEGMENTS);

const hasPaymentPath = (hostname: string, pathSegments: string[]): boolean =>
  matchesAny(pathSegments, PAYMENT_SEGMENTS) || matchesAny(toHostnameLabels(hostname), PAYMENT_SEGMENTS);

const isPrivateWorkspacePage = (hostname: string, pathSegments: string[]): boolean =>
  matchesAny(pathSegments, PRIVATE_SEGMENTS) || matchesAny(toHostnameLabels(hostname), PRIVATE_SEGMENTS);

export const isExplicitlyBlockedDomain = (
  hostname: string,
  userExcludedDomains: string[] = [],
): AccessDecision => {
  const normalizedHostname = hostname.toLowerCase();
  for (const domain of userExcludedDomains) {
    const trimmed = domain.toLowerCase().trim();
    if (!trimmed) continue;
    if (normalizedHostname === trimmed || normalizedHostname.endsWith(`.${trimmed}`)) {
      return {
        allowed: false,
        reason: 'userExcludedDomain',
        details: `Blocked by local user preference: ${trimmed}`,
      };
    }
  }
  return { allowed: true };
};

export const evaluatePagePolicy = (urlString: string, userExcludedDomains: string[] = []): AccessDecision => {
  let url: URL;
  try {
    url = new URL(urlString);
  } catch {
    return { allowed: false, reason: 'unsupportedProtocol', details: 'Invalid URL' };
  }

  if (!/^https?:$/.test(url.protocol)) {
    return { allowed: false, reason: 'unsupportedProtocol', details: `Blocked protocol ${url.protocol}` };
  }

  const explicitDomainDecision = isExplicitlyBlockedDomain(url.hostname, userExcludedDomains);
  if (!explicitDomainDecision.allowed) {
    return explicitDomainDecision;
  }

  const pathSegments = toPathSegments(url.pathname);
  const docsLikePage = isDocsLikePage(url.hostname, pathSegments);

  if (hasAuthPath(url.hostname, pathSegments)) {
    return {
      allowed: false,
      reason: 'obviousAuthFlow',
      details: `Path blocked by heuristics: ${url.pathname}`,
    };
  }

  if (hasPaymentPath(url.hostname, pathSegments)) {
    return {
      allowed: false,
      reason: 'obviousPaymentFlow',
      details: `Path blocked by heuristics: ${url.pathname}`,
    };
  }

  if (!docsLikePage && isPrivateWorkspacePage(url.hostname, pathSegments)) {
    return {
      allowed: false,
      reason: 'privateDashboard',
      details: `Dashboard/private page blocked by heuristic: ${url.pathname}`,
    };
  }

  return { allowed: true };
};
