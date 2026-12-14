-- Stable per-session key lets the Android player update a coalesced listen event
-- without creating a new row every time playback statistics are refreshed.
create unique index if not exists listening_events_user_client_event_uidx
  on public.listening_events (user_id, client_event_id)
  where client_event_id is not null;
