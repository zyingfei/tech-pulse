import { useEffect, useMemo, useState, type FormEvent } from 'react';
import type { SearchTechnologiesQuery } from './generated/graphql';
import { DiscoverCard } from './components/DiscoverCard';
import { ResultList } from './components/ResultList';
import { TechnologyCard } from './components/TechnologyCard';
import { trackAnalytics } from './lib/analytics';
import { ensureVisitorId, touchSessionId } from './lib/cookies';
import { discoverTechnologies, searchTechnologies, type DiscoverResult, type SearchExecution } from './lib/graphql';

type SearchResult = NonNullable<SearchTechnologiesQuery['searchTechnologies']>;
type SearchHit = SearchResult['items'][number];

const DEFAULT_QUERY = 'kubernetes';
const DEFAULT_LIMIT = 8;

function formatScore(value: number | null | undefined): string {
  return value == null ? '—' : value.toFixed(2);
}

function schemaLabel(version: SearchResult['schemaVersion']): string {
  if (!version) {
    return 'schema version unavailable';
  }

  return `${version.version} · ${version.activeFeatureSet} · ${version.activeTaxonomyVersion}`;
}

function relatedStubs(hit: SearchHit | null): string[] {
  if (!hit) {
    return ['Open a result to see the stubs that will become real later.'];
  }

  const category = hit.technology.category ?? 'unclassified';
  const maturity = hit.technology.maturity ?? 'unknown maturity';
  const relatedCount = hit.technology.graphSummary?.relatedCount ?? 0;

  return [
    `${hit.technology.name} currently sits in the ${category} bucket.`,
    `The catalog reports ${relatedCount} graph neighbors for this entity.`,
    `Maturity is tracked as ${maturity}; recommendation logic stays out of this shell.`,
  ];
}

