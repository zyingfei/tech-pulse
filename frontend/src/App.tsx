import { useEffect, useMemo, useState, type FormEvent } from 'react';
import type { SearchTechnologiesQuery } from './generated/graphql';
import { CompareBrief } from './components/CompareBrief';
import { DiscoverCard } from './components/DiscoverCard';
import { FreshnessChip } from './components/FreshnessChip';
import { RelatedTechList } from './components/RelatedTechList';
import { ResultList } from './components/ResultList';
import { Sparkline } from './components/Sparkline';
import { TechnologyCard } from './components/TechnologyCard';
import { TrendingCard } from './components/TrendingCard';
import { trackAnalytics } from './lib/analytics';
import { ensureVisitorId, touchSessionId } from './lib/cookies';
import {
  discoverTechnologies,
  fetchCompareTechnologies,
  fetchRelatedTechnologies,
  fetchTrendingNow,
  fetchTrendSeries,
  searchTechnologies,
  type CompareResult,
  type DiscoverResult,
  type DiscoveredTech,
  type RelatedTechResult,
  type SearchExecution,
  type TrendingNowResult,
  type TrendSeriesResult,
} from './lib/graphql';

type SearchResult = NonNullable<SearchTechnologiesQuery['searchTechnologies']>;
type SearchHit = SearchResult['items'][number];

const DEFAULT_QUERY = 'kubernetes';
const DEFAULT_LIMIT = 8;

function formatScore(value: number | null | undefined): string {
  return value == null ? '—' : value.toFixed(2);
}

function divergenceSummary(
  primary: Array<{ technology: { id: string } }>,
  shadow: Array<{ technology: { id: string } }>,
): string {
  // Top-3 overlap count — quick eyeball of how much the two scorers agree at
  // the head. 3/3 = identical top; 0/3 = completely different ranking.
  const topN = 3;
  const primaryTop = new Set(primary.slice(0, topN).map((r) => r.technology.id));
  const shadowTop = shadow.slice(0, topN).map((r) => r.technology.id);
  const overlap = shadowTop.filter((id) => primaryTop.has(id)).length;
  return `${overlap}/${topN} top-3 match`;
}

function schemaLabel(version: SearchResult['schemaVersion']): string {
  if (!version) {
    return 'schema version unavailable';
  }

  return `${version.version} · ${version.activeFeatureSet} · ${version.activeTaxonomyVersion}`;
}

