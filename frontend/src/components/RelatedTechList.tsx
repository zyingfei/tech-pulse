import { useMemo, useState } from 'react';
import type { RelatedTechResult } from '../lib/graphql';

type RelatedItem = RelatedTechResult['items'][number];

interface RelatedTechListProps {
  relatedTech: RelatedTechResult | null;
  detailEntityId: string | null;
  onNavigate: (query: string) => void;
}

// Collapse raw relation_type strings into user-facing groups.  The backend
// emits: used_with (SO + HN), commonly_mentioned_with (HN title co-mention),
// depends_on (deps.dev). This mapping keeps the UI compact while staying
// honest about what the signal is.
const RELATION_LABEL: Record<string, string> = {
  used_with: 'Used together',
  commonly_mentioned_with: 'Commonly mentioned with',
  depends_on: 'Depends on',
  dependency_of: 'Used by',
  alternative_to: 'Alternatives',
  same_class: 'Same category',
};

// Initial rows-per-group before the "Show more" button appears.
const INITIAL_PER_GROUP = 5;
// Increment each "Show more" click adds.
const PAGE_STEP = 5;

export function RelatedTechList({
  relatedTech,
  detailEntityId,
  onNavigate,
}: RelatedTechListProps) {
  // Track how many rows each group currently shows — allows per-group paging
  // without refetching the whole list.
  const [shownByGroup, setShownByGroup] = useState<Record<string, number>>({});

  const groups = useMemo(() => groupByRelation(relatedTech?.items ?? []), [relatedTech]);

  if (!relatedTech) {
    return (
      <p style={{ color: 'var(--text-muted)', fontSize: 12 }}>
        {detailEntityId ? 'Loading…' : 'Select a technology'}
      </p>
    );
  }
  if (groups.length === 0) {
    return (
      <p style={{ color: 'var(--text-muted)', fontSize: 12 }}>
        No graph neighbors yet for this technology — curated seeds and rarely-mentioned
        entities often land here until more edge data accumulates.
      </p>
    );
  }

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
      {groups.map(({ relation, items }) => {
        const shown = shownByGroup[relation] ?? INITIAL_PER_GROUP;
        const visible = items.slice(0, shown);
        const remaining = items.length - shown;
        return (
          <div key={relation}>
            <p
              style={{
                fontSize: 11,
                color: 'var(--text-muted)',
                textTransform: 'uppercase',
                letterSpacing: 0.5,
                margin: '0 0 4px',
              }}
            >
              {RELATION_LABEL[relation] ?? relation} · {items.length}
            </p>
            <ul className="stub-list">
              {visible.map((r) => (
                <li key={r.technology.id}>
                  <button
                    type="button"
                    onClick={() =>
                      onNavigate(
                        r.technology.canonicalName
                          || r.technology.name
                          || r.technology.id,
                      )
                    }
                    title="Jump to this technology"
                    style={{
                      background: 'transparent',
                      border: 0,
                      padding: 0,
                      color: 'var(--text, inherit)',
                      cursor: 'pointer',
                      textAlign: 'left',
                      font: 'inherit',
                    }}
                  >
                    <strong style={{ textDecoration: 'underline' }}>
                      {r.technology.canonicalName || r.technology.name || r.technology.id}
                    </strong>
                  </button>
                  <span
                    style={{ marginLeft: 6, color: 'var(--text-muted)', fontSize: 12 }}
                  >
                    {r.strength.toFixed(2)}
                  </span>
                </li>
              ))}
            </ul>
            {remaining > 0 && (
              <button
                type="button"
                onClick={() =>
                  setShownByGroup((prev) => ({
                    ...prev,
                    [relation]: shown + PAGE_STEP,
                  }))
                }
                style={{
                  marginTop: 4,
                  background: 'transparent',
                  border: 'none',
                  color: 'var(--accent, #3b82f6)',
                  cursor: 'pointer',
                  fontSize: 12,
                  padding: 0,
                }}
              >
                Show {Math.min(remaining, PAGE_STEP)} more →
              </button>
            )}
          </div>
        );
      })}
    </div>
  );
}

function groupByRelation(
  items: RelatedItem[],
): Array<{ relation: string; items: RelatedItem[] }> {
  const map = new Map<string, RelatedItem[]>();
  for (const item of items) {
    const key = item.relationType || 'related';
    const existing = map.get(key) ?? [];
    existing.push(item);
    map.set(key, existing);
  }
  // Sort items within each group by strength desc; then groups by total strength.
  const groups = Array.from(map.entries()).map(([relation, rows]) => ({
    relation,
    items: rows.sort((a, b) => b.strength - a.strength),
  }));
  groups.sort(
    (a, b) =>
      b.items.reduce((s, r) => s + r.strength, 0)
      - a.items.reduce((s, r) => s + r.strength, 0),
  );
  return groups;
}
