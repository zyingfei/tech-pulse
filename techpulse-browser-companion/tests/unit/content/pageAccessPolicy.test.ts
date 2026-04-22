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

  it('blocks payment-like paths', () => {
    const blockedPayment = evaluatePagePolicy('https://app.com/checkout', []);
    expect(blockedPayment.allowed).toBe(false);
    expect(blockedPayment.reason).toBe('obviousPaymentFlow');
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

  it('allows docs-like account references that used to false-positive as private dashboards', () => {
    const allowed = evaluatePagePolicy('https://docs.example.com/reference/account', []);
    expect(allowed.allowed).toBe(true);
  });

  it('still blocks explicit auth flows on docs-like hosts', () => {
    const blocked = evaluatePagePolicy('https://docs.example.com/login', []);
    expect(blocked.allowed).toBe(false);
    expect(blocked.reason).toBe('obviousAuthFlow');
  });
});
