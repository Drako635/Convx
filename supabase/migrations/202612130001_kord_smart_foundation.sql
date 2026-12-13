-- Kord Smart / Supabase foundation
-- Apply with Supabase SQL Editor or Supabase CLI migrations.
-- All user-owned rows are protected by RLS. Never put a service_role key in the Android app.

create extension if not exists pgcrypto;

create or replace function public.set_updated_at()
returns trigger language plpgsql as $$
begin
  new.updated_at = timezone('utc', now());
  return new;
end;
$$;

create table if not exists public.profiles (
  id uuid primary key references auth.users(id) on delete cascade,
  username text unique,
  display_name text,
  avatar_url text,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now()
);

create table if not exists public.user_preferences (
  user_id uuid primary key references auth.users(id) on delete cascade,
  learning_enabled boolean not null default true,
  proactive_enabled boolean not null default true,
  cloud_sync_enabled boolean not null default true,
  preferred_language text,
  preferences jsonb not null default '{}'::jsonb,
  updated_at timestamptz not null default now()
);

create table if not exists public.listening_events (
  id uuid primary key default gen_random_uuid(),
  user_id uuid not null references auth.users(id) on delete cascade,
  track_key text not null,
  title text,
  artist text,
  album text,
  source text not null default 'local',
  duration_ms integer,
  listened_ms integer not null default 0,
  completed boolean not null default false,
  skipped boolean not null default false,
  played_at timestamptz not null default now(),
  context jsonb not null default '{}'::jsonb,
  constraint listening_events_source_check check (source in ('local','kord','spotify','youtube_music','other')),
  constraint listening_events_duration_check check (duration_ms is null or duration_ms >= 0),
  constraint listening_events_listened_check check (listened_ms >= 0)
);

create index if not exists listening_events_user_played_idx
  on public.listening_events(user_id, played_at desc);
create index if not exists listening_events_user_track_idx
  on public.listening_events(user_id, track_key);

create table if not exists public.saved_tracks (
  user_id uuid not null references auth.users(id) on delete cascade,
  track_key text not null,
  title text,
  artist text,
  album text,
  source text not null default 'local',
  artwork_url text,
  saved_at timestamptz not null default now(),
  primary key (user_id, track_key)
);

create table if not exists public.kord_playlists (
  id uuid primary key default gen_random_uuid(),
  user_id uuid not null references auth.users(id) on delete cascade,
  name text not null,
  description text,
  artwork_url text,
  is_smart boolean not null default false,
  smart_rule jsonb,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now()
);
create index if not exists kord_playlists_user_updated_idx
  on public.kord_playlists(user_id, updated_at desc);

create table if not exists public.kord_playlist_tracks (
  playlist_id uuid not null references public.kord_playlists(id) on delete cascade,
  user_id uuid not null references auth.users(id) on delete cascade,
  track_key text not null,
  title text,
  artist text,
  album text,
  source text not null default 'local',
  position integer not null,
  added_at timestamptz not null default now(),
  primary key (playlist_id, track_key),
  constraint kord_playlist_tracks_position_check check (position >= 0)
);
create index if not exists kord_playlist_tracks_order_idx
  on public.kord_playlist_tracks(playlist_id, position);

create table if not exists public.ai_profile_snapshots (
  user_id uuid primary key references auth.users(id) on delete cascade,
  taste_profile jsonb not null default '{}'::jsonb,
  top_artists jsonb not null default '[]'::jsonb,
  top_genres jsonb not null default '[]'::jsonb,
  updated_at timestamptz not null default now()
);

create table if not exists public.ai_recommendations (
  id uuid primary key default gen_random_uuid(),
  user_id uuid not null references auth.users(id) on delete cascade,
  kind text not null,
  payload jsonb not null,
  reason text,
  created_at timestamptz not null default now(),
  expires_at timestamptz,
  dismissed_at timestamptz,
  acted_at timestamptz,
  constraint ai_recommendations_kind_check
    check (kind in ('discover','playlist','rediscovery','release','dj_session','library_tip','automation'))
);
create index if not exists ai_recommendations_user_created_idx
  on public.ai_recommendations(user_id, created_at desc);

