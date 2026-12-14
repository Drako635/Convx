# Kord Smart — remaining integration checklist

## Supabase security hardening
The security hardening migration is tracked in `supabase/migrations/202612130002_kord_security_hardening.sql`.
It revokes direct execution of the auth-user trigger function, pins the timestamp trigger search path, and wraps `auth.uid()` in scalar subqueries in the ownership policies. The live project was checked after applying it: the Supabase security issue report returned no findings.

## Current Android account state
The Android app has mandatory Kord email/password sign-up and sign-in, Google OAuth PKCE browser flow, encrypted persisted sessions, refresh, offline cached identity fallback, and initial profile/preferences creation. The Google provider still needs to be enabled in the Supabase dashboard and the redirect URI allowlisted. Local audio files remain on-device.

## Google sign-in — provider configuration required
Google OAuth is not interchangeable with a Google session used by YouTube Music. To enable Kord Google sign-in, configure Google as an Auth provider in the Supabase dashboard and register the Android redirect URI / OAuth client credentials for the app. Do not put a Google client secret or Supabase service-role key in the APK. Until those credentials and redirect settings are configured and the callback flow is implemented and tested, Google sign-in must not be advertised as working.

## Cloud sync now wired in the Android app
The app schedules a six-hour network-constrained WorkManager sync and also syncs after account restoration. It uploads paginated listening history with idempotency keys, liked tracks, user-created local playlist metadata and ordered tracks, and a stable device session. It checks `cloud_sync_enabled`, hashes local track identity from metadata, filters local artwork file URLs, and invokes `kord-smart-profile` after successful uploads. Audio bytes and local filesystem paths are not uploaded.

## Data sync status (2026-12-14)
- Cloud-to-device merge for saved Kord catalog tracks: remote `saved_tracks` rows are inserted/marked liked in Room. Local audio bytes are never downloaded.
- Cloud-to-device playlist restore: remote user-created playlists and ordered Kord catalog tracks are merged into Room. Local-file playlist entries are skipped because their content URIs and audio files are device-specific.
- Kord catalog unlike changes are propagated as remote deletes after that account has completed its first cloud-likes restore on the device. The per-account initialization guard prevents a fresh device with an empty local library from wiping cloud likes before downloading them.
- Playlist metadata is refreshed from cloud on subsequent syncs; the playlist track list is replaced atomically from the remote ordered rows.
- Local playlist deletion is persisted in the existing DataStore deletion queue before the Room row is removed. The next authenticated sync sets a durable `deleted_at` tombstone on the cloud playlist by `client_playlist_key`, then clears only the successfully processed local-playlist queue entries. Each device applies remote tombstones before uploading its local playlists, so stale offline copies cannot resurrect a deleted playlist. The existing YouTube browse-ID deletion queue is left intact.
- Local listening-history uploads now use a per-account SQLite event-ID cursor. Each batch advances the cursor only after Supabase accepts it, so successful syncs no longer rescan the entire local history.
- Cloud Kord-catalog history is now pulled incrementally into Room on other devices. Imported rows carry the remote event UUID under a unique index and are excluded from re-upload; the pull cursor uses the remote timestamp/UUID pair, and events created by the current device are not duplicated.
- Local-file history is intentionally not replayed as playable audio on another device. Its metadata and local content URI cannot recreate the original file; local-file entries remain on their source device.

## Data sync still to complete
The Kord catalog, saved tracks, user playlists and playable catalog history now sync in both directions. Remaining boundaries:
- Local-file history and playlist entries are device-specific and cannot recreate audio files on another device.
- Playlist metadata edited offline on multiple devices still uses last-sync-wins; deletion uses delete-wins tombstones.
- Spotify and YouTube Music credentials must remain in their own provider integrations, not in Kord profile rows.

## Smart recommendations / DJ
The `kord-smart-profile` Edge Function is deployed with JWT verification. It derives weighted artist and genre preferences from listening events, respects learning/proactive settings, and stores rediscovery suggestions for tracks absent from the last 45 days. The Android HomeViewModel now triggers account sync/profile refresh and fetches active rediscovery rows; Home displays a Kord Smart shelf, and selecting a Kord catalog recommendation starts that track. Kord already contains local play-count/history and DJ transition infrastructure. Explore already gates Spotify Global Top 50 and YouTube Music trending shelves behind their respective linked accounts. A Kord-wide global ranking still needs privacy-preserving aggregation across enough opted-in Kord listeners; catalog recommendations and automatic new-release discovery need provider/catalog access. Never invent global trend rankings from private listening history.

## Latest Android cloud-sync implementation
The latest branch changes add cloud playlist restore, guarded unlike propagation, durable delete-wins playlist tombstones, incremental two-way Kord-catalog history sync, and a visible cloud Kord Smart rediscovery shelf. GitHub Actions is rebuilding the latest branch commits; do not distribute an APK until the newest workflow and post-build tests finish. No real-device validation has been completed for cross-device playlist playback or conflict handling.

## Release verification
A successful Gradle task step is not the same as a completed workflow or a tested APK. Before distribution, wait for the workflow artifact upload, download it, install it on a real Android device, and test sign-up, sign-in, refresh, offline launch, local playback, account switching and sync conflict handling.
