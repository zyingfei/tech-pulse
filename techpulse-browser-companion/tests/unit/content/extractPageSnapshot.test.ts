import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { extractPageSnapshot } from '../../../src/content/extractPageSnapshot';

const setBody = (html: string) => {
  document.body.innerHTML = html;
};

describe('extractPageSnapshot — hasPasswordInputs', () => {
  beforeEach(() => {
    document.title = 'test';
  });

  afterEach(() => {
    document.body.innerHTML = '';
  });

  it('flags a visible type=password input', () => {
    setBody(`
      <form>
        <input type="email" name="email" />
        <input type="password" name="password" />
        <button type="submit">Sign in</button>
      </form>
    `);
    const result = extractPageSnapshot();
    expect(result?.hasPasswordInputs).toBe(true);
  });

  it('flags a visible autocomplete=current-password input even without type=password', () => {
    setBody(`<input autocomplete="current-password" />`);
    const result = extractPageSnapshot();
    expect(result?.hasPasswordInputs).toBe(true);
  });

  it('does NOT flag a type=password input hidden via display:none on the element', () => {
    setBody(`<input type="password" style="display:none" />`);
    const result = extractPageSnapshot();
    expect(result?.hasPasswordInputs).toBe(false);
  });

  it('does NOT flag a type=password input hidden via a display:none ancestor (github header pattern)', () => {
    setBody(`
      <div style="display:none">
        <form>
          <input type="password" name="password" />
        </form>
      </div>
    `);
    const result = extractPageSnapshot();
    expect(result?.hasPasswordInputs).toBe(false);
  });

  it('does NOT flag a type=email input (newsletter/contact form false-positive)', () => {
    setBody(`
      <form>
        <input type="email" name="email" placeholder="your@email.com" />
        <button>Subscribe</button>
      </form>
    `);
    const result = extractPageSnapshot();
    expect(result?.hasPasswordInputs).toBe(false);
  });

  it('does NOT flag an input whose name contains "auth" (e.g. author field)', () => {
    setBody(`
      <form>
        <input type="text" name="author" placeholder="Author name" />
        <textarea name="comment"></textarea>
      </form>
    `);
    const result = extractPageSnapshot();
    expect(result?.hasPasswordInputs).toBe(false);
  });

  it('does NOT flag a page with only a search box', () => {
    setBody(`
      <form role="search">
        <input type="search" name="q" placeholder="Search" />
      </form>
    `);
    const result = extractPageSnapshot();
    expect(result?.hasPasswordInputs).toBe(false);
  });
});
