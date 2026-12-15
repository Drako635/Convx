import { createClient } from "jsr:@supabase/supabase-js@2";

const corsHeaders = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
};
const json = (body: unknown, status = 200) =>
  new Response(JSON.stringify(body), {
    status,
    headers: { ...corsHeaders, "Content-Type": "application/json", "Cache-Control": "no-store" },
  });

Deno.serve(async (req: Request) => {
  if (req.method === "OPTIONS") return new Response("ok", { headers: corsHeaders });
  if (req.method !== "POST") return json({ error: "method_not_allowed" }, 405);

  const authorization = req.headers.get("Authorization");
  if (!authorization?.startsWith("Bearer ")) return json({ error: "unauthorized" }, 401);

  const supabaseUrl = Deno.env.get("SUPABASE_URL");
  const supabaseKey = Deno.env.get("SUPABASE_ANON_KEY") ?? Deno.env.get("SUPABASE_PUBLISHABLE_KEY");
  if (!supabaseUrl || !supabaseKey) return json({ error: "server_not_configured" }, 500);

  const supabase = createClient(supabaseUrl, supabaseKey, {
    global: { headers: { Authorization: authorization } },
    auth: { persistSession: false, autoRefreshToken: false },
  });
  const { data: auth, error: authError } = await supabase.auth.getUser();
  if (authError || !auth.user) return json({ error: "unauthorized" }, 401);

  let payload: { system_prompt?: unknown; user_prompt?: unknown };
  try { payload = await req.json(); } catch { return json({ error: "invalid_json" }, 400); }
  const system = typeof payload.system_prompt === "string" ? payload.system_prompt.trim() : "";
  const user = typeof payload.user_prompt === "string" ? payload.user_prompt.trim() : "";
  if (!system || !user || system.length > 16000 || user.length > 24000) {
    return json({ error: "invalid_prompt" }, 400);
  }

  const messages = [
    { role: "system", content: system },
    { role: "user", content: user },
  ];
  const groqKey = Deno.env.get("GROQ_API_KEY");
  const geminiKey = Deno.env.get("GEMINI_API_KEY");
  const providers = [
    groqKey ? {
      name: "Groq",
      url: "https://api.groq.com/openai/v1/chat/completions",
      key: groqKey,
      model: "openai/gpt-oss-120b",
    } : null,
    geminiKey ? {
      name: "Gemini",
      url: "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions",
      key: geminiKey,
      model: "gemini-3.8-flash",
    } : null,
  ].filter(Boolean) as { name: string; url: string; key: string; model: string }[];

  if (!providers.length) return json({ error: "ai_provider_secrets_missing" }, 503);

  const errors: string[] = [];
  for (const provider of providers) {
    try {
      const response = await fetch(provider.url, {
        method: "POST",
        headers: {
          "Authorization": `Bearer ${provider.key}`,
          "Content-Type": "application/json",
        },
        body: JSON.stringify({
          model: provider.model,
          messages,
          temperature: 0.7,
          max_tokens: 1400,
        }),
        signal: AbortSignal.timeout(45000),
      });
      const body = await response.json().catch(() => ({}));
      if (!response.ok) {
        errors.push(`${provider.name}: HTTP ${response.status}`);
        continue;
      }
      const content = body?.choices?.[0]?.message?.content;
      if (typeof content !== "string" || !content.trim()) {
        errors.push(`${provider.name}: empty_response`);
        continue;
      }
      return json({ ok: true, provider: provider.name, model: provider.model, text: content.trim() });
    } catch (error) {
      errors.push(`${provider.name}: ${error instanceof Error ? error.message : "request_failed"}`);
    }
  }
  return json({ error: "all_ai_providers_failed", details: errors }, 502);
});