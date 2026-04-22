import { describe, expect, it } from 'vitest';
import { evaluatePagePolicy } from '../../../src/content/pageAccessPolicy';

describe('pageAccessPolicy', () => {
  it('blocks unsupported protocols', () => {
    const result = evaluatePagePolicy('chrome://settings', []);
    expect(result.allowed).toBe(false);
    expect(result.reason).toBe('unsupportedProtocol');
  });

  it('blocks user excluded domains', () => {
    const result = evaluatePagePolicy('https://example.com/dashboard', ['example.com']);
    expect(result.allowed).toBe(false);
    expect(result.reason).toBe('userExcludedDomain');
  });

  it('blocks login-like paths', () => {
    const blockedAuth = evaluatePagePolicy('https://app.com/login', []);
    expect(blockedAuth.allowed).toBe(false);
    expect(blockedAuth.reason).toBe('obviousAuthFlow');
  });

  it('blocks dashboard-like pages', () => {
    const blockedDashboard = evaluatePagePolicy('https://app.com/dashboard/overview', []);
    expect(blockedDashboard.allowed).toBe(false);
    expect(blockedDashboard.reason).toBe('privateDashboard');
  });

  it('allows normal docs pages', () => {
    const allowed = evaluatePagePolicy('https://docs.example.com/guide', []);
    expect(allowed.allowed).toBe(true);
  });
});
