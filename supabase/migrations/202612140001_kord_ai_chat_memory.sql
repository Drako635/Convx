-- Persistent, per-account Kord AI chat history.
-- Messages are metadata only; RLS prevents users from reading another account's chat.
create table if not exists public.ai_chat_messages (
  user_id uuid not null references auth.users(id) on delete cascade,
  client_message_id text not null,
  role text not null check (role in ('user', 'assistant')),
  content text not null,
  created_at timestamptz not null default now(),
  primary key (user_id, client_message_id)
);

create index if not exists ai_chat_messages_user_created_idx
  on public.ai_chat_messages(user_id, created_at desc);

alter table public.ai_chat_messages enable row level security;

drop policy if exists ai_chat_messages_select_own on public.ai_chat_messages;
create policy ai_chat_messages_select_own on public.ai_chat_messages
  for select to authenticated using (auth.uid() = user_id);

drop policy if exists ai_chat_messages_insert_own on public.ai_chat_messages;
create policy ai_chat_messages_insert_own on public.ai_chat_messages
  for insert to authenticated with check (auth.uid() = user_id);

drop policy if exists ai_chat_messages_delete_own on public.ai_chat_messages;
create policy ai_chat_messages_delete_own on public.ai_chat_messages
  for delete to authenticated using (auth.uid() = user_id);
