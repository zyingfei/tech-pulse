import { describe, expect, it } from 'vitest';
import { evaluateCaptureDiagnostics } from '../../../src/content/captureDiagnostics';

const createSnapshot = (overrides: Partial<Parameters<typeof evaluateCaptureDiagnostics>[0]> = {}) => ({
  title: 'Technical article',
  visibleText: 'A'.repeat(1_600),
  selectedText: null,
  headings: [
    { level: 1, text: 'Heading 1' },
    { level: 2, text: 'Heading 2' },
    { level: 2, text: 'Heading 3' },
  ],
  links: Array.from({ length: 4 }, (_, index) => ({
    href: `https://example.com/${index}`,
    text: `Link ${index}`,
  })),
  ...overrides,
});

const createReadability = (overrides: Partial<Parameters<typeof evaluateCaptureDiagnostics>[1]> = {}) => ({
  isProbablyReaderable: true,
  articleLength: 1_400,
  articleTextLength: 1_350,
  parseSucceeded: true,
  ...overrides,
});

describe('evaluateCaptureDiagnostics', () => {
  it('classifies a coherent article', () => {
    const result = evaluateCaptureDiagnostics(createSnapshot(), createReadability());
    expect(result.kind).toBe('coherent_article');
    expect(result.reason).toBe('readable_long_article');
  });

  it('classifies a broad docs hub', () => {
    const result = evaluateCaptureDiagnostics(
      createSnapshot({
        title: 'GitHub Docs',
        visibleText: 'Docs landing page '.repeat(80),
        headings: Array.from({ length: 6 }, (_, index) => ({
          level: 2,
          text: `Section ${index}`,
        })),
        links: Array.from({ length: 40 }, (_, index) => ({
          href: `https://docs.example.com/${index}`,
          text: `Doc ${index}`,
        })),
      }),
      createReadability({
        isProbablyReaderable: false,
        parseSucceeded: false,
        articleLength: 150,
        articleTextLength: 150,
      }),
    );

    expect(result.kind).toBe('broad_hub');
  });

  it('classifies thin capture pages', () => {
    const result = evaluateCaptureDiagnostics(
      createSnapshot({
        visibleText: 'Short text only',
        headings: [],
        links: [],
      }),
      createReadability({
        isProbablyReaderable: false,
        parseSucceeded: false,
        articleLength: null,
        articleTextLength: null,
      }),
    );

    expect(result.kind).toBe('thin_capture');
  });

  it('uses selected text as a strong excerpt signal', () => {
    const result = evaluateCaptureDiagnostics(
      createSnapshot({
        selectedText: 'Selected paragraph '.repeat(10),
        visibleText: 'Short body',
      }),
      createReadability({
        isProbablyReaderable: false,
        parseSucceeded: false,
        articleLength: null,
        articleTextLength: null,
      }),
    );

    expect(result.kind).toBe('selected_excerpt');
  });
});
