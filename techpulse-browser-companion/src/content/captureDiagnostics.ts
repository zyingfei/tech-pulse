import type { PageSnapshot } from '../shared/contracts/annotate';
import type { CaptureDiagnostics } from '../shared/contracts/debug';
import type { ReadabilityProbeResult } from './readabilityProbe';

const wordCount = (value: string): number =>
  value
    .trim()
    .split(/\s+/)
    .filter(Boolean).length;

const textPerLinkRatio = (visibleTextLength: number, linkCount: number): number => {
  if (linkCount <= 0) {
    return Number.POSITIVE_INFINITY;
  }
  return visibleTextLength / linkCount;
};

export const evaluateCaptureDiagnostics = (
  snapshot: Pick<PageSnapshot, 'title' | 'visibleText' | 'selectedText' | 'headings' | 'links'>,
  readabilityProbe: ReadabilityProbeResult,
): CaptureDiagnostics => {
  const visibleTextLength = snapshot.visibleText.trim().length;
  const selectedTextLength = snapshot.selectedText?.trim().length ?? 0;
  const headingCount = snapshot.headings.length;
  const linkCount = snapshot.links.length;
  const ratio = textPerLinkRatio(visibleTextLength, linkCount);
  const titleWordCount = wordCount(snapshot.title);
  const articleLength = readabilityProbe.articleLength;
  const articleTextLength = readabilityProbe.articleTextLength;

  const signals = {
    titleWordCount,
    visibleTextLength,
    selectedTextLength,
    headingCount,
    linkCount,
    textPerLinkRatio: Number.isFinite(ratio) ? Math.round(ratio * 100) / 100 : ratio,
    articleLength,
    articleTextLength,
    isProbablyReaderable: readabilityProbe.isProbablyReaderable,
    parseSucceeded: readabilityProbe.parseSucceeded,
  };

  if (selectedTextLength >= 80) {
    return {
      kind: 'selected_excerpt',
      reason: 'selected_text_override',
      confidence: 0.95,
      signals,
    };
  }

  if (
    readabilityProbe.isProbablyReaderable &&
    readabilityProbe.parseSucceeded &&
    (articleLength ?? 0) >= 1_000
  ) {
    return {
      kind: 'coherent_article',
      reason: 'readable_long_article',
      confidence: 0.92,
      signals,
    };
  }

  if (
    linkCount >= 18 &&
    ratio < 120 &&
    (!readabilityProbe.parseSucceeded || (articleLength ?? 0) < 500)
  ) {
    return {
      kind: 'broad_hub',
      reason: 'many_links_low_body_density',
      confidence: 0.84,
      signals,
    };
  }

  if (
    visibleTextLength < 600 &&
    headingCount < 3 &&
    selectedTextLength === 0 &&
    (!readabilityProbe.parseSucceeded || (articleLength ?? 0) < 250)
  ) {
    return {
      kind: 'thin_capture',
      reason: 'short_body_sparse_structure',
      confidence: 0.76,
      signals,
    };
  }

  if (
    headingCount >= 3 &&
    visibleTextLength >= 900 &&
    (readabilityProbe.parseSucceeded || titleWordCount >= 3)
  ) {
    return {
      kind: 'coherent_article',
      reason: 'structured_body_with_headings',
      confidence: 0.78,
      signals,
    };
  }

  return {
    kind: 'thin_capture',
    reason: 'fallback_low_confidence_capture',
    confidence: 0.55,
    signals,
  };
};
