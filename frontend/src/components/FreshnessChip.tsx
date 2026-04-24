import { useEffect, useState } from 'react';
import { GraphQLClient } from 'graphql-request';
import { DataFreshnessDocument, type DataFreshnessQuery } from '../generated/graphql';

// Mirrors frontend/src/lib/graphql.ts endpoint() so we reuse the same
// VITE_GRAPHQL_ENDPOINT contract. Inlined here to keep this auxiliary chip
// from pulling in the rest of lib/graphql.ts types.
function endpoint(): string {
  const envEndpoint = import.meta.env.VITE_GRAPHQL_ENDPOINT?.trim();
  if (envEndpoint && (envEndpoint.startsWith('http://') || envEndpoint.startsWith('https://'))) {
    return envEndpoint;
  }
  const path = envEndpoint || '/graphql';
  if (typeof window !== 'undefined') {
    return new URL(path, window.location.origin).href;
  }
  return `http://localhost:8080${path.startsWith('/') ? '' : '/'}${path}`;
}

function credentialsFor(target: string): RequestCredentials {
  if (typeof window === 'undefined') {
    return 'include';
  }

  const url = new URL(target, window.location.origin);
  const isLocalDevHost = ['localhost', '127.0.0.1', '[::1]'].includes(url.hostname);
  if (url.origin !== window.location.origin && isLocalDevHost) {
    return 'same-origin';
  }

  return 'include';
}

const EPOCH_PREFIX = '1970-01-01';

function formatIsoDate(iso: string): string {
  // Keep the YYYY-MM-DD tail; the pipeline doesn't run intra-day and the chip
  // is about the *day* the data reaches, not the wall-clock second.
  try {
    const d = new Date(iso);
    if (Number.isNaN(d.getTime())) return iso;
    return d.toISOString().slice(0, 10);
  } catch {
    return iso;
  }
}

function formatRelative(iso: string): string {
  try {
    const d = new Date(iso);
    if (Number.isNaN(d.getTime())) return iso;
    const deltaMs = Date.now() - d.getTime();
    if (deltaMs < 0) return 'just now';
    const minutes = Math.floor(deltaMs / 60_000);
    if (minutes < 1) return 'just now';
    if (minutes < 60) return `${minutes}m ago`;
    const hours = Math.floor(minutes / 60);
    if (hours < 48) return `${hours}h ago`;
    const days = Math.floor(hours / 24);
    if (days < 30) return `${days}d ago`;
    const months = Math.floor(days / 30);
    if (months < 12) return `${months}mo ago`;
    const years = Math.floor(days / 365);
    return `${years}y ago`;
  } catch {
    return iso;
  }
}

const chipStyle: React.CSSProperties = {
  display: 'inline-flex',
  alignItems: 'center',
  gap: '6px',
  padding: '4px 10px',
  borderRadius: '999px',
  background: 'var(--surface-muted, rgba(255, 255, 255, 0.06))',
  border: '1px solid var(--border-subtle, rgba(255, 255, 255, 0.08))',
  color: 'var(--text-muted, #94a3b8)',
  fontSize: '0.78rem',
  lineHeight: 1.2,
  whiteSpace: 'nowrap',
};

export function FreshnessChip() {
  const [data, setData] = useState<DataFreshnessQuery['dataFreshness'] | null>(null);
  const [failed, setFailed] = useState(false);

  useEffect(() => {
    let cancelled = false;
    const url = endpoint();
    const client = new GraphQLClient(url, {
      credentials: credentialsFor(url),
    });
    client
      .request(DataFreshnessDocument)
      .then((resp) => {
        if (!cancelled) setData(resp.dataFreshness);
      })
      .catch((err) => {
        // Auxiliary surface — never block the UI. Log and render nothing.
        console.warn('[tp frontend] dataFreshness query failed', err);
        if (!cancelled) setFailed(true);
      });
    return () => {
      cancelled = true;
    };
  }, []);

  if (failed) return null;
  if (!data) return null; // loading: render nothing (less jarring than a flash)

  const { lastPipelineRun, trendDataThrough } = data;
  const epochish =
    lastPipelineRun?.startsWith(EPOCH_PREFIX) && trendDataThrough?.startsWith(EPOCH_PREFIX);

  if (epochish) {
    return <span style={chipStyle}>Data · pending first pipeline run</span>;
  }

  const through = formatIsoDate(trendDataThrough);
  const ranRel = formatRelative(lastPipelineRun);
  return (
    <span style={chipStyle} title={`pipeline: ${lastPipelineRun} · trend tail: ${trendDataThrough}`}>
      Data · through {through} · pipeline ran {ranRel}
    </span>
  );
}
