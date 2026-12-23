-- B179 / M27: a usage log and a request limit for each integration key. Every accepted request is counted in the hour it
-- arrived; a key that goes over its hourly limit gets a "too many requests" answer until the next hour, and the refused
-- requests are counted too, so an administrator can see whether a limit is too tight or a system is misbehaving. Usage
-- rows are kept for 90 days. The limit is a number the campus chooses between 10 and 100000 per hour (default 1000).

alter table api_key add column hourly_limit int not null default 1000 check (hourly_limit between 10 and 100000);

create table api_key_usage (
  tenant_id uuid not null references tenant(id),
  key_id    uuid not null,
  hour      timestamptz not null,
  requests  int not null default 0 check (requests >= 0),
  blocked   int not null default 0 check (blocked >= 0),
  primary key (key_id, hour),
  foreign key (tenant_id, key_id) references api_key(tenant_id, id)
);
alter table api_key_usage enable row level security;
alter table api_key_usage force row level security;
create policy tenant_isolation on api_key_usage using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select on api_key_usage to schoomano_app;

-- Counts one request of a live key and says whether it may go ahead. Unknown, revoked or expired keys are not counted
-- (they fail to sign in anyway) and are reported as allowed so the caller falls through to the normal 401.
create function api_key_hit(p_hash bytea, p_now timestamptz)
  returns table (allowed boolean, retry_after int)
  language plpgsql security definer set search_path = public as $$
declare k api_key%rowtype; h timestamptz := date_trunc('hour', p_now); n int;
begin
  select * into k from api_key where token_hash = p_hash and revoked_at is null and expires_at > p_now;
  if not found then return query select true, 0; return; end if;
  insert into api_key_usage (tenant_id, key_id, hour, requests) values (k.tenant_id, k.id, h, 1)
    on conflict (key_id, hour) do update set requests = api_key_usage.requests + 1
    returning requests into n;
  if n = 1 then
    delete from api_key_usage where key_id = k.id and hour < h - interval '90 days';
  end if;
  if n > k.hourly_limit then
    update api_key_usage set requests = requests - 1, blocked = blocked + 1 where key_id = k.id and hour = h;
    return query select false, greatest(1, ceil(extract(epoch from (h + interval '1 hour') - p_now))::int);
    return;
  end if;
  return query select true, 0;
end $$;
revoke all on function api_key_hit(bytea, timestamptz) from public;
grant execute on function api_key_hit(bytea, timestamptz) to schoomano_app;

create function api_key_set_limit(p_id uuid, p_limit int) returns boolean
  language plpgsql security definer set search_path = public as $$
declare t uuid := app_current_tenant();
begin
  if t is null then raise exception 'no school selected' using errcode = 'check_violation'; end if;
  update api_key set hourly_limit = p_limit where tenant_id = t and id = p_id and revoked_at is null;
  return found;
end $$;
revoke all on function api_key_set_limit(uuid, int) from public;
grant execute on function api_key_set_limit(uuid, int) to schoomano_app;
