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
- Added a first cloud-to-device merge for saved tracks from the Kord catalog: the Android sync now reads the user's remote `saved_tracks` rows and inserts/marks those tracks as liked in Room. This is intentionally limited to non-local Kord tracks; it does not download audio files.
- Local-file likes cannot be restored on another phone because their content URIs and audio files are device-specific.

## Data sync still to complete
Current sync is primarily local-to-cloud. Still required for full multi-device parity:
- download and merge remote likes and playlists into Room without creating broken local-file entries;
- propagate unlike/delete actions and playlist renames/deletions with conflict-safe tombstones;
- persist per-account cursors instead of rescanning local history on every run;
- keep Spotify and YouTube Music OAuth tokens in their own provider integrations, not in Kord profile rows.

## Smart recommendations / DJ
The `kord-smart-profile` Edge Function is deployed with JWT verification. It derives weighted artist and genre preferences from listening events, respects learning/proactive settings, and stores rediscovery suggestions for tracks absent from the last 45 days. Kord already contains local play-count/history and DJ transition infrastructure. Catalog recommendations, global Spotify/YouTube trends, and automatic new-release discovery still require provider/catalog API access; never invent global trend rankings from private listening history.

## Release verification
A successful Gradle task step is not the same as a completed workflow or a tested APK. Before distribution, wait for the workflow artifact upload, download it, install it on a real Android device, and test sign-up, sign-in, refresh, offline launch, local playback, account switching and sync conflict handling.
