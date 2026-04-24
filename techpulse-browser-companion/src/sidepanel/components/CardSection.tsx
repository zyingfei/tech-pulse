import type { ReactNode } from 'react';

export interface CardItem {
  id: string;
  title: string;
  description?: string;
  label?: string;
  summary?: string;
  reason?: string;
  reasonCodes?: string[];
  candidateSources?: string[];
  actionUrl?: string;
}

export const CardSection = ({
  title,
  items,
  onClick,
  onDismiss,
  disabled,
  debugVisible = false,
  variant = 'details',
}: {
  title: string;
  items: CardItem[];
  onClick: (item: CardItem) => void;
  onDismiss: (id: string) => void;
  disabled?: boolean;
  debugVisible?: boolean;
  variant?: 'map' | 'details';
}): ReactNode => (
  <section className={`cardSection cardSection-${variant}`}>
    <h3>{title}</h3>
    <div className="cardGrid">
      {items.map((item) => {
        const reasonCodes = Array.isArray(item.reasonCodes) ? item.reasonCodes : [];
        const candidateSources = Array.isArray(item.candidateSources) ? item.candidateSources : [];
        const tooltipEntries = reasonCodes.length > 0 ? reasonCodes : candidateSources;
        const hasTooltip = tooltipEntries.length > 0;
        const tooltipId = `card-provenance-${item.id}`;
        const tooltipText = hasTooltip ? tooltipEntries.join(' • ') : '';

        return (
          <article key={item.id} className={`card card-${variant}`}>
            <div className="cardHeader">
              <strong>{item.title}</strong>
              <div className="cardHeaderMeta">
                {debugVisible && hasTooltip ? (
                  <div className="cardInfo">
                    <button
                      aria-describedby={tooltipId}
                      aria-label={`Show provenance for ${item.title}`}
                      className="cardInfoButton"
                      title={tooltipText}
                      type="button"
                    >
                      <span aria-hidden="true">i</span>
                    </button>
                    <span className="cardTooltip" id={tooltipId} role="tooltip">
                      {tooltipText}
                    </span>
                  </div>
                ) : null}
                {item.label ? <span className="cardBadge">{item.label}</span> : null}
              </div>
            </div>
            {item.description ? <p>{item.description}</p> : null}
            {item.summary ? <p className="muted">{item.summary}</p> : null}
            {item.reason ? <p className="muted">{item.reason}</p> : null}
            <div className="row">
              <button
                className="button"
                onClick={() => !disabled && item.actionUrl && onClick(item)}
                disabled={disabled || !item.actionUrl}
                type="button"
              >
                Open
              </button>
              <button
                className="button buttonSecondary"
                onClick={() => !disabled && onDismiss(item.id)}
                disabled={disabled}
                type="button"
              >
                Dismiss
              </button>
            </div>
          </article>
        );
      })}
    </div>
  </section>
);
