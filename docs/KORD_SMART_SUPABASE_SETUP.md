# Kord Smart — Supabase setup and implementation plan

## Current status

This branch adds the first Supabase database migration for Kord Smart. It does **not** yet connect the Android app to a live Supabase project, create working sign-in screens, or enable cloud sync. Those require a project URL and the Supabase publishable/anon key, plus app-side integration and device testing.

The existing app already contains local Room history/library data, audio analysis, DJ/playlist AI helpers, and an AI provider client. Kord Smart should build on those capabilities rather than replace them or upload local audio files.

## Supabase project setup

1. Create a project at https://supabase.com/dashboard.
2. Choose a strong database password and keep it private.
3. In the project's SQL Editor, run `supabase/migrations/202612130001_kord_smart_foundation.sql`.
4. In Project Settings → API, copy the Project URL and the publishable key (or legacy anon key).
5. Provide those two public client values for the Android build configuration. Do **not** provide the `service_role` key; it must never be embedded in an APK or shared in chat.
6. Configure Google as an Auth provider in Supabase only when the OAuth client IDs and redirect/deep-link settings are ready.

## Data model

- `profiles`: Kord identity and public profile fields.
- `user_preferences`: cloud sync, learning and proactive-assistant consent.
- `listening_events`: play, skip and completion signals used to learn taste.
- `saved_tracks`: likes and saved tracks.
- Kord playlists are stored only in the device's Room database; playlist names, artwork and track lists are not cloud-synced.
- `ai_profile_snapshots`: compact taste profile, top artists and genres.
- `ai_recommendations`: discoveries, rediscoveries, playlist ideas and smart tips.
- `connected_services`: connection metadata only; no Spotify/Google refresh tokens.
- `device_sessions`: device labels and last-seen timestamps.

Every user-owned table has Row Level Security policies scoped to `auth.uid()`. The migration deliberately does not create public access to private listening data.

## Privacy and sync rules

- Local audio files and downloaded media are **not** uploaded to Supabase.
- Listening history and taste learning are controlled by `learning_enabled`.
- Proactive notifications/suggestions are controlled by `proactive_enabled`.
- Cloud sync can be disabled with `cloud_sync_enabled`; this does not enable playlist sync.
- Imported Spotify, YouTube Music and Apple Music playlists are created locally in Kord and are not automatically copied back to a provider or to Supabase.
- Spotify and YouTube Music credentials are never stored in these tables. Their OAuth flows must remain separate and revocable.
- Never put a Supabase `service_role` secret or an AI provider secret in the Android app. Any privileged AI calls must go through a protected server/Edge Function with rate limits and user authorization.
- Provide export and account deletion flows before public launch.

## Implementation phases

1. **Foundation and auth:** Supabase client configuration, email/password sign-up and sign-in, Google OAuth, secure session persistence, mandatory Kord account gate, sign-out and account deletion.
2. **Cloud sync:** sync profile, preferences, likes and listening history only. Kord playlists remain device-local and must be imported again on another installation/device.
3. **Kord Intelligence:** derive a taste profile from opted-in listening events; start with transparent, on-device ranking and explainable recommendations.
4. **Smart Discover and Memory:** personalized discovery, rediscovery, listening summaries and evolving taste history.
5. **Kord DJ and Assistant:** smart queue, transitions, playlist creation/modification and natural-language control. Reuse the app's existing audio and AI components.
6. **Proactive intelligence:** background analysis using WorkManager with conservative battery/network constraints, quiet hours, notification controls and a strict opt-in. Generate suggestions; never alter/delete library items or start playback without user permission.
7. **Validation:** RLS tests, auth/session tests, offline and conflict tests, privacy checks, Android 16 device testing and debug APK CI.

## Important implementation boundary

The Android client may contain only the Supabase project URL and publishable/anon key. All table access must rely on authenticated user JWTs and RLS. Service-role keys, provider secrets and privileged recommendation logic belong on a server, never in the APK.

## Playlist storage policy

Kord playlist rows are not part of cloud sync. The legacy `kord_playlists` and `kord_playlist_tracks` tables are emptied and access is revoked for client roles. Playlist imports continue to write to the local Room database only. A playlist will appear on a device only after the user imports it there.
