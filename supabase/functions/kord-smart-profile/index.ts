import { createClient } from "jsr:@supabase/supabase-js@2";

type ListenEvent = {
  track_key: string;
  title: string | null;
  artist: string | null;
  album: string | null;
  genre: string | null;
  source: string;
  duration_ms: number | null;
  listened_ms: number;
  completed: boolean;
  skipped: boolean;
  played_at: string;
};

const json = (body: unknown, status = 200) =>
  new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json", "Cache-Control": "no-store" },
  });

Deno.serve(async (req: Request) => {
  if (req.method !== "POST") return json({ error: "method_not_allowed" }, 405);
  const authorization = req.headers.get("Authorization");
  if (!authorization?.startsWith("Bearer ")) return json({ error: "unauthorized" }, 401);

  const url = Deno.env.get("SUPABASE_URL");
  const anonKey = Deno.env.get("SUPABASE_ANON_KEY") ?? Deno.env.get("SUPABASE_PUBLISHABLE_KEY");
  if (!url || !anonKey) return json({ error: "server_not_configured" }, 500);

  const supabase = createClient(url, anonKey, {
    global: { headers: { Authorization: authorization } },
    auth: { persistSession: false, autoRefreshToken: false },
  });
  const { data: auth, error: authError } = await supabase.auth.getUser();
  if (authError || !auth.user) return json({ error: "unauthorized" }, 401);
  const userId = auth.user.id;

  const { data: preferences, error: preferenceError } = await supabase
    .from("user_preferences")
    .select("learning_enabled, proactive_enabled, cloud_sync_enabled")
    .eq("user_id", userId)
    .maybeSingle();
  if (preferenceError) return json({ error: "preferences_unavailable" }, 503);
  if (preferences?.learning_enabled === false || preferences?.cloud_sync_enabled === false) {
    return json({ ok: true, skipped: true, reason: "learning_or_sync_disabled" });
  }

  const rows: ListenEvent[] = [];
  for (let offset = 0; offset < 10000; offset += 1000) {
    const { data: page, error: pageError } = await supabase
      .from("listening_events")
      .select("track_key,title,artist,album,genre,source,duration_ms,listened_ms,completed,skipped,played_at")
      .eq("user_id", userId)
      .order("played_at", { ascending: false })
      .range(offset, offset + 999);
    if (pageError) return json({ error: "history_unavailable" }, 503);
    rows.push(...((page ?? []) as ListenEvent[]));
    if (!page || page.length < 1000) break;
  }
  const { data: likedTracks, error: likesError } = await supabase
    .from("saved_tracks")
    .select("track_key,title,artist,album,source")
    .eq("user_id", userId);
  if (likesError) return json({ error: "likes_unavailable" }, 503);

  if (rows.length === 0 && (!likedTracks || likedTracks.length === 0)) {
    return json({ ok: true, analyzed_events: 0, liked_tracks: 0, recommendations: 0, message: "not_enough_history" });
  }

  const artistScores = new Map<string, { score: number; plays: number; likes: number; skips: number }>();
  const rejectedTrackStats = new Map<string, { title: string; artist: string; skips: number; plays: number }>();
  const genreScores = new Map<string, { score: number; plays: number }>();
  const recentCutoff = Date.now() - 45 * 24 * 60 * 60 * 1000;
  const oldCutoff = Date.now() - 365 * 24 * 60 * 60 * 1000;
  const halfLifeMs = 120 * 24 * 60 * 60 * 1000;
  const recentTracks = new Set<string>();
  const rediscovery = new Map<string, { title: string; artist: string; album: string | null; score: number; lastPlayed: number }>();

  for (const event of rows) {
    const playedAt = Date.parse(event.played_at);
    const listened = Math.max(0, event.listened_ms || 0);
    const duration = Math.max(0, event.duration_ms || 0);
    const completion = duration > 0 ? Math.min(1, listened / duration) : (event.completed ? 1 : 0.5);
    const ageMs = Math.max(0, Date.now() - playedAt);
    const recencyWeight = Math.pow(0.5, ageMs / halfLifeMs);
    // A quick skip is negative feedback, not a tiny positive listen.
    const engagement = event.skipped
      ? (completion < 0.35 ? -1.25 : 0.15)
      : (event.completed ? 1.35 : 0.35 + completion);
    const score = Math.max(0.25, listened / 60000) * engagement * recencyWeight;
    const artist = (event.artist ?? "").trim();
    const quickSkip = event.skipped && completion < 0.35;
    if (event.track_key && event.title && artist) {
      const feedback = rejectedTrackStats.get(event.track_key) ?? { title: event.title, artist, skips: 0, plays: 0 };
      feedback.plays += 1;
      if (quickSkip) feedback.skips += 1;
      rejectedTrackStats.set(event.track_key, feedback);
    }
    if (artist) {
      const current = artistScores.get(artist) ?? { score: 0, plays: 0, likes: 0, skips: 0 };
      current.score += score;
      current.plays += 1;
      if (quickSkip) current.skips += 1;
      artistScores.set(artist, current);
    }
    const genre = (event.genre ?? "").trim();
    if (genre) {
      const current = genreScores.get(genre) ?? { score: 0, plays: 0 };
      current.score += score;
      current.plays += 1;
      genreScores.set(genre, current);
    }
    if (playedAt >= recentCutoff) recentTracks.add(event.track_key);
    if (playedAt < recentCutoff && playedAt >= oldCutoff && !event.skipped &&
        event.title && artist && !recentTracks.has(event.track_key)) {
      const current = rediscovery.get(event.track_key) ?? {
        title: event.title, artist, album: event.album, score: 0, lastPlayed: playedAt,
      };
      current.score += Math.max(1, score);
      current.lastPlayed = Math.max(current.lastPlayed, playedAt);
      rediscovery.set(event.track_key, current);
    }
  }
  for (const key of recentTracks) rediscovery.delete(key);

  // A deliberate like is a stronger preference signal than an ordinary play.
  for (const track of likedTracks ?? []) {
    const artist = (track.artist ?? "").trim();
    if (!artist) continue;
    const current = artistScores.get(artist) ?? { score: 0, plays: 0, likes: 0, skips: 0 };
    current.score += 8;
    current.likes += 1;
    artistScores.set(artist, current);
  }

  const topArtists = [...artistScores.entries()]
    .sort((a, b) => b[1].score - a[1].score)
    .slice(0, 20)
    .map(([name, value]) => ({
      name, score: Math.round(value.score * 100) / 100, plays: value.plays, likes: value.likes,
    }));
  const topGenres = [...genreScores.entries()]
    .sort((a, b) => b[1].score - a[1].score)
    .slice(0, 20)
    .map(([name, value]) => ({ name, score: Math.round(value.score * 100) / 100, plays: value.plays }));
  // Repeated quick skips are a stronger rejection signal than a single skipped track.
  const rejectedArtists = [...artistScores.entries()]
    .filter(([, value]) => value.skips >= 2 && value.skips / Math.max(1, value.plays) >= 0.55 && value.likes === 0)
    .sort((a, b) => (b[1].skips / b[1].plays) - (a[1].skips / a[1].plays))
    .slice(0, 20)
    .map(([name, value]) => ({ name, skips: value.skips, plays: value.plays }));
  const rejectedTracks = [...rejectedTrackStats.entries()]
    .filter(([, value]) => value.skips >= 2 && value.skips / Math.max(1, value.plays) >= 0.65)
    .sort((a, b) => (b[1].skips / b[1].plays) - (a[1].skips / a[1].plays))
    .slice(0, 30)
    .map(([track_key, value]) => ({ track_key, title: value.title, artist: value.artist, skips: value.skips, plays: value.plays }));

  const tasteProfile = {
    version: 2,
    analyzed_events: rows.length,
    generated_at: new Date().toISOString(),
    top_artists: topArtists.slice(0, 10),
    top_genres: topGenres.slice(0, 10),
    rejected_artists: rejectedArtists,
    rejected_tracks: rejectedTracks,
    signals: {
      completed_plays: rows.filter((e) => e.completed).length,
      skips: rows.filter((e) => e.skipped).length,
      liked_tracks: likedTracks?.length ?? 0,
      recency_half_life_days: 120,
      sources: [...new Set(rows.map((e) => e.source))],
    },
  };
  const { error: profileError } = await supabase.from("ai_profile_snapshots").upsert({
    user_id: userId, taste_profile: tasteProfile, top_artists: topArtists, top_genres: topGenres,
    updated_at: new Date().toISOString(),
  }, { onConflict: "user_id" });
  if (profileError) return json({ error: "profile_save_failed" }, 503);

  let recommendationCount = 0;
  if (preferences?.proactive_enabled !== false) {
    const candidates = [...rediscovery.entries()].sort((a, b) => b[1].score - a[1].score).slice(0, 10);
    const { error: clearError } = await supabase.from("ai_recommendations").delete()
      .eq("user_id", userId).eq("kind", "rediscovery").is("acted_at", null).is("dismissed_at", null);
    if (clearError) return json({ error: "recommendations_refresh_failed" }, 503);
    if (candidates.length > 0) {
      const now = new Date();
      const expires = new Date(now.getTime() + 7 * 24 * 60 * 60 * 1000);
      const payload = candidates.map(([trackKey, track]) => ({
        user_id: userId,
        kind: "rediscovery",
        reason: "La escuchaste antes y hace más de 45 días que no aparece en tu historial.",
        payload: {
          track_key: trackKey, title: track.title, artist: track.artist, album: track.album,
          last_played_at: new Date(track.lastPlayed).toISOString(),
        },
        created_at: now.toISOString(),
        expires_at: expires.toISOString(),
      }));
      const { error: insertError } = await supabase.from("ai_recommendations").insert(payload);
      if (insertError) return json({ error: "recommendations_save_failed" }, 503);
      recommendationCount = payload.length;
    }
  }
  return json({
    ok: true, analyzed_events: rows.length, top_artists: topArtists.length,
    recommendations: recommendationCount, proactive_enabled: preferences?.proactive_enabled !== false,
  });
});
