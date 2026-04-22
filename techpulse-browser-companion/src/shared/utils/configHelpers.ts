import type { BrowserConfig } from '../contracts/config';
import { DEFAULT_BROWSER_CONFIG } from '../contracts/config';

export const resolveBackendBaseUrl = (): string => {
  return (
    (import.meta.env.WXT_PUBLIC_TECHPULSE_BACKEND_BASE as string | undefined) ??
    DEFAULT_BROWSER_CONFIG.backendBaseUrl
  );
};

export const toApiConfig = (): BrowserConfig => {
  const backendBaseUrl = resolveBackendBaseUrl();
  const userExcludedDomains =
    (import.meta.env.WXT_PUBLIC_TECHPULSE_USER_EXCLUDED_DOMAINS as string | undefined)
      ?.split(',')
      .map((value) => value.trim())
      .filter(Boolean) ?? [];

  const backendHostPatterns = [backendBaseUrl];
  return {
    ...DEFAULT_BROWSER_CONFIG,
    backendBaseUrl,
    backendHostPatterns,
    userExcludedDomains,
  };
};
