import { describe, expect, it } from 'vitest';
import {
  classifyPageShape,
  DEFAULT_PAGE_SHAPE_THRESHOLDS,
} from '../../../src/content/pageShape';
import type { ReadabilityProbeResult } from '../../../src/content/readabilityProbe';

const createSnapshot = (overrides: Partial<{
  title: string;
  visibleText: string;
  selectedText: string | null;
  headings: Array<{ level: number; text: string }>;
  links: Array<{ href: string; text: string | null }>;
}> = {}) => ({
  title: overrides.title ?? 'Technical article',
  visibleText: overrides.visibleText ?? 'Technical article body '.repeat(100),
  selectedText: overrides.selectedText ?? null,
  headings: overrides.headings ?? [
    { level: 1, text: 'Heading 1' },
    { level: 2, text: 'Heading 2' },
    { level: 2, text: 'Heading 3' },
  ],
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

  it('blocks feed-like pages with a generic title even when readability parsing succeeds', () => {
    const result = classifyPageShape({
      snapshot: createSnapshot({
        title: 'Hacker News',
        headings: [],
        visibleText: 'Feed item title '.repeat(240),
        links: Array.from({ length: 34 }, (_, index) => ({
          href: `https://example.com/${index}`,
          text: `Story ${index}`,
        })),
      }),
      readabilityProbe: createProbe({
        isProbablyReaderable: false,
        parseSucceeded: true,
        articleLength: 3_583,
        articleTextLength: 3_583,
      }),
    });

    expect(result.shape).toBe('multi_topic_index');
    expect(result.reason).toBe('not_readable_feed_like_many_links');
  });

  it('blocks dense feed pages even when the title is not especially short', () => {
    const result = classifyPageShape({
      snapshot: createSnapshot({
        title: 'New Links | Hacker News',
        headings: [],
        visibleText: 'Feed item title '.repeat(255),
        links: Array.from({ length: 60 }, (_, index) => ({
          href: `https://example.com/${index}`,
          text: `Story ${index}`,
        })),
      }),
      readabilityProbe: createProbe({
        isProbablyReaderable: false,
        parseSucceeded: true,
        articleLength: 3_793,
        articleTextLength: 3_793,
      }),
    });

    expect(result.shape).toBe('multi_topic_index');
    expect(result.reason).toBe('not_readable_dense_feed');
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

  it('lets selected text override on otherwise coherent pages', () => {
    expect(classifyPageShape({
      snapshot: createSnapshot({
        visibleText: 'Short text',
        selectedText: 'Selected paragraph',
        links: Array.from({ length: 8 }, (_, index) => ({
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

  it('does not let selected text override a dense feed page', () => {
    const result = classifyPageShape({
      snapshot: createSnapshot({
        title: 'New Links | Hacker News',
        visibleText: 'Feed item title '.repeat(255),
        selectedText:
          'Ask HN: Is the ongoing AI research driving LLM models to be better? Microsoft issues emergency update for macOS and Linux ASP.NET threat Stop Hardcoding Your Timeouts.',
        headings: [],
        links: Array.from({ length: 60 }, (_, index) => ({
          href: `https://example.com/${index}`,
          text: `Story ${index}`,
        })),
      }),
      readabilityProbe: createProbe({
        isProbablyReaderable: false,
        parseSucceeded: true,
        articleLength: 3_793,
        articleTextLength: 3_793,
      }),
    });

    expect(result.shape).toBe('multi_topic_index');
    expect(result.reason).toBe('not_readable_dense_feed');
  });
});
