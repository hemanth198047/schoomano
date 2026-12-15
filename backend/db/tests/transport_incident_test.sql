-- B128 transport incident log. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
insert into transport_route (id, tenant_id, campus_id, name, driver_name) values
  ('2a000000-0000-4000-8000-0000000000b1', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'TI Route', 'Ramesh Driver'),
  ('2a000000-0000-4000-8000-0000000000b2', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000002', 'TI Route Two', 'Suresh Driver');
insert into route_stop (id, tenant_id, route_id, sequence, name, pickup_time) values
  ('2b000000-0000-4000-8000-0000000000b1', '10000000-0000-4000-8000-000000000001', '2a000000-0000-4000-8000-0000000000b1', 1, 'Lake Gate', '07:10');
insert into transport_assignment (tenant_id, academic_year_id, student_person_id, route_id, stop_id) values
  ('10000000-0000-4000-8000-000000000001', '15000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000020',
   '2a000000-0000-4000-8000-0000000000b1', '2b000000-0000-4000-8000-0000000000b1');
create function pg_temp.inc(route uuid, camp uuid, k text default 'DELAY', at timestamptz default now()) returns uuid language sql as $$
  insert into transport_incident (tenant_id, campus_id, route_id, kind, severity, description, occurred_at, reported_by)
  values ('10000000-0000-4000-8000-000000000001', camp, route, k, 'MINOR', 'Stuck behind a road closure near the lake', at, '13000000-0000-4000-8000-000000000002') returning id $$;
grant execute on function pg_temp.inc(uuid, uuid, text, timestamptz) to schoomano_app;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- TI1: an incident belongs to a route of its own campus, cannot be in the future, and starts open.
do $$ begin
  perform pg_temp.inc('2a000000-0000-4000-8000-0000000000b1', '12000000-0000-4000-8000-000000000001');
  begin perform pg_temp.inc('2a000000-0000-4000-8000-0000000000b2', '12000000-0000-4000-8000-000000000001'); raise exception 'TI1 failed: route of another campus';
  exception when check_violation then null; end;
  begin perform pg_temp.inc('2a000000-0000-4000-8000-0000000000b1', '12000000-0000-4000-8000-000000000001', 'DELAY', now() + interval '1 hour'); raise exception 'TI1 failed: future incident';
  exception when check_violation then null; end;
  begin perform pg_temp.inc('2a000000-0000-4000-8000-0000000000b1', '12000000-0000-4000-8000-000000000001', 'FIRE'); raise exception 'TI1 failed: unknown kind';
  exception when check_violation then null; end;
  raise notice 'TI1 pass';
end $$;

-- TI2: closing needs what was done and who did it; once closed it stays closed; the report itself is never edited or removed.
do $$ declare p uuid; begin
  select id into p from transport_incident where route_id = '2a000000-0000-4000-8000-0000000000b1';
  begin update transport_incident set status = 'RESOLVED' where id = p; raise exception 'TI2 failed: closed without a note';
  exception when check_violation then null; end;
  begin update transport_incident set description = 'Rewritten after the fact, nothing to see here' where id = p; raise exception 'TI2 failed: report edited';
  exception when insufficient_privilege then null; end;
  reset role;
  begin update transport_incident set description = 'Rewritten after the fact, nothing to see here' where id = p; raise exception 'TI2 failed: report edited by owner';
  exception when check_violation then null; end;
  begin delete from transport_incident where id = p; raise exception 'TI2 failed: report deleted';
  exception when check_violation then null; end;
  set local role schoomano_app;
  perform set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);
  update transport_incident set status = 'RESOLVED', resolution = 'Road reopened, bus ran 20 minutes late', resolved_by = '13000000-0000-4000-8000-000000000002', resolved_at = now() where id = p;
  begin update transport_incident set status = 'OPEN', resolution = null, resolved_by = null, resolved_at = null where id = p; raise exception 'TI2 failed: reopened';
  exception when check_violation then null; end;
  raise notice 'TI2 pass';
end $$;

-- TI3: guardians of the route's children are told once; behaviour incidents are never sent; another school sees nothing.
do $$ declare p uuid; b uuid; n int; begin
  p := pg_temp.inc('2a000000-0000-4000-8000-0000000000b1', '12000000-0000-4000-8000-000000000001', 'BREAKDOWN');
  b := pg_temp.inc('2a000000-0000-4000-8000-0000000000b1', '12000000-0000-4000-8000-000000000001', 'BEHAVIOUR');
  n := transport_incident_notify(p);
  if n < 1 then raise exception 'TI3 failed: nobody told'; end if;
  begin perform transport_incident_notify(p); raise exception 'TI3 failed: told twice'; exception when check_violation then null; end;
  begin perform transport_incident_notify(b); raise exception 'TI3 failed: behaviour sent'; exception when check_violation then null; end;
  if not exists (select 1 from notice where kind = 'TRANSPORT' and title = 'Bus breakdown: TI Route') then raise exception 'TI3 failed: no notice'; end if;
  perform set_config('app.tenant_id', '20000000-0000-4000-8000-000000000001', true);
  if exists (select 1 from transport_incident) then raise exception 'TI3 failed: other school sees incidents'; end if;
  raise notice 'TI3 pass';
end $$;
rollback;
\echo transport_incident_test OK
