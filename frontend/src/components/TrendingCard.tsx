import type { TrendingNowResult } from '../lib/graphql';
type TrendingItem = TrendingNowResult['items'][number];

function score(v: number | null | undefined) { return v == null ? '—' : v.toFixed(2); }

interface TrendingCardProps {
  item: TrendingItem;
  selected?: boolean;
  onSelect?: () => void;
}

export function TrendingCard({ item, selected = false, onSelect }: TrendingCardProps) {
  const tech = item.technology;
  const className = `tech-card tech-card--compact${selected ? ' tech-card--selected' : ''}`;
  return (
    <div
      className={className}
      role="listitem"
      onClick={onSelect}
      style={{ cursor: onSelect ? 'pointer' : undefined }}
    >
      <div className="tech-card__header">
        <span className="tech-card__rank">#{item.rank}</span>
        <span className="tech-card__name">{tech.name ?? tech.id}</span>
        {tech.category && <span className="tech-card__category-badge">{tech.category}</span>}
      </div>
      <div className="stub-metrics" style={{ marginTop: 6 }}>
        <div><span className="metric-label">Breakout</span><strong>{score(item.trendSummary.breakoutScore)}</strong></div>
        <div><span className="metric-label">Momentum</span><strong>{score(item.trendSummary.momentumScore)}</strong></div>
        <div><span className="metric-label">Growth</span><strong>{score(item.trendSummary.growthScore)}</strong></div>
      </div>
    </div>
  );
}
