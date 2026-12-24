-- B185 / M27: a key can be limited to named groups of routes. An empty list keeps today's behaviour (everything the key's
-- read-only role allows). With groups named, a request to any other route is refused with 403 before it is counted.
-- The groups are fixed here so a typo cannot silently give a key no access or all access.

alter table api_key add column scopes text[] not null default '{}'
  check (scopes <@ array['students','attendance','fees','academics','staff','visitors','activities','transport','notices']::text[]);

create function api_key_set_scopes(p_id uuid, p_scopes text[]) returns boolean
  language plpgsql security definer set search_path = public as $$
declare t uuid := app_current_tenant();
begin
  if t is null then raise exception 'no school selected' using errcode = 'check_violation'; end if;
  update api_key set scopes = (select coalesce(array_agg(distinct s order by s), '{}') from unnest(p_scopes) s)
   where tenant_id = t and id = p_id and revoked_at is null;
  return found;
end $$;
revoke all on function api_key_set_scopes(uuid, text[]) from public;
grant execute on function api_key_set_scopes(uuid, text[]) to schoomano_app;

-- For the sign-in filter, which runs before any school is chosen: the groups a live key is limited to (empty: no limit).
create function api_key_scopes(p_hash bytea, p_now timestamptz) returns text[]
  language sql stable security definer set search_path = public as $$
  select coalesce((select scopes from api_key where token_hash = p_hash and revoked_at is null and expires_at > p_now), '{}');
$$;
revoke all on function api_key_scopes(bytea, timestamptz) from public;
grant execute on function api_key_scopes(bytea, timestamptz) to schoomano_app;
