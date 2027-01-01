-- Shared, non-personal catalog summaries. Only the Pages Function has access.
create table public.compare_briefs (
  selection text primary key,
  snapshot text not null,
  brief text not null check (char_length(brief) between 1 and 1200),
  updated_at timestamptz not null default now()
);

alter table public.compare_briefs enable row level security;
revoke all on public.compare_briefs from public, anon, authenticated;
grant select, insert, update on public.compare_briefs to service_role;
