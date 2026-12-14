-- Stable per-session key lets the Android player update a coalesced listen event
-- without creating a new row every time playback statistics are refreshed.
-- PostgreSQL permits multiple NULL values, so this must be a non-partial unique index
-- for PostgREST on_conflict=user_id,client_event_id inference to work.
create unique index if not exists listening_events_user_client_event_uidx
  on public.listening_events (user_id, client_event_id);
