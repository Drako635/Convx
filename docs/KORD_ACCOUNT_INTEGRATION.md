# Kord account integration

The Android app now has a Kord-owned email/password account gate backed by Supabase Auth.

## Supabase configuration

- Project URL: `https://xpmrcrokunjyeellcmmq.supabase.co`
- Android uses the project's publishable key. A `service_role` key must never be placed in the APK.
- Email/password sign-up and sign-in use Supabase Auth endpoints.
- If email confirmation is enabled, users confirm the email before signing in.
- On successful authentication, the app creates the user's `profiles` and `user_preferences` rows with conflict-ignore semantics so later logins do not overwrite saved preferences.
- Refresh tokens are encrypted at rest using an AES-GCM key held by Android Keystore.

## User experience

- A Kord account is required before entering the main app.
- The Kord account is separate from Spotify and YouTube Music provider sessions.
- Local audio files remain on the device and are not uploaded by account creation.
- If the user has no Kord account yet, they can create one with email and password.

## Not included in this first integration

- Google OAuth: requires enabling Google as a Supabase Auth provider and configuring the Google OAuth client and redirect URL.
- Full cloud synchronization of playlists, likes, listening history, queues, and device sessions.
- Smart learning/event upload and proactive background recommendations.

Those features should be connected incrementally after the first account flow builds and is tested on a device.
