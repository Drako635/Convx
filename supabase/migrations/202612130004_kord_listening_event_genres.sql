alter table public.listening_events
  add column if not exists genre text;
