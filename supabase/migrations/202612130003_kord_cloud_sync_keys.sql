alter table public.listening_events
  add column if not exists client_event_id text;
create unique index if not exists listening_events_user_client_event_uidx
  on public.listening_events (user_id, client_event_id);
alter table public.kord_playlists
  add column if not exists client_playlist_key text;
create unique index if not exists kord_playlists_user_client_key_uidx
  on public.kord_playlists (user_id, client_playlist_key);
create index if not exists listening_events_user_played_at_idx
  on public.listening_events (user_id, played_at desc);
create index if not exists ai_recommendations_user_active_idx
  on public.ai_recommendations (user_id, kind, created_at desc)
  where dismissed_at is null and acted_at is null;
alter table public.device_sessions
  add column if not exists device_key text;
create unique index if not exists device_sessions_user_device_key_uidx
  on public.device_sessions (user_id, device_key);
