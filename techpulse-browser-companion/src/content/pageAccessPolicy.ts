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

const hasPasswordInput = (pathname: string): boolean =>
  /(?:login|signin|signup|log-in|log_in|sign-in|auth|password|account|billing|checkout|checkout|invoice|payment)/i.test(
    pathname,
  );

const isDashboard = (hostname: string, pathname: string): boolean =>
  /(dashboard|admin|settings|billing|profile|account)/i.test(`${hostname}${pathname}`);

const isPayment = (_hostname: string, pathname: string): boolean =>
  /(billing|checkout|payment|invoice|wallet|subscription)/i.test(pathname);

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

  if (hasPasswordInput(url.pathname) || isPayment(url.hostname, url.pathname)) {
    return {
      allowed: false,
      reason: hasPasswordInput(url.pathname) ? 'obviousAuthFlow' : 'obviousPaymentFlow',
      details: `Path blocked by heuristics: ${url.pathname}`,
    };
  }

  if (isDashboard(url.hostname, url.pathname)) {
    return {
      allowed: false,
      reason: 'privateDashboard',
      details: `Dashboard/private page blocked by heuristic: ${url.pathname}`,
    };
  }

  return { allowed: true };
};
