import type { PageHeading, PageLink, PageSnapshot, SnapshotExtractionMeta } from '../shared/contracts/annotate';

export interface ExtractionCaps {
  visibleTextMaxChars: number;
  selectedTextMaxChars: number;
  headingsMaxCount: number;
  linksMaxCount: number;
}

export interface ExtractPageSnapshotResult extends PageSnapshot {
  hasPasswordInputs: boolean;
}

export const DEFAULT_EXTRACTION_CAPS: ExtractionCaps = {
  visibleTextMaxChars: 40_000,
  selectedTextMaxChars: 5_000,
  headingsMaxCount: 50,
  linksMaxCount: 100,
};

export const extractPageSnapshot = (
  caps: Partial<ExtractionCaps> = {},
): ExtractPageSnapshotResult | null => {
  const defaultCaps: ExtractionCaps = {
    visibleTextMaxChars: 40_000,
    selectedTextMaxChars: 5_000,
    headingsMaxCount: 50,
    linksMaxCount: 100,
  };
  const normalizeWhitespace = (value: string): string =>
    value
      .replace(/\u00a0/g, ' ')
      .replace(/\s+/g, ' ')
      .trim();
  const applyTextLimit = (
    value: string,
    maxChars: number,
  ): { text: string; truncated: boolean } => {
    const text = normalizeWhitespace(value);
    if (text.length <= maxChars) {
      return { text, truncated: false };
    }
    return { text: text.slice(0, maxChars), truncated: true };
  };
  const collectTextFromSelection = (maxChars: number): { text: string; truncated: boolean } => {
    const selection = globalThis.getSelection?.()?.toString() ?? '';
    return applyTextLimit(selection, maxChars);
  };
  const redactSecrets = (text: string): string => {
    let redacted = text;
    redacted = redacted.replace(
      /[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}/g,
      '[redacted-email]',
    );
    redacted = redacted.replace(
      /(?:password|api[_-]?key|auth[_-]?token|secret|bearer)\s*[:=]\s*[^\s"]+/gi,
      '[redacted-secret]',
    );
    redacted = redacted.replace(/\b(?:\d[ -]*?){13,16}\b/g, '[redacted-number]');
    return redacted;
  };
  const isHidden = (element: Element): boolean => {
    const style = getComputedStyle(element);
    return (
      style.display === 'none' ||
      style.visibility === 'hidden' ||
      style.opacity === '0' ||
      element.getAttribute('aria-hidden') === 'true'
    );
  };
  const isLaidOutVisible = (element: Element): boolean => {
    const el = element as HTMLElement & {
      checkVisibility?: (options?: Record<string, boolean>) => boolean;
    };
    if (typeof el.checkVisibility === 'function') {
      return el.checkVisibility({
        checkOpacity: true,
        checkVisibilityCSS: true,
        contentVisibilityAuto: true,
      });
    }
    let current: Element | null = element;
    while (current) {
      const style = getComputedStyle(current);
      if (style.display === 'none') return false;
      if (style.visibility === 'hidden' || style.visibility === 'collapse') return false;
      if (current.getAttribute('aria-hidden') === 'true') return false;
      current = current.parentElement;
    }
    return true;
  };
  const getCanonical = (doc: Document): string => {
    const canonical = doc.querySelector('link[rel="canonical"]') as HTMLLinkElement | null;
    if (canonical?.getAttribute('href')) {
      return canonical.href;
    }
    return doc.location.href;
  };
  const hashText = (value: string): string => {
    let hash = 2166136261;
    for (let i = 0; i < value.length; i += 1) {
      hash ^= value.charCodeAt(i);
      hash = (hash * 16_777_619) >>> 0;
    }
    return `${hash.toString(16).padStart(8, '0')}`;
  };

  const options: ExtractionCaps = { ...defaultCaps, ...caps };
  if (typeof document === 'undefined' || !document.body) {
    return null;
  }

  const bodyText = normalizeWhitespace(document.body.innerText || '');
  const sanitizedBodyText = redactSecrets(bodyText);
  const visibleTextCapture = applyTextLimit(sanitizedBodyText, options.visibleTextMaxChars);
  const selectedTextCapture = collectTextFromSelection(options.selectedTextMaxChars);

  const headingNodes = [...document.querySelectorAll('h1, h2, h3, h4, h5, h6')];
  const headings: PageHeading[] = [];
  for (const heading of headingNodes) {
    if (headings.length >= options.headingsMaxCount) break;
    if (!heading.textContent || isHidden(heading)) continue;
    const level = Number((heading.tagName[1] ?? '1'));
    headings.push({
      level,
      text: normalizeWhitespace(heading.textContent),
    });
  }

  const linkNodes = [...document.querySelectorAll('a[href]')];
  const links: PageLink[] = [];
  const seenLinks = new Set<string>();
  for (const link of linkNodes) {
    if (links.length >= options.linksMaxCount) break;
    const href = link.getAttribute('href') ?? '';
    if (!href.startsWith('http://') && !href.startsWith('https://')) {
      continue;
    }
    if (seenLinks.has(href)) {
      continue;
    }
    links.push({
      href,
      text: link.textContent ? normalizeWhitespace(link.textContent) : null,
    });
    seenLinks.add(href);
  }

  const passwordInputs = [...document.querySelectorAll('input')].filter((input) => {
    const type = (input.getAttribute('type') ?? '').toLowerCase();
    const autocomplete = (input.getAttribute('autocomplete') ?? '').toLowerCase();
    return (
      type === 'password' ||
      autocomplete === 'current-password' ||
      autocomplete === 'new-password'
    );
  });
  const hasPasswordInputs = passwordInputs.some((input) => isLaidOutVisible(input));

  const extractionMeta: SnapshotExtractionMeta = {
    visibleTextLength: visibleTextCapture.text.length,
    selectedTextLength: selectedTextCapture.text.length,
    headingsCollected: headings.length,
    linksCollected: links.length,
    visibleTextTruncated: visibleTextCapture.truncated,
    selectedTextTruncated: selectedTextCapture.truncated,
    headingsTruncated: headings.length >= options.headingsMaxCount,
    linksTruncated: links.length >= options.linksMaxCount,
  };

  const canonicalUrl = getCanonical(document);
  const pageText = visibleTextCapture.text;
  const contentHash = hashText(`${document.title}|${canonicalUrl}|${pageText}`);

  return {
    url: window.location.href,
    canonicalUrl,
    domain: window.location.hostname,
    title: document.title,
    visibleText: pageText,
    selectedText: selectedTextCapture.text || null,
    headings,
    links,
    hasPasswordInputs,
    contentHash,
    extractionMeta,
  };
};
