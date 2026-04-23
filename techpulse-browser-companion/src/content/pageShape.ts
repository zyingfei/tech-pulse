import {
  DEFAULT_PAGE_SHAPE_THRESHOLDS,
  type PageShapeThresholds,
} from '../shared/contracts/config';
import type { PageSnapshot } from '../shared/contracts/annotate';
import type { ReadabilityProbeResult } from './readabilityProbe';

export { DEFAULT_PAGE_SHAPE_THRESHOLDS } from '../shared/contracts/config';

export type PageShape = 'article_like' | 'list_like_coherent' | 'multi_topic_index';

export interface PageShapeSignals {
  isProbablyReaderable: boolean;
  articleLength: number | null;
  linkCount: number;
  headingCount: number;
  titleWordCount: number;
  textPerLinkRatio: number;
  hasSelection: boolean;
  parseSucceeded: boolean;
}

export interface PageShapeResult {
  shape: PageShape;
  signals: PageShapeSignals;
  reason: string;
}

const getTextPerLinkRatio = (visibleText: string, linkCount: number): number => {
  if (linkCount <= 0) {
    return Number.POSITIVE_INFINITY;
  }
  return visibleText.trim().length / linkCount;
};

const getTitleWordCount = (title: string): number =>
  title
    .trim()
    .split(/\s+/)
    .filter(Boolean).length;

export const classifyPageShape = (
  input: {
    snapshot: Pick<PageSnapshot, 'title' | 'visibleText' | 'selectedText' | 'headings' | 'links'>;
    readabilityProbe: ReadabilityProbeResult;
  },
  thresholds: PageShapeThresholds = DEFAULT_PAGE_SHAPE_THRESHOLDS,
): PageShapeResult => {
  const linkCount = input.snapshot.links.length;
  const signals: PageShapeSignals = {
    isProbablyReaderable: input.readabilityProbe.isProbablyReaderable,
    articleLength: input.readabilityProbe.articleLength,
    linkCount,
    headingCount: input.snapshot.headings.length,
    titleWordCount: getTitleWordCount(input.snapshot.title),
    textPerLinkRatio: getTextPerLinkRatio(input.snapshot.visibleText, linkCount),
    hasSelection: Boolean(input.snapshot.selectedText?.trim()),
    parseSucceeded: input.readabilityProbe.parseSucceeded,
  };

  if (signals.hasSelection) {
    return { shape: 'article_like', signals, reason: 'selected_text_override' };
  }

  if (
    signals.isProbablyReaderable &&
    signals.parseSucceeded &&
    (signals.articleLength ?? 0) >= thresholds.articleLengthMin
  ) {
    return { shape: 'article_like', signals, reason: 'readable_long_article' };
  }

  if (
    signals.isProbablyReaderable &&
    signals.parseSucceeded &&
    (signals.articleLength ?? 0) >= thresholds.articleLengthCoherent
  ) {
    return { shape: 'list_like_coherent', signals, reason: 'readable_short_article' };
  }

  if (
    !signals.isProbablyReaderable &&
    signals.linkCount >= thresholds.minLinksForIndex &&
    signals.textPerLinkRatio < thresholds.maxTextPerLinkRatio
  ) {
    return { shape: 'multi_topic_index', signals, reason: 'not_readable_many_links' };
  }

  if (
    !signals.isProbablyReaderable &&
    signals.linkCount >= thresholds.minLinksForIndex &&
    signals.headingCount <= 1 &&
    signals.titleWordCount <= 2 &&
    signals.textPerLinkRatio < thresholds.maxTextPerLinkRatio * 2
  ) {
    return {
      shape: 'multi_topic_index',
      signals,
      reason: 'not_readable_feed_like_many_links',
    };
  }

  if (!signals.parseSucceeded || !signals.isProbablyReaderable) {
    return { shape: 'list_like_coherent', signals, reason: 'inconclusive_soft_allow' };
  }

  return { shape: 'article_like', signals, reason: 'default_article_like' };
};
