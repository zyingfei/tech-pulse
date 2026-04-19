import type { SearchHit } from './TechnologyCard';
import { TechnologyCard } from './TechnologyCard';

type ResultListProps = {
  items: SearchHit[];
  selectedTechnologyId: string | null;
  onSelect: (hit: SearchHit, index: number) => void;
};

export function ResultList({ items, selectedTechnologyId, onSelect }: ResultListProps) {
  if (items.length === 0) {
    return (
      <div className="empty-state">
        <h3>No results yet</h3>
        <p>Try searching for Kubernetes, Temporal, OpenTelemetry, or another technology.</p>
      </div>
    );
  }

  return (
    <div className="result-list" role="list">
      {items.map((hit, index) => (
        <TechnologyCard
          key={hit.technology.id}
          hit={hit}
          selected={hit.technology.id === selectedTechnologyId}
          onSelect={() => onSelect(hit, index)}
          rank={index + 1}
          variant="compact"
        />
      ))}
    </div>
  );
}

