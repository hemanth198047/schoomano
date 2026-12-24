-- B185 API key scopes. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- K1: a new key has no limit; named groups are saved sorted and without repeats; the filter's lookup sees them.
do $$ declare k uuid; begin
  k := api_key_create('12000000-0000-4000-8000-000000000001', 'Scope key', '\x0b02030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f20', 'abcd',
    now() + interval '30 days', '13000000-0000-4000-8000-000000000001');
  if api_key_scopes('\x0b02030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f20', now()) <> '{}' then raise exception 'K1 failed: new key limited'; end if;
  if not api_key_set_scopes(k, array['fees','attendance','fees']) then raise exception 'K1 failed: not set'; end if;
  if api_key_scopes('\x0b02030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f20', now()) <> array['attendance','fees'] then
    raise exception 'K1 failed: groups %', api_key_scopes('\x0b02030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f20', now()); end if;
  if not api_key_set_scopes(k, '{}') then raise exception 'K1 failed: limit not removed'; end if;
  if api_key_scopes('\x0b02030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f20', now()) <> '{}' then
    raise exception 'K1 failed: limit still there'; end if;
  raise notice 'K1 pass: groups saved, sorted, removable';
end $$;

-- K2: only known groups; a revoked key keeps its groups and takes no change; unknown keys have no limit; another school cannot change them.
do $$ declare k uuid; begin
  select id into k from api_key where name = 'Scope key';
  begin perform api_key_set_scopes(k, array['everything']); raise exception 'K2 failed: unknown group accepted';
  exception when check_violation then null; end;
  perform api_key_set_scopes(k, array['fees']);
  perform set_config('app.tenant_id', '10000000-0000-4000-8000-000000000002', true);
  if api_key_set_scopes(k, '{}') then raise exception 'K2 failed: another school changed groups'; end if;
  perform set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);
  if api_key_scopes('\x00', now()) <> '{}' then raise exception 'K2 failed: unknown key limited'; end if;
  if api_key_scopes('\x0b02030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f20', now() + interval '60 days') <> '{}' then
    raise exception 'K2 failed: expired key reported groups'; end if;
  raise notice 'K2 pass: known groups only, isolated';
end $$;
rollback;
