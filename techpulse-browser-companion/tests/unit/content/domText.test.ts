import { describe, expect, it } from 'vitest';
import { applyTextLimit, collectTextFromSelection, normalizeWhitespace } from '../../../src/content/domText';

describe('domText helpers', () => {
  it('normalizes whitespace', () => {
    expect(normalizeWhitespace('  hello   world  \u00a0   again ')).toBe('hello world again');
  });

  it('caps text and marks truncation', () => {
    const value = applyTextLimit('abcdef', 3);
    expect(value).toEqual({ text: 'abc', truncated: true });
  });

  it('collectTextFromSelection reads current selection', () => {
    const originalSelection = globalThis.getSelection;
    globalThis.getSelection = () => ({
      toString: () => '  selected   text  ',
    }) as unknown as Selection;

    expect(collectTextFromSelection(8)).toEqual({
      text: 'selected',
      truncated: true,
    });

    globalThis.getSelection = originalSelection;
  });
});
