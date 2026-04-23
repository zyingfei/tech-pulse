import { isProbablyReaderable, Readability } from '@mozilla/readability';

export interface ReadabilityProbeResult {
  isProbablyReaderable: boolean;
  articleLength: number | null;
  articleTextLength: number | null;
  parseSucceeded: boolean;
  errorKind?: 'parse_threw' | 'not_attempted';
}

export const DEFAULT_READABILITY_PROBE_RESULT: ReadabilityProbeResult = {
  isProbablyReaderable: false,
  articleLength: null,
  articleTextLength: null,
  parseSucceeded: false,
  errorKind: 'not_attempted',
};

export const readabilityProbe = (
  sourceDocument: Document = document,
): ReadabilityProbeResult => {
  const probablyReaderable = isProbablyReaderable(sourceDocument);

  try {
    const clone = sourceDocument.cloneNode(true);
    if (!(clone instanceof Document)) {
      return {
        ...DEFAULT_READABILITY_PROBE_RESULT,
        isProbablyReaderable: probablyReaderable,
      };
    }

    const article = new Readability(clone).parse();
    return {
      isProbablyReaderable: probablyReaderable,
      articleLength: article?.length ?? null,
      articleTextLength: article?.textContent?.length ?? null,
      parseSucceeded: article !== null,
      ...(article === null ? { errorKind: 'not_attempted' as const } : {}),
    };
  } catch {
    return {
      isProbablyReaderable: probablyReaderable,
      articleLength: null,
      articleTextLength: null,
      parseSucceeded: false,
      errorKind: 'parse_threw',
    };
  }
};
