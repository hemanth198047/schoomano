-- B179 API key usage and limits. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- U1: requests are counted per hour; over the limit they are refused with a wait, not counted as served, and counted as blocked.
do $$ declare k uuid; r record; begin
  k := api_key_create('12000000-0000-4000-8000-000000000001', 'Usage key', '\x0a02030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f20', 'wxyz',
    now() + interval '30 days', '13000000-0000-4000-8000-000000000001');
  if not api_key_set_limit(k, 10) then raise exception 'U1 failed: limit not set'; end if;
  for i in 1..10 loop
    select * into r from api_key_hit('\x0a02030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f20', now());
    if not r.allowed then raise exception 'U1 failed: request % refused under the limit', i; end if;
  end loop;
  select * into r from api_key_hit('\x0a02030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f20', now());
  if r.allowed or r.retry_after < 1 or r.retry_after > 3600 then raise exception 'U1 failed: the 11th request was not refused with a wait'; end if;
  if (select requests from api_key_usage where key_id = k) <> 10 or (select blocked from api_key_usage where key_id = k) <> 1 then
    raise exception 'U1 failed: counts %/%', (select requests from api_key_usage where key_id = k), (select blocked from api_key_usage where key_id = k); end if;
  raise notice 'U1 pass: counted, refused over the limit';
end $$;

-- U2: the next hour starts afresh; unknown and revoked keys are not counted; the limit stays between 10 and 100000.
do $$ declare k uuid; r record; begin
  select id into k from api_key where name = 'Usage key';
  select * into r from api_key_hit('\x0a02030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f20', now() + interval '1 hour 1 minute');
  if not r.allowed then raise exception 'U2 failed: the next hour is still limited'; end if;
  select * into r from api_key_hit('\x00', now());
  if not r.allowed or (select count(*) from api_key_usage) <> 2 then raise exception 'U2 failed: an unknown key was counted'; end if;
  begin perform api_key_set_limit(k, 5); raise exception 'U2 failed: limit under 10';
  exception when check_violation then null; end;
  begin perform api_key_set_limit(k, 100001); raise exception 'U2 failed: limit over 100000';
  exception when check_violation then null; end;
  perform api_key_revoke(k, '13000000-0000-4000-8000-000000000001');
  if api_key_set_limit(k, 50) then raise exception 'U2 failed: limit set on a revoked key'; end if;
  raise notice 'U2 pass: hourly reset, unknown keys ignored, bounds';
end $$;

-- U3: usage is written only by the function, and another school sees none of it.
do $$ begin
  begin insert into api_key_usage (tenant_id, key_id, hour, requests) values ('10000000-0000-4000-8000-000000000001', gen_random_uuid(), now(), 1);
    raise exception 'U3 failed: usage written directly';
  exception when insufficient_privilege then null; end;
  perform set_config('app.tenant_id', '10000000-0000-4000-8000-000000000002', true);
  if (select count(*) from api_key_usage) <> 0 then raise exception 'U3 failed: another school sees usage'; end if;
  raise notice 'U3 pass: function-only, isolated';
end $$;
rollback;
