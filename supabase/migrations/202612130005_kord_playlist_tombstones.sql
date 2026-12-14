-- Keep playlist deletion tombstones so stale offline devices cannot resurrect deleted playlists.
alter table public.kord_playlists
  add column if not exists deleted_at timestamptz;

create index if not exists kord_playlists_user_deleted_idx
  on public.kord_playlists(user_id, deleted_at)
  where deleted_at is not null;
