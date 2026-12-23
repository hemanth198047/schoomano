-- B155 transport route fees. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);
create temp table ids (k text primary key, v uuid);
grant all on ids to schoomano_app;
do $$ declare r uuid; t uuid := '10000000-0000-4000-8000-000000000001';
begin
  insert into transport_route (tenant_id, campus_id, name, driver_name)
    values (t, '12000000-0000-4000-8000-000000000001', 'Fee test route', 'Driver One') returning id into r;
  insert into ids values ('r', r);
end $$;
set local role schoomano_app;

-- RF1: the fee starts at zero, can change while nobody is invoiced, and stays within range.
do $$ declare r uuid; f bigint;
begin
  select v into r from ids where k = 'r';
  select fee_paise into f from transport_route where id = r; if f <> 0 then raise exception 'RF1 failed: default fee %', f; end if;
  update transport_route set fee_paise = 240000 where id = r;
  update transport_route set fee_paise = 260000 where id = r;
  begin update transport_route set fee_paise = -1 where id = r; raise exception 'RF1 failed: negative fee'; exception when check_violation then null; end;
  begin update transport_route set fee_paise = 10000001 where id = r; raise exception 'RF1 failed: huge fee'; exception when check_violation then null; end;
  raise notice 'RF1 pass';
end $$;

-- RF2: once a student is invoiced for the route the fee is fixed; other edits stay possible; another route is unaffected.
do $$ declare r uuid; r2 uuid; i uuid; t uuid := '10000000-0000-4000-8000-000000000001'; me uuid := '13000000-0000-4000-8000-000000000001';
begin
  select v into r from ids where k = 'r';
  insert into transport_route (tenant_id, campus_id, name, driver_name) values (t, '12000000-0000-4000-8000-000000000001', 'Other fee route', 'Driver Two') returning id into r2;
  set constraints all deferred;
  insert into invoice (tenant_id, campus_id, academic_year_id, student_person_id, number, due_on, total_paise, batch_key, issued_by)
    values (t, '12000000-0000-4000-8000-000000000001', '15000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000020', 'RF-TEST-1', current_date + 30,
            260000, 'transport-' || r::text || '-15000000-0000-4000-8000-000000000001', me) returning id into i;
  insert into invoice_line (tenant_id, invoice_id, description, amount_paise) values (t, i, 'Transport: Fee test route', 260000);
  begin update transport_route set fee_paise = 100000 where id = r; raise exception 'RF2 failed: fee changed after invoicing'; exception when check_violation then null; end;
  update transport_route set driver_name = 'Driver Three' where id = r;
  update transport_route set fee_paise = 100000 where id = r2;
  raise notice 'RF2 pass';
end $$;
rollback;
\echo route_fee_test OK
