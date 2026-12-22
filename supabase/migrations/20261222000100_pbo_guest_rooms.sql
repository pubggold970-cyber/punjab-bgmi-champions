create table if not exists public.pbo_guest_rooms (
  id uuid primary key default gen_random_uuid(),
  room_name text not null unique,
  invite_hash text not null unique,
  host_token_hash text not null,
  created_at timestamptz not null default now(),
  expires_at timestamptz not null,
  revoked_at timestamptz
);

create index if not exists pbo_guest_rooms_active_expiry_idx
  on public.pbo_guest_rooms (expires_at)
  where revoked_at is null;

alter table public.pbo_guest_rooms enable row level security;
revoke all on table public.pbo_guest_rooms from anon, authenticated, public;
