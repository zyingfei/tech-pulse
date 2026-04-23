import { describe, expect, it } from 'vitest';
import {
  DEFAULT_READABILITY_PROBE_RESULT,
  readabilityProbe,
} from '../../../src/content/readabilityProbe';

describe('readabilityProbe', () => {
  it('extracts structural readability metadata from article-like documents', () => {
    document.documentElement.innerHTML = `
      <html>
        <head>
          <title>Readable article</title>
        </head>
        <body>
          <main>
            <article>
              <h1>Readable article</h1>
              <p>${'A long paragraph about React and browser extensions. '.repeat(20)}</p>
              <p>${'Another long paragraph with technical content and examples. '.repeat(20)}</p>
            </article>
          </main>
        </body>
      </html>
    `;

    const before = document.documentElement.outerHTML;
    const result = readabilityProbe(document);

    expect(result.isProbablyReaderable).toBe(true);
    expect(result.parseSucceeded).toBe(true);
    expect(result.articleLength).not.toBeNull();
    expect(result.articleTextLength).not.toBeNull();
    expect(document.documentElement.outerHTML).toBe(before);
  });

  it('flags link-heavy pages as not probably readerable', () => {
    document.documentElement.innerHTML = `
      <html>
        <body>
          <main>
            ${Array.from({ length: 50 }, (_, index) => `<a href="https://example.com/${index}">Link ${index}</a>`).join('')}
          </main>
        </body>
      </html>
    `;

    const result = readabilityProbe(document);

    expect(result.isProbablyReaderable).toBe(false);
  });

  it('fails closed when Readability throws', () => {
    const originalCloneNode = document.cloneNode.bind(document);
    document.cloneNode = (() => {
      throw new Error('boom');
    }) as typeof document.cloneNode;

    expect(readabilityProbe(document)).toMatchObject({
      ...DEFAULT_READABILITY_PROBE_RESULT,
      errorKind: 'parse_threw',
    });

    document.cloneNode = originalCloneNode;
  });
});
