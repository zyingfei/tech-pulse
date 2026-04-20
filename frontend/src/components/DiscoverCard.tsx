import type { DiscoveredTech } from '../lib/graphql';

type DiscoverCardProps = {
  item: DiscoveredTech;
  showDebug: boolean;
  selected?: boolean;
  onSelect?: () => void;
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

export function DiscoverCard({ item, showDebug, selected = false, onSelect }: DiscoverCardProps) {
  const tech = item.technology;
  const className = ['tech-card', 'tech-card--compact', selected ? 'tech-card--selected' : ''].filter(Boolean).join(' ');
  return (
    <div className={className} role="listitem" onClick={onSelect} style={{ cursor: onSelect ? 'pointer' : undefined }}>
      <div className="tech-card__header">
        <span className="tech-card__rank">#{item.rank}</span>
        <span className="tech-card__name">{tech.name ?? tech.id}</span>
        <span className="tech-card__score">score {item.score.toFixed(3)}</span>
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
