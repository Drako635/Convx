-- Allow signed-in Kord accounts to sync their own chat messages.
-- Row-level security remains enabled and limits access to auth.uid() = user_id.
grant select, insert, delete on table public.ai_chat_messages to authenticated;
