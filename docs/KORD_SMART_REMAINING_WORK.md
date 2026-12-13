# Kord Smart — remaining integration checklist

## Supabase security hardening
The security hardening migration is tracked in `supabase/migrations/202612130002_kord_security_hardening.sql`.
It revokes direct execution of the auth-user trigger function, pins the timestamp trigger search path, and wraps `auth.uid()` in scalar subqueries in the ownership policies. The live project was checked after applying it: the Supabase security issue report returned no findings.

## Current Android account state
The Android app currently has mandatory Kord email/password sign-up and sign-in, encrypted persisted sessions, refresh, logout repository support, and initial profile/preferences creation. Local audio files remain on-device.

## Google sign-in — provider configuration required
Google OAuth is not interchangeable with a Google session used by YouTube Music. To enable Kord Google sign-in, configure Google as an Auth provider in the Supabase dashboard and register the Android redirect URI / OAuth client credentials for the app. Do not put a Google client secret or Supabase service-role key in the APK. Until those credentials and redirect settings are configured and the callback flow is implemented and tested, Google sign-in must not be advertised as working.

## Data sync still to wire into app events
The database has user-scoped tables for playlists, playlist tracks, saved tracks, listening events, device sessions, AI profile snapshots and recommendations. They all have RLS enabled. These tables being present does not mean the Android app already syncs them. Required app work:
- observe Room playlist/favourite/history mutations and enqueue idempotent upserts/deletes;
- persist a per-account sync cursor and retry offline work with WorkManager;
- reconcile remote playlist order and local edits without overwriting newer changes;
- never upload local audio bytes or private file paths;
- keep Spotify and YouTube Music OAuth tokens in their own provider integrations, not in Kord profile rows.

## Smart recommendations / DJ
Kord already contains local play-count/history and DJ transition infrastructure. A user-specific taste model should be derived from explicit music interactions (plays, skips, likes, repeats), with learning/proactive settings respected. Recommendations need a catalog source for tracks not in the local library; Spotify/YouTube trend feeds require provider API access and must remain hidden until connected. Never invent global trend rankings from a user's private history.

## Release verification
A successful Gradle task step is not the same as a completed workflow or a tested APK. Before distribution, wait for the workflow artifact upload, download it, install it on a real Android device, and test sign-up, sign-in, refresh, offline launch, local playback, account switching and sync conflict handling.
