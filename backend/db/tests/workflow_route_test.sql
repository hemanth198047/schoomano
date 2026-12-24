-- B186 workflow routing by amount. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
insert into workflow_definition (id, tenant_id, campus_id, chain_key, version, name, status, created_by, published_at) values
  ('6a000000-0000-4000-8000-0000000000a1', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'buy-small', 1, 'Small purchase', 'DRAFT', '13000000-0000-4000-8000-000000000001', null),
  ('6a000000-0000-4000-8000-0000000000a2', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'buy-big', 1, 'Big purchase', 'DRAFT', '13000000-0000-4000-8000-000000000001', null),
  ('6a000000-0000-4000-8000-0000000000a3', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'buy-huge', 1, 'Huge purchase', 'DRAFT', '13000000-0000-4000-8000-000000000001', null);
insert into workflow_step (tenant_id, definition_id, position, role_key, label)
  select '10000000-0000-4000-8000-000000000001', id, 1, 'principal', 'Principal' from workflow_definition where chain_key like 'buy-%';
update workflow_definition set status = 'PUBLISHED', published_at = now() where chain_key like 'buy-%';
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- R1: the highest threshold the amount reaches wins; below every threshold the chain asked for is used.
do $$ begin
  insert into workflow_route (tenant_id, campus_id, from_chain_key, to_chain_key, min_amount_paise, created_by) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'buy-small', 'buy-big', 5000000, '13000000-0000-4000-8000-000000000001'),
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'buy-small', 'buy-huge', 20000000, '13000000-0000-4000-8000-000000000001');
  if workflow_route_chain('6a000000-0000-4000-8000-0000000000a1', 4999999) <> '6a000000-0000-4000-8000-0000000000a1' then raise exception 'R1 failed: routed below the threshold'; end if;
  if workflow_route_chain('6a000000-0000-4000-8000-0000000000a1', 5000000) <> '6a000000-0000-4000-8000-0000000000a2' then raise exception 'R1 failed: not routed at the threshold'; end if;
  if workflow_route_chain('6a000000-0000-4000-8000-0000000000a1', 99999999) <> '6a000000-0000-4000-8000-0000000000a3' then raise exception 'R1 failed: highest threshold did not win'; end if;
  if workflow_route_chain('6a000000-0000-4000-8000-0000000000a1', null) <> '6a000000-0000-4000-8000-0000000000a1' then raise exception 'R1 failed: routed without an amount'; end if;
  if workflow_route_chain('6a000000-0000-4000-8000-0000000000a2', 99999999) <> '6a000000-0000-4000-8000-0000000000a2' then raise exception 'R1 failed: routed twice'; end if;
  raise notice 'R1 pass: highest threshold wins, one hop';
end $$;

-- R2: a retired route no longer applies; rules are never edited or deleted; both chains must exist; no same-threshold duplicates; at most 5; isolated.
do $$ begin
  update workflow_route set retired_at = now() where min_amount_paise = 20000000;
  if workflow_route_chain('6a000000-0000-4000-8000-0000000000a1', 99999999) <> '6a000000-0000-4000-8000-0000000000a2' then raise exception 'R2 failed: retired route still applied'; end if;
  begin update workflow_route set retired_at = null; raise exception 'R2 failed: revived';
  exception when check_violation then null; end;
  begin update workflow_route set min_amount_paise = 1; raise exception 'R2 failed: edited';
  exception when check_violation or insufficient_privilege then null; end;
  begin delete from workflow_route; raise exception 'R2 failed: deleted';
  exception when check_violation or insufficient_privilege then null; end;
  begin insert into workflow_route (tenant_id, campus_id, from_chain_key, to_chain_key, min_amount_paise, created_by) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'buy-small', 'no-such-chain', 100, '13000000-0000-4000-8000-000000000001');
    raise exception 'R2 failed: unknown chain'; exception when check_violation then null; end;
  begin insert into workflow_route (tenant_id, campus_id, from_chain_key, to_chain_key, min_amount_paise, created_by) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'buy-small', 'buy-big', 5000000, '13000000-0000-4000-8000-000000000001');
    raise exception 'R2 failed: duplicate threshold'; exception when unique_violation then null; end;
  begin insert into workflow_route (tenant_id, campus_id, from_chain_key, to_chain_key, min_amount_paise, created_by) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'buy-small', 'buy-small', 100, '13000000-0000-4000-8000-000000000001');
    raise exception 'R2 failed: route to itself'; exception when check_violation then null; end;
  for i in 1..4 loop
    insert into workflow_route (tenant_id, campus_id, from_chain_key, to_chain_key, min_amount_paise, created_by) values
      ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'buy-small', 'buy-big', 100 * i, '13000000-0000-4000-8000-000000000001');
  end loop;
  begin insert into workflow_route (tenant_id, campus_id, from_chain_key, to_chain_key, min_amount_paise, created_by) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'buy-small', 'buy-big', 777, '13000000-0000-4000-8000-000000000001');
    raise exception 'R2 failed: sixth route'; exception when check_violation then null; end;
  perform set_config('app.tenant_id', '10000000-0000-4000-8000-000000000002', true);
  if (select count(*) from workflow_route) <> 0 then raise exception 'R2 failed: another school sees routes'; end if;
  raise notice 'R2 pass: retired, permanent, checked, limited, isolated';
end $$;

-- R3: a rule for a role applies only to people who hold it, and beats a general rule; the same amount may have one rule per role.
do $$ begin
  perform set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);
  update workflow_route set retired_at = now() where retired_at is null;
  insert into workflow_route (tenant_id, campus_id, from_chain_key, to_chain_key, min_amount_paise, created_by, requester_role_key) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'buy-small', 'buy-huge', 100, '13000000-0000-4000-8000-000000000001', 'teacher'),
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'buy-small', 'buy-big', 100, '13000000-0000-4000-8000-000000000001', null);
  if workflow_route_chain('6a000000-0000-4000-8000-0000000000a1', 500, '13000000-0000-4000-8000-000000000002') <> '6a000000-0000-4000-8000-0000000000a3' then
    raise exception 'R3 failed: the role rule did not win for a holder'; end if;
  if workflow_route_chain('6a000000-0000-4000-8000-0000000000a1', 500, '13000000-0000-4000-8000-000000000001') <> '6a000000-0000-4000-8000-0000000000a2' then
    raise exception 'R3 failed: the general rule did not apply to someone without the role'; end if;
  begin insert into workflow_route (tenant_id, campus_id, from_chain_key, to_chain_key, min_amount_paise, created_by, requester_role_key) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'buy-small', 'buy-huge', 100, '13000000-0000-4000-8000-000000000001', 'teacher');
    raise exception 'R3 failed: duplicate role rule'; exception when unique_violation then null; end;
  raise notice 'R3 pass: role rules win for holders only';
end $$;
rollback;
