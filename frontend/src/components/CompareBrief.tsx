import { useEffect, useRef, useState } from 'react';

type Brief = { brief: string; cached: boolean };

export function CompareBrief({ ids }: { ids: string[] }) {
  const [result, setResult] = useState<Brief | null>(null);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState('');
  const active = useRef<AbortController | null>(null);

  useEffect(() => () => active.current?.abort(), []);

  async function explain() {
    const controller = new AbortController();
    active.current = controller;
    setPending(true);
    setError('');
    try {
      const response = await fetch('/api/compare-brief', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ ids }),
        signal: controller.signal,
      });
      if (response.status === 422) {
        setError('Each technology needs at least one score. Try a different selection.');
        return;
      }
      if (!response.ok) throw new Error();
      const data = await response.json();
      if (typeof data?.brief !== 'string' || !data.brief.trim()) throw new Error();
      setResult(data);
    } catch {
      if (!controller.signal.aborted) setError('The brief is unavailable. You can still compare the scores above.');
    } finally {
      setPending(false);
    }
  }

  return (
    <section className="compare-brief" aria-label="AI comparison brief">
      <p className="eyebrow">AI brief{result?.cached && ' · Saved for these scores'}</p>
      <div role="status">
        {result ? <p>{result.brief}</p> : (
          <p>{error || 'Explain the tradeoffs using these scores. Technology names and scores may be sent to OpenAI.'}</p>
        )}
      </div>
      {!result && (
        <button className="search-button" type="button" disabled={pending} onClick={explain}>
          {pending ? 'Preparing brief…' : error ? 'Try again' : 'Explain scores'}
        </button>
      )}
    </section>
  );
}
