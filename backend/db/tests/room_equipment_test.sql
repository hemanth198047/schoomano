-- B115 room equipment. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
insert into room (id, tenant_id, campus_id, code, name, capacity, status) values
  ('1f400000-0000-4000-8000-000000000001', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'ZZ-EQ1', 'Equipped', 30, 'ACTIVE'),
  ('1f400000-0000-4000-8000-000000000002', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'ZZ-EQ2', 'Retired', 30, 'RETIRED');
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- RE1: one line per item (any case), real counts, no lines for a retired room, the item cannot be renamed.
do $$ declare e uuid; begin
  insert into room_equipment (tenant_id, room_id, item, quantity, created_by) values
    ('10000000-0000-4000-8000-000000000001', '1f400000-0000-4000-8000-000000000001', 'Projector', 1, '13000000-0000-4000-8000-000000000001') returning id into e;
  begin insert into room_equipment (tenant_id, room_id, item, quantity, created_by) values
    ('10000000-0000-4000-8000-000000000001', '1f400000-0000-4000-8000-000000000001', ' projector ', 2, '13000000-0000-4000-8000-000000000001');
    raise exception 'RE1 failed: duplicate item';
  exception when unique_violation then null; end;
  begin insert into room_equipment (tenant_id, room_id, item, quantity, created_by) values
    ('10000000-0000-4000-8000-000000000001', '1f400000-0000-4000-8000-000000000001', 'Chairs', 0, '13000000-0000-4000-8000-000000000001');
    raise exception 'RE1 failed: zero count';
  exception when check_violation then null; end;
  begin insert into room_equipment (tenant_id, room_id, item, quantity, created_by) values
    ('10000000-0000-4000-8000-000000000001', '1f400000-0000-4000-8000-000000000002', 'Chairs', 5, '13000000-0000-4000-8000-000000000001');
    raise exception 'RE1 failed: retired room gained equipment';
  exception when check_violation then null; end;
  update room_equipment set quantity = 2 where id = e;
  begin update room_equipment set item = 'Laser' where id = e;
    raise exception 'RE1 failed: renamed by the app';
  exception when insufficient_privilege then null; end;
  reset role;
  begin update room_equipment set item = 'Laser' where id = e;
    raise exception 'RE1 failed: renamed by the owner';
  exception when check_violation then null; end;
  set local role schoomano_app;
  delete from room_equipment where id = e;
  raise notice 'RE1 pass: room equipment rules';
end $$;
rollback;
