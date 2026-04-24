import type { BrowserConfig } from '../contracts/config';
import { DEFAULT_BROWSER_CONFIG } from '../contracts/config';

declare const __TECHPULSE_BUILD_TARGET__: string | undefined;
declare const __TECHPULSE_ALPHA_HOST_BASE__: string | undefined;

const DEFAULT_ALPHA_BACKEND_BASE_URL = 'https://alpha.techpulse.example';

const readDefinedString = (value: unknown): string | null =>
  typeof value === 'string' && value.trim().length > 0 ? value.trim() : null;

const readBuildConstant = (name: 'target' | 'alphaHostBase'): string | null => {
  if (name === 'target') {
    return typeof __TECHPULSE_BUILD_TARGET__ === 'string'
      ? readDefinedString(__TECHPULSE_BUILD_TARGET__)
      : null;
  }
  return typeof __TECHPULSE_ALPHA_HOST_BASE__ === 'string'
    ? readDefinedString(__TECHPULSE_ALPHA_HOST_BASE__)
    : null;
};

export const resolveAlphaBackendBaseUrl = (): string =>
  readDefinedString(import.meta.env.WXT_PUBLIC_TECHPULSE_ALPHA_HOST_BASE) ??
  readBuildConstant('alphaHostBase') ??
  DEFAULT_ALPHA_BACKEND_BASE_URL;

export const resolveBuildTarget = (): string =>
  readDefinedString(import.meta.env.WXT_PUBLIC_TECHPULSE_BUILD_TARGET) ??
  readBuildConstant('target') ??
  '';

export const resolveBackendBaseUrl = (): string => {
  const explicitBase = readDefinedString(import.meta.env.WXT_PUBLIC_TECHPULSE_BACKEND_BASE);
  if (explicitBase) {
    return explicitBase;
  }
  if (resolveBuildTarget() === 'alpha') {
    return resolveAlphaBackendBaseUrl();
  }
  return DEFAULT_BROWSER_CONFIG.backendBaseUrl;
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
