import type { DiscoveredTech } from '../lib/graphql';

type DiscoverCardProps = {
  item: DiscoveredTech;
  showDebug: boolean;
  selected?: boolean;
  isSeed?: boolean;
  onSelect?: () => void;
  onPivot?: () => void;
};

function reasonLabel(code: string): string {
  const labels: Record<string, string> = {
    breakout: 'Breakout',
    trending: 'Trending',
    popular: 'Popular',
    fresh: 'Fresh',
    ecosystem_leader: 'Ecosystem Leader',
    semantic_match: 'Semantic Match',
  };
  return labels[code] ?? code;
}

export function DiscoverCard({
  item,
  showDebug,
  selected = false,
  isSeed = false,
  onSelect,
  onPivot,
}: DiscoverCardProps) {
  const tech = item.technology;
  const className = ['tech-card', 'tech-card--compact', selected ? 'tech-card--selected' : '']
    .filter(Boolean)
    .join(' ');
  return (
    <div className={className} role="listitem" onClick={onSelect} style={{ cursor: onSelect ? 'pointer' : undefined }}>
      <div className="tech-card__header">
        <span className="tech-card__rank">#{item.rank}</span>
        <span className="tech-card__name">{tech.name ?? tech.id}</span>
        <span className="tech-card__score">score {item.score.toFixed(3)}</span>
        {onPivot && !isSeed && (
          <button
            type="button"
            onClick={(e) => {
              e.stopPropagation();
              onPivot();
            }}
            title="Re-rank Discover around this technology"
            style={{
              marginLeft: 'auto',
              padding: '2px 8px',
              fontSize: 11,
              background: 'transparent',
              color: 'var(--text-muted)',
              border: '1px solid var(--border, #ddd)',
              borderRadius: 4,
              cursor: 'pointer',
            }}
          >
            Pivot from this
          </button>
        )}
        {isSeed && (
          <span
            style={{
              marginLeft: 'auto',
              fontSize: 10,
              padding: '2px 6px',
              borderRadius: 4,
              background: 'var(--accent-muted, rgba(59,130,246,0.2))',
              color: 'var(--accent, #3b82f6)',
            }}
          >
            ANCHOR
          </span>
        )}
      </div>
      {tech.category && <div className="tech-card__category">{tech.category}</div>}
      {item.reasonCodes.length > 0 && (
        <div className="tech-card__reasons">
          {item.reasonCodes.map((code) => (
            <span key={code} className="reason-badge">{reasonLabel(code)}</span>
          ))}
        </div>
      )}
      {showDebug && item.debug && (
        <details className="debug-panel">
          <summary>Debug</summary>
          <table>
            <tbody>
              {item.debug.featureValues.map((fv) => (
                <tr key={fv.name}>
                  <td>{fv.name}</td>
                  <td>{fv.value.toFixed(4)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </details>
      )}
    </div>
  );
}