export function App() {
  const [draftQuery, setDraftQuery] = useState(DEFAULT_QUERY);
  const [activeQuery, setActiveQuery] = useState(DEFAULT_QUERY);
  const [result, setResult] = useState<SearchResult | null>(null);
  const [selectedTechnologyId, setSelectedTechnologyId] = useState<string | null>(null);
  const [status, setStatus] = useState<'idle' | 'loading' | 'ready' | 'error'>('idle');
  const [source, setSource] = useState<SearchExecution['source'] | null>(null);
  const [errorMessage, setErrorMessage] = useState<string | null>(null);
  const [mode, setMode] = useState<'search' | 'discover'>('search');
  const [discoverResult, setDiscoverResult] = useState<DiscoverResult | null>(null);
  const [showDebug, setShowDebug] = useState(false);

  const items = result?.items ?? [];
  const selectedHit = useMemo(
    () => items.find((hit) => hit.technology.id === selectedTechnologyId) ?? items[0] ?? null,
    [items, selectedTechnologyId]
  );

  useEffect(() => {
    ensureVisitorId();
    touchSessionId();
    void runSearch(DEFAULT_QUERY);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  useEffect(() => {
    if (!selectedHit || !source) {
      return;
    }

    trackAnalytics({
      type: 'view',
      entityId: selectedHit.technology.id,
      entityName: selectedHit.technology.name,
      query: activeQuery,
      source,
    });
  }, [activeQuery, selectedHit, source]);

  useEffect(() => {
    if (mode !== 'discover' || !activeQuery.trim()) {
      return;
    }

    const visitorId = ensureVisitorId();
    const sessionId = touchSessionId();

    void discoverTechnologies(activeQuery, sessionId, visitorId, 10, showDebug)
      .then((res) => setDiscoverResult(res))
      .catch((err) => console.warn('[tp discover]', err));
  }, [activeQuery, mode, showDebug]);

  async function runSearch(nextQuery: string): Promise<void> {
    const trimmed = nextQuery.trim();
    if (!trimmed) {
      setStatus('error');
      setErrorMessage('Enter a technology name before searching.');
      return;
    }

    setDraftQuery(trimmed);
    setActiveQuery(trimmed);
    setStatus('loading');
    setErrorMessage(null);

    try {
      const execution = await searchTechnologies(trimmed, DEFAULT_LIMIT);
      const nextResult = execution.data.searchTechnologies ?? null;

      setResult(nextResult);
      setSource(execution.source);
      setSelectedTechnologyId(nextResult?.items[0]?.technology.id ?? null);
      setStatus('ready');

      trackAnalytics({
        type: 'search',
        query: trimmed,
        resultCount: nextResult?.items.length ?? 0,
        source: execution.source,
      });
    } catch (error) {
      setResult(null);
      setSource(null);
      setSelectedTechnologyId(null);
      setStatus('error');
      setErrorMessage(error instanceof Error ? error.message : 'GraphQL search failed.');
    }
  }

  function handleSubmit(event: FormEvent<HTMLFormElement>): void {
    event.preventDefault();
    void runSearch(draftQuery);
  }

  function handleSelect(hit: SearchHit, index: number): void {
    setSelectedTechnologyId(hit.technology.id);
    if (!source) {
      return;
    }

    trackAnalytics({
      type: 'click',
      query: activeQuery,
      entityId: hit.technology.id,
      entityName: hit.technology.name,
      position: index + 1,
      source,
    });
  }

  const schemaVersion = result?.schemaVersion ?? null;
  const rawEndpoint = import.meta.env.VITE_GRAPHQL_ENDPOINT?.trim() || '/graphql';
  const displayEndpoint = (rawEndpoint.startsWith('http://') || rawEndpoint.startsWith('https://')) 
    ? rawEndpoint 
    : (typeof window !== 'undefined' ? new URL(rawEndpoint, window.location.origin).href : rawEndpoint);
  
  const endpoint = displayEndpoint;
  const mockFallbackEnabled = import.meta.env.DEV && import.meta.env.VITE_ENABLE_MOCK_FALLBACK === 'true';
  const connectionBadgeLabel =
    status === 'loading'
      ? 'Searching…'
      : source === 'mock'
        ? 'Dev mock fallback'
        : source === 'live'
          ? 'GraphQL live'
          : 'Ready';
  const connectionBadgeClass =
    source === 'mock' ? 'badge--mock' : source === 'live' ? 'badge--live' : 'badge--idle';

  return (
    <main className="app-shell">
      <section className="hero">
        <div>
          <p className="eyebrow">TechPulse discovery shell</p>
          <h1>Search technologies from the schema, not from a hand-built DTO layer.</h1>
          <p className="hero__lede">
            This prototype is wired to the Gateway GraphQL contract and keeps the UI focused on
            discovery, schema/version metadata, and analytics event capture.
          </p>
        </div>

        <div className="hero__facts">
          <div className="fact-card">
            <span className="metric-label">GraphQL endpoint</span>
            <strong>{endpoint}</strong>
          </div>
          <div className="fact-card">
            <span className="metric-label">Session cookie</span>
            <strong>tp_sid</strong>
          </div>
          <div className="fact-card">
            <span className="metric-label">Visitor cookie</span>
            <strong>tp_vid</strong>
          </div>
        </div>
      </section>

      <section className="search-panel">
        <form className="search-form" onSubmit={handleSubmit}>
          <label className="search-form__label" htmlFor="techpulse-search">
            Search technologies
          </label>
          <div className="search-form__row">
            <input
              id="techpulse-search"
              className="search-input"
              type="search"
              value={draftQuery}
              onChange={(event) => setDraftQuery(event.target.value)}
              placeholder="Try kubernetes, temporal, react, or otel"
              spellCheck={false}
            />
            <button className="search-button" type="submit" disabled={status === 'loading'}>
              {status === 'loading' ? 'Searching…' : 'Search'}
            </button>
          </div>
        </form>

        <div className="status-row">
          <span className={`badge ${connectionBadgeClass}`}>{connectionBadgeLabel}</span>
          <span className="badge">{status === 'ready' ? `${items.length} results` : 'Waiting'}</span>
          <span className="badge">{schemaLabel(schemaVersion)}</span>
          {mockFallbackEnabled ? <span className="badge badge--warm">mock fallback enabled</span> : null}
        </div>

        {errorMessage ? <p className="error-banner">{errorMessage}</p> : null}
      </section>

      <section className="workspace">
        <div className="workspace__list">
          <div className="tab-bar">
            <button
              className={mode === 'search' ? 'active' : ''}
              onClick={() => setMode('search')}
              type="button"
            >
              Search
            </button>
            <button
              className={mode === 'discover' ? 'active' : ''}
              onClick={() => setMode('discover')}
              type="button"
            >
              Discover
            </button>
            {mode === 'discover' && (
              <label style={{ marginLeft: 'auto', display: 'flex', alignItems: 'center', gap: '6px', fontSize: '0.84rem', color: 'var(--text-muted)' }}>
                <input
                  type="checkbox"
                  checked={showDebug}
                  onChange={(e) => setShowDebug(e.target.checked)}
                />
                Debug
              </label>
            )}
          </div>

          {mode === 'search' ? (
            <>
              <div className="section-heading">
                <div>
                  <p className="eyebrow">Search results</p>
                  <h2>{activeQuery}</h2>
                </div>
                <p className="section-heading__meta">
                  {result ? `${result.totalCount} catalog hits` : 'No catalog data yet'}
                </p>
              </div>
              <ResultList
                items={items}
                selectedTechnologyId={selectedTechnologyId}
                onSelect={handleSelect}
              />
            </>
          ) : (
            <>
              <div className="section-heading">
                <div>
                  <p className="eyebrow">Discover</p>
                  <h2>{activeQuery}</h2>
                </div>
                <p className="section-heading__meta">
                  {discoverResult ? `${discoverResult.items.length} ranked results` : 'No discover data yet'}
                </p>
              </div>
              {discoverResult && discoverResult.items.length > 0 ? (
                <div className="result-list" role="list">
                  {discoverResult.items.map((item) => (
                    <DiscoverCard key={item.technology.id} item={item} showDebug={showDebug} />
                  ))}
                </div>
              ) : (
                <div className="empty-state">
                  <h3>No discover results yet</h3>
                  <p>Switch to the Discover tab to see ranked technology recommendations.</p>
                </div>
              )}
            </>
          )}
        </div>

        <aside className="workspace__detail">
          <div className="section-heading section-heading--stacked">
            <div>
              <p className="eyebrow">Selected technology</p>
              <h2>{selectedHit?.technology.name ?? 'No selection'}</h2>
            </div>
            <p className="section-heading__meta">
              Schema-backed cards, stubbed adjacent sections, and analytics logs.
            </p>
          </div>

          {selectedHit ? (
            <TechnologyCard hit={selectedHit} variant="detail" selected />
          ) : (
            <div className="empty-state empty-state--detail">
              <h3>Run a search to inspect a technology</h3>
              <p>
                The detail view stays intentionally thin until the recommendation and insight
                services arrive.
              </p>
            </div>
          )}

          <div className="stub-grid">
            <section className="stub-panel">
              <p className="eyebrow">Technology detail</p>
              <h3>Schema-backed shell</h3>
              <p>
                This area is reserved for full technology detail once the catalog owns the deeper
                entity view.
              </p>
            </section>

            <section className="stub-panel">
              <p className="eyebrow">Related technologies</p>
              <h3>Stub only for now</h3>
              <ul className="stub-list">
                {relatedStubs(selectedHit).map((item) => (
                  <li key={item}>{item}</li>
                ))}
              </ul>
            </section>

            <section className="stub-panel">
              <p className="eyebrow">Trend summary</p>
              <h3>Catalog scores surfaced from the search response</h3>
              <div className="stub-metrics">
                <div>
                  <span className="metric-label">Breakout</span>
                  <strong>{formatScore(selectedHit?.technology.trendSummary?.breakoutScore)}</strong>
                </div>
                <div>
                  <span className="metric-label">Momentum</span>
                  <strong>{formatScore(selectedHit?.technology.trendSummary?.momentumScore)}</strong>
                </div>
                <div>
                  <span className="metric-label">Freshness</span>
                  <strong>{formatScore(selectedHit?.technology.trendSummary?.freshnessScore)}</strong>
                </div>
                <div>
                  <span className="metric-label">Growth</span>
                  <strong>{formatScore(selectedHit?.technology.trendSummary?.growthScore)}</strong>
                </div>
              </div>
            </section>

            <section className="stub-panel">
              <p className="eyebrow">Explanation / evidence</p>
              <h3>Stub until the insight service lands</h3>
              <ul className="stub-list">
                <li>Selected by the current GraphQL search flow.</li>
                <li>Matched aliases are surfaced directly from the catalog response.</li>
                <li>Analytics events log search, click, and view interactions to the console.</li>
              </ul>
            </section>
          </div>
        </aside>
      </section>
    </main>
  );
}