create table if not exists public.connected_services (
  user_id uuid not null references auth.users(id) on delete cascade,
  provider text not null,
  connected boolean not null default false,
  provider_subject text,
  connected_at timestamptz,
  updated_at timestamptz not null default now(),
  primary key (user_id, provider),
  constraint connected_services_provider_check
    check (provider in ('google','spotify','youtube_music'))
);
-- Deliberately no provider access/refresh token columns. OAuth tokens stay in secure
-- platform storage or are handled by the provider integration, never in this table.

create table if not exists public.device_sessions (
  id uuid primary key default gen_random_uuid(),
  user_id uuid not null references auth.users(id) on delete cascade,
  device_label text,
  platform text not null default 'android',
  last_seen_at timestamptz not null default now(),
  created_at timestamptz not null default now()
);
create index if not exists device_sessions_user_seen_idx
  on public.device_sessions(user_id, last_seen_at desc);

create or replace function public.handle_new_kord_user()
returns trigger language plpgsql security definer set search_path = '' as $$
begin
  insert into public.profiles (id, display_name, avatar_url)
  values (
    new.id,
    coalesce(new.raw_user_meta_data ->> 'full_name', new.raw_user_meta_data ->> 'name'),
    new.raw_user_meta_data ->> 'avatar_url'
  ) on conflict (id) do nothing;

  insert into public.user_preferences (user_id)
  values (new.id) on conflict (user_id) do nothing;

  return new;
end;
$$;

drop trigger if exists on_auth_user_created_kord on auth.users;
create trigger on_auth_user_created_kord
  after insert on auth.users
  for each row execute procedure public.handle_new_kord_user();

do $$
declare
  t text;
begin
  foreach t in array array[
    'profiles','user_preferences','listening_events','saved_tracks',
    'kord_playlists','kord_playlist_tracks','ai_profile_snapshots',
    'ai_recommendations','connected_services','device_sessions'
  ] loop
    execute format('alter table public.%I enable row level security', t);
    execute format('drop policy if exists %I on public.%I', t || '_select_own', t);
    execute format('create policy %I on public.%I for select to authenticated using (auth.uid() = %s)',
      t || '_select_own', t,
      case when t = 'profiles' then 'id' else case when t = 'user_preferences' or t = 'ai_profile_snapshots' then 'user_id' else 'user_id' end end);
    execute format('drop policy if exists %I on public.%I', t || '_insert_own', t);
    execute format('create policy %I on public.%I for insert to authenticated with check (auth.uid() = %s)',
      t || '_insert_own', t,
      case when t = 'profiles' then 'id' else 'user_id' end);
    execute format('drop policy if exists %I on public.%I', t || '_update_own', t);
    execute format('create policy %I on public.%I for update to authenticated using (auth.uid() = %s) with check (auth.uid() = %s)',
      t || '_update_own', t,
      case when t = 'profiles' then 'id' else 'user_id' end,
      case when t = 'profiles' then 'id' else 'user_id' end);
    execute format('drop policy if exists %I on public.%I', t || '_delete_own', t);
    execute format('create policy %I on public.%I for delete to authenticated using (auth.uid() = %s)',
      t || '_delete_own', t,
      case when t = 'profiles' then 'id' else 'user_id' end);
  end loop;
end $$;

drop trigger if exists profiles_updated_at on public.profiles;
create trigger profiles_updated_at before update on public.profiles
  for each row execute function public.set_updated_at();
drop trigger if exists preferences_updated_at on public.user_preferences;
create trigger preferences_updated_at before update on public.user_preferences
  for each row execute function public.set_updated_at();
drop trigger if exists playlists_updated_at on public.kord_playlists;
create trigger playlists_updated_at before update on public.kord_playlists
  for each row execute function public.set_updated_at();
drop trigger if exists ai_profile_updated_at on public.ai_profile_snapshots;
create trigger ai_profile_updated_at before update on public.ai_profile_snapshots
  for each row execute function public.set_updated_at();
