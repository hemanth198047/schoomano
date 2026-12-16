-- B135 vehicle and driver documents. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
insert into vehicle (id, tenant_id, campus_id, registration, capacity) values
  ('1d000000-0000-4000-8000-0000000000b1', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'KA01TD1234', 30);
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);
create temp table ids (k text primary key, v uuid);
grant all on ids to schoomano_app;

-- TD1: a paper belongs to a vehicle of the campus or to a staff driver, of a kind that fits, with sane dates.
do $$ declare d uuid; begin
  begin insert into transport_document (tenant_id, campus_id, vehicle_id, kind, reference, valid_until, recorded_by) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000002', '1d000000-0000-4000-8000-0000000000b1', 'INSURANCE', 'POL-1', '2027-01-01', '13000000-0000-4000-8000-000000000002');
    raise exception 'TD1 failed: vehicle of another campus'; exception when check_violation then null; end;
  begin insert into transport_document (tenant_id, campus_id, person_id, kind, reference, valid_until, recorded_by) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000020', 'LICENCE', 'DL-1', '2027-01-01', '13000000-0000-4000-8000-000000000002');
    raise exception 'TD1 failed: a student as driver'; exception when check_violation then null; end;
  begin insert into transport_document (tenant_id, campus_id, vehicle_id, kind, reference, valid_until, recorded_by) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', '1d000000-0000-4000-8000-0000000000b1', 'LICENCE', 'POL-1', '2027-01-01', '13000000-0000-4000-8000-000000000002');
    raise exception 'TD1 failed: licence on a vehicle'; exception when check_violation then null; end;
  begin insert into transport_document (tenant_id, campus_id, vehicle_id, kind, reference, issued_on, valid_until, recorded_by) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', '1d000000-0000-4000-8000-0000000000b1', 'INSURANCE', 'POL-1', '2027-02-01', '2027-01-01', '13000000-0000-4000-8000-000000000002');
    raise exception 'TD1 failed: ends before it starts'; exception when check_violation then null; end;
  insert into transport_document (tenant_id, campus_id, vehicle_id, kind, reference, valid_until, recorded_by) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', '1d000000-0000-4000-8000-0000000000b1', 'INSURANCE', 'POL-1', '2027-01-01', '13000000-0000-4000-8000-000000000002') returning id into d;
  insert into ids values ('d', d);
  insert into transport_document (tenant_id, campus_id, person_id, kind, reference, valid_until, recorded_by) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000005', 'LICENCE', 'DL-2', '2030-01-01', '13000000-0000-4000-8000-000000000002');
  raise notice 'TD1 pass';
end $$;

-- TD2: one current paper per kind; a replacement keeps the old on record; nothing else changes or goes.
do $$ declare d uuid; begin
  select v into d from ids where k = 'd';
  begin insert into transport_document (tenant_id, campus_id, vehicle_id, kind, reference, valid_until, recorded_by) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', '1d000000-0000-4000-8000-0000000000b1', 'INSURANCE', 'POL-2', '2028-01-01', '13000000-0000-4000-8000-000000000002');
    raise exception 'TD2 failed: two current papers'; exception when unique_violation then null; end;
  begin update transport_document set valid_until = '2029-01-01' where id = d; raise exception 'TD2 failed: edited';
  exception when check_violation or insufficient_privilege then null; end;
  update transport_document set superseded_at = now() where id = d;
  begin update transport_document set superseded_at = now() where id = d; raise exception 'TD2 failed: replaced twice';
  exception when check_violation then null; end;
  insert into transport_document (tenant_id, campus_id, vehicle_id, kind, reference, valid_until, recorded_by) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', '1d000000-0000-4000-8000-0000000000b1', 'INSURANCE', 'POL-2', '2028-01-01', '13000000-0000-4000-8000-000000000002');
  perform set_config('app.tenant_id', '20000000-0000-4000-8000-000000000001', true);
  if exists (select 1 from transport_document) then raise exception 'TD2 failed: other school sees papers'; end if;
  raise notice 'TD2 pass';
end $$;
reset role;
do $$ begin
  begin delete from transport_document; raise exception 'TD2 failed: deleted';
  exception when check_violation then null; end;
  if not exists (select 1 from transport_document) then raise exception 'TD2 failed: rows vanished'; end if;
  raise notice 'TD2 delete pass';
end $$;
rollback;
\echo transport_document_test OK
