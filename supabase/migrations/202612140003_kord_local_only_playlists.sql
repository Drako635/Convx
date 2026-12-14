-- Keep Kord playlists strictly on-device. Imported playlists are persisted in Room only.
-- Remove legacy cloud copies and prevent client roles from reading or writing these tables.

delete from public.kord_playlist_tracks;
delete from public.kord_playlists;

drop policy if exists kord_playlists_select_own on public.kord_playlists;
drop policy if exists kord_playlists_insert_own on public.kord_playlists;
drop policy if exists kord_playlists_update_own on public.kord_playlists;
drop policy if exists kord_playlists_delete_own on public.kord_playlists;
drop policy if exists kord_playlists_owner_all on public.kord_playlists;

drop policy if exists kord_playlist_tracks_select_own on public.kord_playlist_tracks;
drop policy if exists kord_playlist_tracks_insert_own on public.kord_playlist_tracks;
drop policy if exists kord_playlist_tracks_update_own on public.kord_playlist_tracks;
drop policy if exists kord_playlist_tracks_delete_own on public.kord_playlist_tracks;
drop policy if exists kord_playlist_tracks_owner_all on public.kord_playlist_tracks;

revoke all on table public.kord_playlists, public.kord_playlist_tracks from anon, authenticated;
