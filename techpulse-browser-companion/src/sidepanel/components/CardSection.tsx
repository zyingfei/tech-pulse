import type { ReactNode } from 'react';

export interface CardItem {
  id: string;
  title: string;
  description?: string;
  label?: string;
  summary?: string;
  reason?: string;
  actionUrl?: string;
}

export const CardSection = ({
  title,
  items,
  onClick,
  onDismiss,
  disabled,
}: {
  title: string;
  items: CardItem[];
  onClick: (item: CardItem) => void;
  onDismiss: (id: string) => void;
  disabled?: boolean;
}): ReactNode => (
  <section>
    <h3>{title}</h3>
    <div className="cardGrid">
      {items.map((item) => (
        <article key={item.id} className="card">
          <strong>{item.title}</strong>
          {item.description ? <p>{item.description}</p> : null}
          {item.label ? <p className="muted">{item.label}</p> : null}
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
              className="button"
              onClick={() => !disabled && onDismiss(item.id)}
              disabled={disabled}
              type="button"
              style={{ background: '#334155' }}
            >
              Dismiss
            </button>
          </div>
        </article>
      ))}
    </div>
  </section>
);
