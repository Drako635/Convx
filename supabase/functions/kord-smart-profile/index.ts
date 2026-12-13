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
  if (rows.length === 0) {
    return json({ ok: true, analyzed_events: 0, recommendations: 0, message: "not_enough_history" });
  }

  const artistScores = new Map<string, { score: number; plays: number }>();
  const genreScores = new Map<string, { score: number; plays: number }>();
  const recentCutoff = Date.now() - 45 * 24 * 60 * 60 * 1000;
  const oldCutoff = Date.now() - 365 * 24 * 60 * 60 * 1000;
  const recentTracks = new Set<string>();
  const rediscovery = new Map<string, { title: string; artist: string; album: string | null; score: number; lastPlayed: number }>();

  for (const event of rows) {
    const playedAt = Date.parse(event.played_at);
    const listened = Math.max(0, event.listened_ms || 0);
    const duration = Math.max(0, event.duration_ms || 0);
    const completion = duration > 0 ? Math.min(1, listened / duration) : (event.completed ? 1 : 0.5);
    const score = (listened / 60000) * (event.skipped ? 0.15 : 1) * (0.5 + completion * 0.5);
    const artist = (event.artist ?? "").trim();
    if (artist) {
      const current = artistScores.get(artist) ?? { score: 0, plays: 0 };
      current.score += score;
      current.plays += 1;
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

  const topArtists = [...artistScores.entries()]
    .sort((a, b) => b[1].score - a[1].score)
    .slice(0, 20)
    .map(([name, value]) => ({ name, score: Math.round(value.score * 100) / 100, plays: value.plays }));
  const topGenres = [...genreScores.entries()]
    .sort((a, b) => b[1].score - a[1].score)
    .slice(0, 20)
    .map(([name, value]) => ({ name, score: Math.round(value.score * 100) / 100, plays: value.plays }));
  const tasteProfile = {
    version: 1,
    analyzed_events: rows.length,
    generated_at: new Date().toISOString(),
    top_artists: topArtists.slice(0, 10),
    top_genres: topGenres.slice(0, 10),
    signals: {
      completed_plays: rows.filter((e) => e.completed).length,
      skips: rows.filter((e) => e.skipped).length,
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
