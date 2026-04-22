export interface TextCaptureResult {
  text: string;
  truncated: boolean;
}

export const normalizeWhitespace = (value: string): string =>
  value
    .replace(/\u00a0/g, ' ')
    .replace(/\s+/g, ' ')
    .trim();

export const applyTextLimit = (value: string, maxChars: number): TextCaptureResult => {
  const text = normalizeWhitespace(value);
  if (text.length <= maxChars) {
    return { text, truncated: false };
  }
  return { text: text.slice(0, maxChars), truncated: true };
};

export const collectTextFromSelection = (maxChars: number): TextCaptureResult => {
  const selection = globalThis.getSelection?.()?.toString() ?? '';
  return applyTextLimit(selection, maxChars);
};