export function App() {
  const [draftQuery, setDraftQuery] = useState(DEFAULT_QUERY);
  const [activeQuery, setActiveQuery] = useState(DEFAULT_QUERY);
  const [result, setResult] = useState<SearchResult | null>(null);
  const [selectedTechnologyId, setSelectedTechnologyId] = useState<string | null>(null);
  const [status, setStatus] = useState<'idle' | 'loading' | 'ready' | 'error'>('idle');
  const [source, setSource] = useState<SearchExecution['source'] | null>(null);
  const [errorMessage, setErrorMessage] = useState<string | null>(null);
  const [mode, setMode] = useState<'search' | 'discover' | 'trending' | 'compare'>('search');
  const [discoverResult, setDiscoverResult] = useState<DiscoverResult | null>(null);
  const [showDebug, setShowDebug] = useState(false);
  const [selectedDiscoverItem, setSelectedDiscoverItem] = useState<DiscoveredTech | null>(null);
  const [uiVersion, setUiVersion] = useState<'classic' | 'refined'>('refined');

  // Trending Now + selected trending id for detail panel hydration
  const [trendingResult, setTrendingResult] = useState<TrendingNowResult | null>(null);
  const [selectedTrendingId, setSelectedTrendingId] = useState<string | null>(null);

  // Source-of-truth for "which list did the user most recently click?" —
  // used when entering Discover to pick the right seed. Without this, a
  // stale selection in one surface (trending) overrides a fresh click in
  // another (search). Reported 2026-04-22: selected Google Cloud in Search
  // → Discover anchored on Express.js because selectedTrendingId still
  // held the old value.
  const [lastSelectionSource, setLastSelectionSource] = useState<'search' | 'trending' | null>(
    null,
  );

  // Discover has one anchor seed that is captured when the user enters the
  // tab (from Search / Trending) and is NOT updated by clicking within the
  // Discover list — that would create a feedback loop where every click
  // reshuffles the ranking. The "Pivot from this" button on a DiscoverCard
  // is the only way to reseed while staying in the tab.
  const [discoverSeedId, setDiscoverSeedId] = useState<string | null>(null);
  const [discoverSeedName, setDiscoverSeedName] = useState<string | null>(null);
  // Developer A/B toggle: 'active' runs the default scorer, 'shadow' swaps to
  // the status=shadow model (typically LightGBM), 'compare' shows both.
  const [scorerMode, setScorerMode] = useState<'active' | 'shadow' | 'compare'>('active');
  // Track whether a distinct shadow model is actually registered. Computed
  // by a cheap probe on Discover entry: fetch with scorer='shadow' limit=1
  // and inspect metadata.modelVersion. If it's null / empty / equals the
  // active fallback, there's no real challenger and the Shadow/Compare
  // toggles are hidden so users don't get noise wrapped in a button.
  const [shadowAvailable, setShadowAvailable] = useState<boolean | null>(null);

  // Compare: track IDs selected for comparison (max 3)
  const [compareIds, setCompareIds] = useState<string[]>([]);
  const [compareResult, setCompareResult] = useState<CompareResult | null>(null);
  const [compareFailed, setCompareFailed] = useState(false);
  const [compareInput, setCompareInput] = useState('');

  // Related tech for selected entity
  const [relatedTech, setRelatedTech] = useState<RelatedTechResult | null>(null);

  // Trend series for selected entity + user-selectable lookback window.
  // Default 730d (2y): HN dataset + GH Archive ingest lag real-time by
  // 12-18mo on alpha; a 1y window frequently starts *after* the last
  // available data point and shows empty.  2y is the narrowest window
  // that consistently catches the tail of the data for active techs.
  const [trendSeries, setTrendSeries] = useState<TrendSeriesResult | null>(null);
  const [trendWindowDays, setTrendWindowDays] = useState<number>(730);

  const items = result?.items ?? [];
  const selectedHit = useMemo(
    () => items.find((hit) => hit.technology.id === selectedTechnologyId) ?? items[0] ?? null,
    [items, selectedTechnologyId]
  );

  // Derive the entity ID that is "active" in the detail panel. Priority per
  // mode so the detail panel follows wherever the user last clicked.
  const detailEntityId: string | null = (() => {
    if (mode === 'discover' && selectedDiscoverItem) return selectedDiscoverItem.technology.id;
    if (mode === 'trending' && selectedTrendingId) return selectedTrendingId;
    if (selectedHit) return selectedHit.technology.id;
    return null;
  })();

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

  // Capture the discover seed exactly once per entry into the tab. Pull from
  // Search or Trending selection directly (NOT detailTech — that includes
  // selectedDiscoverItem which is stale on re-entry). Clicks inside Discover
  // update selectedDiscoverItem, not the seed, so the list stays stable until
  // the user (a) leaves, picks a new anchor elsewhere, and comes back, or
  // (b) clicks "Pivot from this" on a card.
  useEffect(() => {
    if (mode !== 'discover') return;
    setSelectedDiscoverItem(null);

    // Seed priority: whichever surface the user interacted with MOST
    // RECENTLY. lastSelectionSource is updated inside the search and
    // trending click handlers, so its value here is authoritative.
    // Fallback chain if lastSelectionSource is somehow null: search, then
    // trending (search is the primary entry point for most flows).
    let seedTech = null;
    const resolveFromTrending = () => {
      if (selectedTrendingId && trendingResult) {
        const match = trendingResult.items.find(
          (i) => i.technology.id === selectedTrendingId,
        );
        if (match) return match.technology;
      }
      return null;
    };
    const resolveFromSearch = () => selectedHit?.technology ?? null;

    if (lastSelectionSource === 'trending') {
      seedTech = resolveFromTrending() ?? resolveFromSearch();
    } else {
      // 'search' or null (fresh load) — prefer search, fall back to trending.
      seedTech = resolveFromSearch() ?? resolveFromTrending();
    }

    if (seedTech) {
      setDiscoverSeedId(seedTech.id);
      setDiscoverSeedName(seedTech.canonicalName || seedTech.name || seedTech.id);
    } else {
      setDiscoverSeedId(null);
      setDiscoverSeedName(null);
    }
    // Intentional: only reseed on mode transition and when the seed's
    // source state changes; not every re-render.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [mode, selectedHit, selectedTrendingId, trendingResult, lastSelectionSource]);

  // Shadow-availability probe. Fires once when Discover is entered with a
  // valid query: asks the gateway for scorer="shadow" limit=1 and inspects
  // the returned modelVersion. If the shadow slot is empty the backend
  // silently resolves to the active (baseline-linear) scorer, so seeing
  // null OR the active model's version means "no distinct challenger".
  useEffect(() => {
    if (mode !== 'discover' || !activeQuery.trim()) return;
    const visitorId = ensureVisitorId();
    const sessionId = touchSessionId();
    let cancelled = false;
    void discoverTechnologies(activeQuery, sessionId, visitorId, 1, false, [], 'shadow', false)
      .then((res) => {
        if (cancelled) return;
        const mv = res.metadata?.modelVersion;
        const distinct = !!mv && mv !== 'baseline-linear' && mv !== '';
        setShadowAvailable(distinct);
        if (!distinct && (scorerMode === 'shadow' || scorerMode === 'compare')) {
          // Fallback — user had a shadow mode selected but there's no
          // shadow model; reset to active so they don't see broken output.
          setScorerMode('active');
        }
      })
      .catch(() => {
        if (!cancelled) setShadowAvailable(false);
      });
    return () => {
      cancelled = true;
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [mode]);

  useEffect(() => {
    if (mode !== 'discover' || !activeQuery.trim()) {
      return;
    }

    const visitorId = ensureVisitorId();
    const sessionId = touchSessionId();

    // The seed comes from discoverSeedId, not detailEntityId. detailEntityId
    // changes as the user clicks cards inside Discover; without this
    // indirection the useEffect would refetch on every click and the list
    // would never stabilise.
    const seedIds = discoverSeedId ? [discoverSeedId] : [];
    const primaryScorer = scorerMode === 'shadow' ? 'shadow' : 'active';
    const includeShadow = scorerMode === 'compare';
    void discoverTechnologies(
      activeQuery,
      sessionId,
      visitorId,
      10,
      showDebug,
      seedIds,
      primaryScorer,
      includeShadow,
    )
      .then((res) => setDiscoverResult(res))
      .catch((err) => console.warn('[tp discover]', err));
  }, [activeQuery, mode, showDebug, discoverSeedId, scorerMode]);

  // Fetch trending when in trending mode; also reset the per-entity selector
  // so the detail panel doesn't stick on a trending entity from a prior view.
  useEffect(() => {
    if (mode !== 'trending') return;
    setSelectedTrendingId(null);
    fetchTrendingNow(undefined, 12)
      .then((r) => {
        setTrendingResult(r);
        // Auto-select rank #1 so the detail panel hydrates immediately.
        if (r && r.items.length > 0) {
          setSelectedTrendingId(r.items[0].technology.id);
          setLastSelectionSource('trending');
        }
      })
      .catch(() => {});
  }, [mode]);

  // Fetch compare when in compare mode with enough IDs; when the user enters
  // compare with a selection elsewhere and no pills yet, seed the first pill
  // from the current detail entity (previously users had to re-type the id).
  useEffect(() => {
    if (mode === 'compare' && compareIds.length === 0 && detailEntityId) {
      setCompareIds([detailEntityId]);
      return;
    }
    if (mode !== 'compare' || compareIds.length < 2) {
      setCompareResult(null);
      return;
    }
    let current = true;
    setCompareResult(null);
    setCompareFailed(false);
    fetchCompareTechnologies(compareIds)
      .then(result => {
        if (!current) return;
        if (result) setCompareResult(result);
        else setCompareFailed(true);
      })
      .catch(() => { if (current) setCompareFailed(true); });
    return () => { current = false; };
    // detailEntityId intentionally omitted from deps so pill list is owned by
    // compareIds after initial seeding — otherwise selecting elsewhere resets
    // the compare pills.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [mode, compareIds]);

  // Fetch related tech; fetch the entity's full trend history once per entity
  // (wide 10y window) and let the selector slice it client-side.  The user's
  // selected window is interpreted as "last N days before the data cutoff"
  // rather than "last N days before now" — our HN / GH Archive ingest lags
  // real-time by 12-18 months, so anchoring to cutoff is what users mean.
  useEffect(() => {
    if (!detailEntityId) { setRelatedTech(null); setTrendSeries(null); return; }
    setTrendSeries(null);
    // Pull a bigger window so the grouped + paginated related-tech panel
    // has something to page through; server defaults to 10 otherwise.
    fetchRelatedTechnologies(detailEntityId, 30).then(setRelatedTech).catch(() => {});
    const to = new Date().toISOString();
    const from = new Date(Date.now() - 10 * 365 * 24 * 60 * 60 * 1000).toISOString();
    fetchTrendSeries(detailEntityId, from, to).then(setTrendSeries).catch(() => {});
  }, [detailEntityId]);

  // Cutoff = latest timestamp across all series; slice by selected window.
  const { cutoffDate, slicedTrendPoints } = useMemo(() => {
    if (!trendSeries || trendSeries.points.length === 0) {
      return { cutoffDate: null as Date | null, slicedTrendPoints: [] as typeof trendSeries extends null ? never : NonNullable<typeof trendSeries>['points'] };
    }
    let maxTs = 0;
    for (const p of trendSeries.points) {
      const t = new Date(String(p.ts)).getTime();
      if (t > maxTs) maxTs = t;
    }
    const cutoff = new Date(maxTs);
    const sliceStart = maxTs - trendWindowDays * 24 * 60 * 60 * 1000;
    const sliced = trendSeries.points.filter(p => new Date(String(p.ts)).getTime() >= sliceStart);
    return { cutoffDate: cutoff, slicedTrendPoints: sliced };
  }, [trendSeries, trendWindowDays]);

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
      setLastSelectionSource('search');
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
    setLastSelectionSource('search');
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

  function handleAddCompareId(id: string): void {
    const trimmed = id.trim();
    if (!trimmed || compareIds.includes(trimmed) || compareIds.length >= 3) return;
    setCompareIds([...compareIds, trimmed]);
    setCompareInput('');
  }

  function handleRemoveCompareId(id: string): void {
    setCompareIds(compareIds.filter(c => c !== id));
  }

  const schemaVersion = result?.schemaVersion ?? null;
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

  // Determine detail entity data for the right panel. Needs to follow whichever
  // list the user most recently clicked into — discover, trending, or search.
  // Previously only discover + search were wired, so selecting a trending card
  // updated the little selected-state outline but the right panel stayed on
  // the last search hit.
  const detailTech = (() => {
    if (mode === 'discover' && selectedDiscoverItem) {
      return selectedDiscoverItem.technology;
    }
    if (mode === 'trending' && selectedTrendingId && trendingResult) {
      const match = trendingResult.items.find(
        (i) => i.technology.id === selectedTrendingId,
      );
      if (match) return match.technology;
    }
    return selectedHit?.technology ?? null;
  })();

  return (
    <main className={`app-shell app-shell--${uiVersion}`}>
      <section className="app-header">
        <div className="app-header__copy">
          <p className="eyebrow">TechPulse</p>
          <h1>Technology intelligence workspace</h1>
          <p className="app-header__lede">
            Search, discover, and compare technologies powered by live trend signals.
          </p>
        </div>
        <div className="app-header__controls">
          <p className="metric-label">UI version</p>
          <div className="app-version-switch" role="group" aria-label="UI version switch">
            <button
              type="button"
              className={uiVersion === 'classic' ? 'active' : ''}
              aria-pressed={uiVersion === 'classic'}
              onClick={() => setUiVersion('classic')}
            >
              Classic
            </button>
            <button
              type="button"
              className={uiVersion === 'refined' ? 'active' : ''}
              aria-pressed={uiVersion === 'refined'}
              onClick={() => setUiVersion('refined')}
            >
              Refined
            </button>
          </div>
          <p className="app-header__hint">Compare both versions and keep what works best.</p>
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
          {mockFallbackEnabled ? <span className="badge badge--warm">mock fallback enabled (DEV)</span> : null}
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
            <button
              className={mode === 'trending' ? 'active' : ''}
              onClick={() => setMode('trending')}
              type="button"
            >
              Trending
            </button>
            <button
              className={mode === 'compare' ? 'active' : ''}
              onClick={() => setMode('compare')}
              type="button"
            >
              Compare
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
            <div style={{ marginLeft: mode === 'discover' ? '8px' : 'auto', display: 'flex', alignItems: 'center' }}>
              <FreshnessChip />
            </div>
          </div>

          {mode === 'search' && (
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
          )}

          {mode === 'discover' && (
            <>
              <div className="section-heading">
                <div>
                  <p className="eyebrow">
                    Discover
                    {discoverResult?.metadata?.modelVersion && (
                      <span style={{ marginLeft: 8, color: 'var(--text-muted)', fontSize: 11 }}>
                        · scored by <strong>{discoverResult.metadata.modelVersion}</strong>
                      </span>
                    )}
                    {discoverResult?.metadata?.rankingPolicyVersion && (
                      <span style={{ marginLeft: 8, color: 'var(--text-muted)', fontSize: 11 }}>
                        · policy {discoverResult.metadata.rankingPolicyVersion}
                      </span>
                    )}
                  </p>
                  <h2>{activeQuery}</h2>
                  {discoverSeedId && (
                    <p style={{ fontSize: 12, color: 'var(--text-muted)', margin: '4px 0 0' }}>
                      Anchored on <strong>{discoverSeedName ?? discoverSeedId}</strong> · click
                      cards to inspect, "Pivot from this" to reseed here, or change your anchor
                      in Search / Trending and come back.
                    </p>
                  )}
                  {shadowAvailable && (
                    <div style={{ display: 'flex', gap: 4, marginTop: 8 }}>
                      {([
                        { label: 'Active', mode: 'active' as const },
                        { label: 'Shadow (LightGBM)', mode: 'shadow' as const },
                        { label: 'Compare', mode: 'compare' as const },
                      ]).map((opt) => (
                        <button
                          key={opt.mode}
                          type="button"
                          onClick={() => setScorerMode(opt.mode)}
                          aria-pressed={scorerMode === opt.mode}
                          style={{
                            padding: '2px 10px',
                            fontSize: 11,
                            background: scorerMode === opt.mode ? 'var(--accent, #3b82f6)' : 'transparent',
                            color: scorerMode === opt.mode ? '#fff' : 'var(--text-muted)',
                            border: '1px solid var(--border, #ddd)',
                            borderRadius: 4,
                            cursor: 'pointer',
                          }}
                        >
                          {opt.label}
                        </button>
                      ))}
                    </div>
                  )}
                  {shadowAvailable === false && (
                    <p style={{ marginTop: 8, fontSize: 11, color: 'var(--text-muted)' }}>
                      No shadow model registered. A/B toggles appear here once a
                      challenger model lands in the registry (see training pipeline).
                    </p>
                  )}
                </div>
                <p className="section-heading__meta">
                  {discoverResult ? `${discoverResult.items.length} ranked results` : 'No discover data yet'}
                </p>
              </div>
              {discoverResult && discoverResult.items.length > 0 ? (
                <div className="result-list" role="list">
                  {discoverResult.items.map((item) => (
                    <DiscoverCard
                      key={item.technology.id}
                      item={item}
                      showDebug={showDebug}
                      selected={selectedDiscoverItem?.technology.id === item.technology.id}
                      isSeed={item.technology.id === discoverSeedId}
                      onSelect={() => setSelectedDiscoverItem(item)}
                      onPivot={() => {
                        // Reseed around this card; keep it selected so the
                        // detail panel continues to show what the user just
                        // pivoted onto. useEffect will fire because
                        // discoverSeedId changed → one-shot refetch.
                        setDiscoverSeedId(item.technology.id);
                        setDiscoverSeedName(
                          item.technology.canonicalName || item.technology.name || item.technology.id,
                        );
                        setSelectedDiscoverItem(item);
                      }}
                    />
                  ))}
                </div>
              ) : (
                <div className="empty-state">
                  <h3>No discover results yet</h3>
                  <p>Switch to the Discover tab to see ranked technology recommendations.</p>
                </div>
              )}
              {/* Degenerate-shadow banner. Happens when the LightGBM model is
                  in cold-start: trained on a label window with zero engagement
                  events, so ONNX predicts 0 for every input. The list rows all
                  show 'score 0.000' which looks like "the model is broken" but
                  it's actually "the model has no signal yet" — say so. */}
              {scorerMode === 'shadow'
                && discoverResult
                && discoverResult.items.length > 0
                && discoverResult.items.every((i) => i.score === 0) && (
                  <div
                    style={{
                      margin: '12px 0',
                      padding: '10px 12px',
                      background: 'rgba(234, 179, 8, 0.08)',
                      border: '1px solid rgba(234, 179, 8, 0.3)',
                      borderRadius: 6,
                      fontSize: 12,
                      color: 'var(--text-muted)',
                    }}
                  >
                    <strong>Shadow model predicts 0 for every candidate.</strong> This
                    means the engagement ranker was trained during a cold-start (no
                    user_event data yet), so its output carries no signal. The list
                    order you see is the raw candidate pool sorted by graph weight,
                    not a real ranking. Will improve once user clicks accumulate and
                    the trainer reruns.
                  </div>
                )}
              {scorerMode === 'compare'
                && discoverResult
                && discoverResult.shadowItems
                && discoverResult.shadowItems.length > 0 && (
                  <section style={{ marginTop: 24, paddingTop: 16, borderTop: '1px solid var(--border, #ddd)' }}>
                    <p className="eyebrow" style={{ marginBottom: 4 }}>
                      Shadow scorer — {discoverResult.shadowMetadata?.modelVersion ?? '?'}
                    </p>
                    <p style={{ fontSize: 12, color: 'var(--text-muted)', margin: '0 0 8px' }}>
                      Same candidate pool, re-ranked by the alternate scorer. Top-3 divergence:
                      {' '}<strong>
                        {divergenceSummary(discoverResult.items, discoverResult.shadowItems)}
                      </strong>
                    </p>
                    <ol style={{ fontSize: 13, color: 'var(--text-muted)', paddingLeft: 20, margin: 0 }}>
                      {discoverResult.shadowItems.slice(0, 10).map((s) => (
                        <li key={s.technology.id} style={{ marginBottom: 2 }}>
                          {s.technology.canonicalName || s.technology.name || s.technology.id}
                          <span style={{ marginLeft: 6, color: 'var(--text-muted)', fontSize: 11 }}>
                            score {s.score.toFixed(3)}
                          </span>
                        </li>
                      ))}
                    </ol>
                  </section>
                )}
            </>
          )}

          {mode === 'trending' && (
            <>
              <div className="section-heading">
                <div>
                  <p className="eyebrow">Trending Now</p>
                  <h2>Top technologies this week</h2>
                </div>
                <p className="section-heading__meta">
                  {trendingResult ? `${trendingResult.items.length} ranked` : 'Loading…'}
                </p>
              </div>
              {trendingResult && trendingResult.items.length > 0 ? (
                <div className="result-list" role="list">
                  {trendingResult.items.map((item) => (
                    <TrendingCard
                      key={item.technology.id}
                      item={item}
                      selected={item.technology.id === selectedTrendingId}
                      onSelect={() => {
                        setSelectedTrendingId(item.technology.id);
                        setLastSelectionSource('trending');
                      }}
                    />
                  ))}
                </div>
              ) : (
                <div className="empty-state">
                  <h3>Loading trending technologies…</h3>
                  <p>Fetching live trendingNow data from the gateway.</p>
                </div>
              )}
            </>
          )}

          {mode === 'compare' && (
            <>
              <div className="section-heading">
                <div>
                  <p className="eyebrow">Compare</p>
                  <h2>Side-by-side comparison</h2>
                </div>
                <p className="section-heading__meta">Add 2–3 technology IDs to compare</p>
              </div>

              <div className="compare-pills">
                {compareIds.map((id) => (
                  <span key={id} className="compare-pill">
                    {id}
                    <button onClick={() => handleRemoveCompareId(id)} type="button" aria-label={`Remove ${id}`}>×</button>
                  </span>
                ))}
              </div>

              <form
                onSubmit={(e) => { e.preventDefault(); handleAddCompareId(compareInput); }}
                style={{ display: 'flex', gap: 8, marginBottom: 12 }}
              >
                <input
                  className="search-input"
                  style={{ flex: 1 }}
                  type="text"
                  value={compareInput}
                  onChange={(e) => setCompareInput(e.target.value)}
                  placeholder="Enter a technology ID and press Enter"
                  disabled={compareIds.length >= 3}
                />
                <button
                  className="search-button"
                  type="submit"
                  disabled={compareIds.length >= 3 || !compareInput.trim()}
                >
                  Add
                </button>
                {detailEntityId && (
                  <button
                    className="search-button"
                    type="button"
                    disabled={compareIds.includes(detailEntityId) || compareIds.length >= 3}
                    onClick={() => handleAddCompareId(detailEntityId)}
                    style={{ fontSize: '0.84rem', padding: '8px 12px' }}
                  >
                    Add current
                  </button>
                )}
              </form>

              {compareResult?.missingIds.length ? (
                <p role="status">Not found — {compareResult.missingIds.join(', ')}</p>
              ) : null}
              {compareResult && compareResult.items.length > 0 ? (
                <div className="compare-grid">
                  {compareResult.items.map((tech) => (
                    <div key={tech.id} className="compare-col">
                      <h4>{tech.name}</h4>
                      <p style={{ color: 'var(--text-muted)', fontSize: '0.84rem', margin: '0 0 8px' }}>
                        {tech.category} · {tech.maturity ?? 'unknown maturity'}
                      </p>
                      {tech.description && (
                        <p style={{ fontSize: '0.82rem', color: 'var(--text-muted)', marginBottom: 8 }}>{tech.description}</p>
                      )}
                      <div className="stub-metrics" style={{ gridTemplateColumns: 'repeat(2, 1fr)' }}>
                        <div><span className="metric-label">Breakout</span><strong>{formatScore(tech.trendSummary?.breakoutScore)}</strong></div>
                        <div><span className="metric-label">Momentum</span><strong>{formatScore(tech.trendSummary?.momentumScore)}</strong></div>
                        <div><span className="metric-label">Growth</span><strong>{formatScore(tech.trendSummary?.growthScore)}</strong></div>
                        <div><span className="metric-label">Pagerank</span><strong>{formatScore(tech.graphSummary?.pagerank)}</strong></div>
                      </div>
                    </div>
                  ))}
                </div>
              ) : compareResult ? null : compareIds.length >= 2 ? (
                <div className="empty-state">
                  <p>{compareFailed ? 'Could not load the comparison. Check the IDs and try again.' : 'Loading comparison…'}</p>
                </div>
              ) : (
                <div className="empty-state">
                  <h3>Add at least 2 technology IDs</h3>
                  <p>Use the input above or click "Add current" when a technology is selected in Search or Discover.</p>
                </div>
              )}
              {import.meta.env.VITE_ENABLE_COMPARE_BRIEFS === 'true' &&
                compareIds.length >= 2 && compareResult?.items.length === compareIds.length &&
                compareResult.items.every((item, i) => item.id === compareIds[i]) && (
                  <CompareBrief key={JSON.stringify(compareIds)} ids={compareIds} />
                )}
            </>
          )}
        </div>

        <aside className="workspace__detail">
          <div className="section-heading section-heading--stacked">
            <div>
              <p className="eyebrow">Selected technology</p>
              <h2>{detailTech?.name ?? 'No selection'}</h2>
            </div>
            <p className="section-heading__meta">
              Schema-backed cards, live related and trend panels, and analytics logs.
            </p>
          </div>

          {selectedHit && mode !== 'discover' ? (
            <TechnologyCard hit={selectedHit} variant="detail" selected />
          ) : mode === 'discover' && selectedDiscoverItem ? (
            <div className="tech-card tech-card--detail">
              <div className="tech-card__topline">
                <div>
                  <h3 className="tech-card__title">{selectedDiscoverItem.technology.name}</h3>
                  <p className="tech-card__canonical">{selectedDiscoverItem.technology.canonicalName}</p>
                </div>
                <div className="tech-card__score-stack">
                  <span className="pill pill--accent">{selectedDiscoverItem.technology.category ?? 'uncategorized'}</span>
                  <span className="pill">{selectedDiscoverItem.technology.maturity ?? 'unknown'}</span>
                </div>
              </div>
              {selectedDiscoverItem.technology.description && (
                <p className="tech-card__description">{selectedDiscoverItem.technology.description}</p>
              )}
              <div className="tech-card__metrics">
                <div>
                  <span className="metric-label">Quality</span>
                  <strong>{formatScore(selectedDiscoverItem.technology.qualityScore)}</strong>
                </div>
                <div>
                  <span className="metric-label">Score</span>
                  <strong>{selectedDiscoverItem.score.toFixed(3)}</strong>
                </div>
                <div>
                  <span className="metric-label">Rank</span>
                  <strong>#{selectedDiscoverItem.rank}</strong>
                </div>
                <div>
                  <span className="metric-label">Related</span>
                  <strong>{selectedDiscoverItem.technology.graphSummary?.relatedCount ?? '—'}</strong>
                </div>
              </div>
            </div>
          ) : (
            <div className="empty-state empty-state--detail">
              <h3>Run a search or select a result</h3>
              <p>
                The detail view stays intentionally thin until the recommendation and insight
                services arrive.
              </p>
            </div>
          )}

          <div className="stub-grid">
            <section className="stub-panel">
              <p className="eyebrow">Technology detail</p>
              <h3>{detailTech?.name ?? 'No selection'}</h3>
              {detailTech ? (
                <>
                  <p style={{ margin: '6px 0 0', color: 'var(--text-muted)', fontSize: '0.88rem' }}>
                    {detailTech.category ?? 'Uncategorized'} · {detailTech.maturity ?? 'Unknown maturity'} · Quality: {formatScore(detailTech.qualityScore)}
                  </p>
                  {detailTech.description && (
                    <p style={{ margin: '6px 0 0', color: 'var(--text-muted)', lineHeight: 1.5, fontSize: '0.88rem' }}>
                      {detailTech.description}
                    </p>
                  )}
                </>
              ) : (
                <p>Select a technology to see details.</p>
              )}
            </section>

            <section className="stub-panel">
              <p className="eyebrow">Related technologies</p>
              <h3>Graph neighbors</h3>
              <RelatedTechList
                relatedTech={relatedTech}
                detailEntityId={detailEntityId}
                onNavigate={(name) => void runSearch(name)}
              />
            </section>

            <section className="stub-panel">
              <p className="eyebrow">Trend summary</p>
              <h3>Catalog scores + mention history</h3>
              <div style={{ display: 'flex', gap: 4, marginBottom: 8 }}>
                {[
                  { label: '30d', days: 30 },
                  { label: '90d', days: 90 },
                  { label: '6m', days: 180 },
                  { label: '1y', days: 365 },
                  { label: '2y', days: 730 },
                  { label: 'All', days: 3650 },
                ].map(opt => (
                  <button
                    key={opt.label}
                    type="button"
                    onClick={() => setTrendWindowDays(opt.days)}
                    aria-pressed={trendWindowDays === opt.days}
                    style={{
                      padding: '2px 8px',
                      fontSize: 11,
                      background: trendWindowDays === opt.days ? 'var(--accent, #3b82f6)' : 'transparent',
                      color: trendWindowDays === opt.days ? '#fff' : 'var(--text-muted)',
                      border: '1px solid var(--border, #ddd)',
                      borderRadius: 4,
                      cursor: 'pointer',
                    }}
                  >
                    {opt.label}
                  </button>
                ))}
              </div>
              <div className="stub-metrics">
                <div>
                  <span className="metric-label">Breakout</span>
                  <strong>{formatScore(detailTech?.trendSummary?.breakoutScore)}</strong>
                </div>
                <div>
                  <span className="metric-label">Momentum</span>
                  <strong>{formatScore(detailTech?.trendSummary?.momentumScore)}</strong>
                </div>
                <div>
                  <span className="metric-label">Freshness</span>
                  <strong>{formatScore(detailTech?.trendSummary?.freshnessScore)}</strong>
                </div>
                <div>
                  <span className="metric-label">Growth</span>
                  <strong>{formatScore(detailTech?.trendSummary?.growthScore)}</strong>
                </div>
              </div>
              {trendSeries && slicedTrendPoints.length > 0 ? (
                <>
                  <div style={{ marginTop: 10 }}>
                    <Sparkline points={slicedTrendPoints.map(p => ({ ts: String(p.ts), value: p.value }))} />
                  </div>
                  {cutoffDate && (
                    <p style={{ color: 'var(--text-muted)', fontSize: 11, marginTop: 6 }}>
                      Data through {cutoffDate.toISOString().slice(0, 10)} · HN + GH Archive ingest currently lags real-time.
                    </p>
                  )}
                </>
              ) : trendSeries && trendSeries.points.length > 0 ? (
                <p style={{ color: 'var(--text-muted)', fontSize: 12, marginTop: 8 }}>
                  No mentions in the selected window — this tech has history, but none in the last {trendWindowDays} days before the data cutoff
                  {cutoffDate ? ` (${cutoffDate.toISOString().slice(0, 10)})` : ''}. Widen the range to see older mentions.
                </p>
              ) : trendSeries && trendSeries.points.length === 0 ? (
                <p style={{ color: 'var(--text-muted)', fontSize: 12, marginTop: 8 }}>
                  No mention history yet — this technology hasn't been picked up by HN / GitHub Archive signals. Curated seeds and rarely-discussed tools often land here.
                </p>
              ) : (
                <p style={{ color: 'var(--text-muted)', fontSize: 12, marginTop: 8 }}>
                  {detailEntityId ? 'Loading…' : 'Select a technology'}
                </p>
              )}
            </section>

            <section className="stub-panel">
              <p className="eyebrow">Explanation / evidence</p>
              <h3>Discover reasoning</h3>
              {mode === 'discover' && selectedDiscoverItem?.explanation ? (
                <>
                  <p style={{ color: 'var(--text-muted)', marginBottom: 8 }}>{selectedDiscoverItem.explanation.summary}</p>
                  <ul className="stub-list">
                    {selectedDiscoverItem.explanation.bullets?.map((b, i) => <li key={i}>{b}</li>)}
                  </ul>
                </>
              ) : (
                <ul className="stub-list">
                  <li>Selected by the current GraphQL search flow.</li>
                  <li>Matched aliases are surfaced directly from the catalog response.</li>
                  <li>Analytics events log search, click, and view interactions to the console.</li>
                  {mode === 'discover' && <li>Select a Discover result with includeExplanation=true to see reasoning here.</li>}
                </ul>
              )}
            </section>
          </div>
        </aside>
      </section>
    </main>
  );
}
