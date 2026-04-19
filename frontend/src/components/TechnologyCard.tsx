import type { SearchTechnologiesQuery } from '../generated/graphql';

type SearchResult = NonNullable<SearchTechnologiesQuery['searchTechnologies']>;
export type SearchHit = SearchResult['items'][number];

type TechnologyCardProps = {
  hit: SearchHit;
  selected?: boolean;
  onSelect?: () => void;
  variant?: 'compact' | 'detail';
  rank?: number;
};

function score(value: number | null | undefined): string {
  return value == null ? '—' : value.toFixed(2);
}

function detailClassName(variant: 'compact' | 'detail', selected?: boolean): string {
  const classes = ['tech-card', `tech-card--${variant}`];
  if (selected) {
    classes.push('tech-card--selected');
  }
  return classes.join(' ');
}

export function TechnologyCard({
  hit,
  selected = false,
  onSelect,
  variant = 'compact',
  rank,
}: TechnologyCardProps) {
  const { technology } = hit;
  if (variant === 'compact') {
    return (
      <button className={detailClassName(variant, selected)} onClick={onSelect} type="button">
        <div className="tech-card__topline">
          <div>
            {rank != null && <p className="tech-card__rank">#{rank}</p>}
            <h3 className="tech-card__title">{technology.name}</h3>
            <p className="tech-card__canonical">{technology.canonicalName}</p>
          </div>
          <div className="tech-card__score-stack">
            <span className="pill pill--accent">{technology.category ?? 'uncategorized'}</span>
            <span className="pill">{technology.maturity ?? 'unknown'}</span>
          </div>
        </div>

        {technology.description ? (
          <p className="tech-card__description">{technology.description}</p>
        ) : null}

        <div className="tech-card__metrics">
          <div>
            <span className="metric-label">Quality</span>
            <strong>{score(technology.qualityScore)}</strong>
          </div>
          <div>
            <span className="metric-label">Lexical</span>
            <strong>{score(hit.lexicalScore)}</strong>
          </div>
          <div>
            <span className="metric-label">Semantic</span>
            <strong>{score(hit.semanticScore)}</strong>
          </div>
          <div>
            <span className="metric-label">Related</span>
            <strong>{technology.graphSummary?.relatedCount ?? '—'}</strong>
          </div>
        </div>

        <div className="tech-card__meta">
          {(technology.aliases ?? []).map((alias) => (
            <span className="chip" key={alias}>
              {alias}
            </span>
          ))}
          {(hit.matchedAliases ?? []).map((alias) => (
            <span className="chip chip--warm" key={`matched-${alias}`}>
              matched: {alias}
            </span>
          ))}
        </div>
      </button>
    );
  }

  return (
    <article className={detailClassName(variant, selected)} onClick={onSelect}>
      <div className="tech-card__topline">
        <div>
          {rank != null && <p className="tech-card__rank">#{rank}</p>}
          <h3 className="tech-card__title">{technology.name}</h3>
          <p className="tech-card__canonical">{technology.canonicalName}</p>
        </div>
        <div className="tech-card__score-stack">
          <span className="pill pill--accent">{technology.category ?? 'uncategorized'}</span>
          <span className="pill">{technology.maturity ?? 'unknown'}</span>
        </div>
      </div>

      {technology.description ? <p className="tech-card__description">{technology.description}</p> : null}

      <div className="tech-card__metrics">
        <div>
          <span className="metric-label">Quality</span>
          <strong>{score(technology.qualityScore)}</strong>
        </div>
        <div>
          <span className="metric-label">Lexical</span>
          <strong>{score(hit.lexicalScore)}</strong>
        </div>
        <div>
          <span className="metric-label">Semantic</span>
          <strong>{score(hit.semanticScore)}</strong>
        </div>
        <div>
          <span className="metric-label">Related</span>
          <strong>{technology.graphSummary?.relatedCount ?? '—'}</strong>
        </div>
      </div>

      <div className="tech-card__meta">
        {(technology.aliases ?? []).map((alias) => (
          <span className="chip" key={alias}>
            {alias}
          </span>
        ))}
        {(hit.matchedAliases ?? []).map((alias) => (
          <span className="chip chip--warm" key={`matched-${alias}`}>
            matched: {alias}
          </span>
        ))}
      </div>

      {variant === 'detail' ? (
        <div className="tech-card__detail-grid">
          <div className="mini-stat">
            <span className="metric-label">Homepage</span>
            <a href={technology.homepageUrl ?? '#'} target="_blank" rel="noreferrer">
              {technology.homepageUrl ?? 'not provided'}
            </a>
          </div>
          <div className="mini-stat">
            <span className="metric-label">Repository</span>
            <a href={technology.repositoryUrl ?? '#'} target="_blank" rel="noreferrer">
              {technology.repositoryUrl ?? 'not provided'}
            </a>
          </div>
          <div className="mini-stat">
            <span className="metric-label">Pagerank</span>
            <strong>{score(technology.graphSummary?.pagerank)}</strong>
          </div>
          <div className="mini-stat">
            <span className="metric-label">Bridge</span>
            <strong>{score(technology.graphSummary?.bridgeScore)}</strong>
          </div>
          <div className="mini-stat">
            <span className="metric-label">Breakout</span>
            <strong>{score(technology.trendSummary?.breakoutScore)}</strong>
          </div>
          <div className="mini-stat">
            <span className="metric-label">Momentum</span>
            <strong>{score(technology.trendSummary?.momentumScore)}</strong>
          </div>
        </div>
      ) : null}
    </article>
  );
}
