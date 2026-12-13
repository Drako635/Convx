# Google sign-in for Kord

The Android app now implements Supabase OAuth PKCE using this redirect URI:

`com.convx.music://auth/callback`

## One-time setup required by the project owner

1. In Google Cloud Console, create an OAuth 2.0 Client ID of type **Web application**.
2. In the OAuth client, add this authorized redirect URI exactly:
   `https://xpmrcrokunjyeellcmmq.supabase.co/auth/v1/callback`
3. In Supabase Dashboard → Authentication → Providers → Google, enable Google and paste the Google Web Client ID and Client Secret.
4. In Supabase Dashboard → Authentication → URL Configuration → Redirect URLs, add:
   `com.convx.music://auth/callback`
5. Save the provider configuration.

Do not put the Google Client Secret or Supabase service-role key in the Android app or in GitHub. The app only uses the public Supabase publishable key and the user's PKCE authorization code.

## Kord Smart cloud sync

The Android app schedules sync while the user is signed in and a network is available. It uploads listening metadata, liked tracks, user-created local playlist metadata/tracks, and a device session. It does not upload audio files or local filesystem paths. The user's `cloud_sync_enabled` preference is checked before upload.

The backend Edge Function `kord-smart-profile` requires a valid Supabase JWT. It calculates a weighted artist taste profile and rediscovery recommendations from uploaded listening events. It respects `learning_enabled` and `proactive_enabled`. It does not generate worldwide charts; Spotify/YouTube Music catalog and trend access requires separate provider account/API configuration.

## Remaining verification

- Finish a clean Android build and resolve any Kotlin compile errors.
- Configure the Google provider above, then test the browser round-trip on a physical Android device.
- Test sign-up, sign-in, token refresh, sign-out, offline launch, multi-device conflict behavior, and actual cloud rows.
- Add remote-to-local merge/deletion semantics for favorites and playlists before calling sync fully bidirectional.
