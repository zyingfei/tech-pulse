import { describe, expect, it } from 'vitest';
import {
  classifyPageShape,
  DEFAULT_PAGE_SHAPE_THRESHOLDS,
} from '../../../src/content/pageShape';
import type { ReadabilityProbeResult } from '../../../src/content/readabilityProbe';

const createSnapshot = (overrides: Partial<{
  visibleText: string;
  selectedText: string | null;
  links: Array<{ href: string; text: string | null }>;
}> = {}) => ({
  visibleText: overrides.visibleText ?? 'Technical article body '.repeat(100),
  selectedText: overrides.selectedText ?? null,
  links: overrides.links ?? [],
});

const createProbe = (overrides: Partial<ReadabilityProbeResult> = {}): ReadabilityProbeResult => ({
  isProbablyReaderable: true,
  articleLength: 1_500,
  articleTextLength: 1_600,
  parseSucceeded: true,
  ...overrides,
});

describe('classifyPageShape', () => {
  it('classifies readable long articles as article_like', () => {
    expect(classifyPageShape({
      snapshot: createSnapshot(),
      readabilityProbe: createProbe(),
    }).shape).toBe('article_like');
  });

  it('classifies readable shorter pages as list_like_coherent', () => {
    expect(classifyPageShape({
      snapshot: createSnapshot(),
      readabilityProbe: createProbe({ articleLength: 400 }),
    }).shape).toBe('list_like_coherent');
  });

  it('blocks non-readerable index pages with many links and low text density', () => {
    expect(classifyPageShape({
      snapshot: createSnapshot({
        visibleText: 'Short index page text',
        links: Array.from({ length: 40 }, (_, index) => ({
          href: `https://example.com/${index}`,
          text: `Link ${index}`,
        })),
      }),
      readabilityProbe: createProbe({
        isProbablyReaderable: false,
        parseSucceeded: false,
        articleLength: null,
        articleTextLength: null,
        errorKind: 'not_attempted',
      }),
    }, DEFAULT_PAGE_SHAPE_THRESHOLDS).shape).toBe('multi_topic_index');
  });

  it('soft-allows non-readerable pages with fewer links', () => {
    expect(classifyPageShape({
      snapshot: createSnapshot({
        links: Array.from({ length: 4 }, (_, index) => ({
          href: `https://example.com/${index}`,
          text: `Link ${index}`,
        })),
      }),
      readabilityProbe: createProbe({
        isProbablyReaderable: false,
        parseSucceeded: false,
        articleLength: null,
        articleTextLength: null,
        errorKind: 'not_attempted',
      }),
    }).shape).toBe('list_like_coherent');
  });

  it('soft-allows parse failures', () => {
    expect(classifyPageShape({
      snapshot: createSnapshot(),
      readabilityProbe: createProbe({
        articleLength: null,
        articleTextLength: null,
        parseSucceeded: false,
        errorKind: 'parse_threw',
      }),
    }).shape).toBe('list_like_coherent');
  });

  it('lets selected text override all other signals', () => {
    expect(classifyPageShape({
      snapshot: createSnapshot({
        visibleText: 'Short text',
        selectedText: 'Selected paragraph',
        links: Array.from({ length: 50 }, (_, index) => ({
          href: `https://example.com/${index}`,
          text: `Link ${index}`,
        })),
      }),
      readabilityProbe: createProbe({
        isProbablyReaderable: false,
        parseSucceeded: false,
        articleLength: null,
        articleTextLength: null,
        errorKind: 'not_attempted',
      }),
    }).shape).toBe('article_like');
  });
});
