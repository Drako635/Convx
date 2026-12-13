-- Kord Smart security hardening
-- Applied to Supabase project xpmrcrokunjyeellcmmq on 2026-12-13.
-- Keep this migration in source control so fresh environments get the same policy state.

create or replace function public.set_updated_at()
returns trigger
language plpgsql
set search_path = ''
as $$
begin
  new.updated_at := pg_catalog.now();
  return new;
end;
$$;

revoke execute on function public.handle_new_kord_user() from public, anon, authenticated;

do $$
declare
  t text;
  owner_col text;
begin
  foreach t in array array[
    'profiles','user_preferences','listening_events','saved_tracks',
    'kord_playlists','kord_playlist_tracks','ai_profile_snapshots',
    'ai_recommendations','connected_services','device_sessions'
  ] loop
    owner_col := case when t = 'profiles' then 'id' else 'user_id' end;
    execute format('drop policy if exists %I on public.%I', t || '_select_own', t);
    execute format(
      'create policy %I on public.%I for select to authenticated using ((select auth.uid()) = %I)',
      t || '_select_own', t, owner_col
    );
    execute format('drop policy if exists %I on public.%I', t || '_insert_own', t);
    execute format(
      'create policy %I on public.%I for insert to authenticated with check ((select auth.uid()) = %I)',
      t || '_insert_own', t, owner_col
    );
    execute format('drop policy if exists %I on public.%I', t || '_update_own', t);
    execute format(
      'create policy %I on public.%I for update to authenticated using ((select auth.uid()) = %I) with check ((select auth.uid()) = %I)',
      t || '_update_own', t, owner_col, owner_col
    );
    execute format('drop policy if exists %I on public.%I', t || '_delete_own', t);
    execute format(
      'create policy %I on public.%I for delete to authenticated using ((select auth.uid()) = %I)',
      t || '_delete_own', t, owner_col
    );
  end loop;
end $$;
