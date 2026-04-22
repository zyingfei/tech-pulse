export const redactSecrets = (text: string): string => {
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
