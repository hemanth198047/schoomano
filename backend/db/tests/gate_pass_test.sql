-- B126 gate passes. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
create function pg_temp.pass(stu uuid, day date default (now() at time zone 'Asia/Kolkata')::date) returns uuid language sql as $$
  insert into gate_pass (tenant_id, campus_id, student_person_id, valid_on, reason, collector_name, collector_relation, issued_by)
  values ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', stu, day, 'Dentist appointment', 'Meera Rao', 'Mother', '13000000-0000-4000-8000-000000000002') returning id $$;
grant execute on function pg_temp.pass(uuid, date) to schoomano_app;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- GP1: a pass is for an enrolled child, for today or the coming week, one open pass a day.
do $$ declare p uuid; begin
  p := pg_temp.pass('13000000-0000-4000-8000-000000000020');
  begin perform pg_temp.pass('13000000-0000-4000-8000-000000000020'); raise exception 'GP1 failed: two open passes';
  exception when unique_violation then null; end;
  begin perform pg_temp.pass('13000000-0000-4000-8000-000000000020', (now() at time zone 'Asia/Kolkata')::date - 1); raise exception 'GP1 failed: pass for yesterday';
  exception when check_violation then null; end;
  begin perform pg_temp.pass('13000000-0000-4000-8000-000000000020', (now() at time zone 'Asia/Kolkata')::date + 8); raise exception 'GP1 failed: pass far ahead';
  exception when check_violation then null; end;
  begin perform pg_temp.pass('13000000-0000-4000-8000-000000000002'); raise exception 'GP1 failed: pass for a non-student';
  exception when check_violation then null; end;
  perform pg_temp.pass('13000000-0000-4000-8000-000000000020', (now() at time zone 'Asia/Kolkata')::date + 1);
  raise notice 'GP1 pass';
end $$;

-- GP2: release once, only on the day, naming who let the child go; then it is final.
do $$ declare p uuid; q uuid; begin
  select id into p from gate_pass where student_person_id = '13000000-0000-4000-8000-000000000020' and valid_on = (now() at time zone 'Asia/Kolkata')::date;
  select id into q from gate_pass where student_person_id = '13000000-0000-4000-8000-000000000020' and valid_on > (now() at time zone 'Asia/Kolkata')::date;
  begin update gate_pass set status = 'RELEASED', released_at = now() where id = p; raise exception 'GP2 failed: released without a name';
  exception when check_violation then null; end;
  begin update gate_pass set status = 'RELEASED', released_by = '13000000-0000-4000-8000-000000000002', released_at = now() where id = q;
    raise exception 'GP2 failed: released before its day';
  exception when check_violation then null; end;
  update gate_pass set status = 'RELEASED', released_by = '13000000-0000-4000-8000-000000000002', released_at = now() where id = p;
  if gate_pass_notify(p) < 1 then raise exception 'GP2 failed: guardians not told'; end if;
  begin update gate_pass set status = 'CANCELLED' where id = p; raise exception 'GP2 failed: released pass cancelled';
  exception when check_violation then null; end;
  begin perform gate_pass_notify(q); raise exception 'GP2 failed: told about a pass not released';
  exception when check_violation then null; end;
  raise notice 'GP2 pass';
end $$;

-- GP3: an open pass can be cancelled, which frees the day; nothing is edited or removed; another school sees nothing.
do $$ declare q uuid; begin
  select id into q from gate_pass where student_person_id = '13000000-0000-4000-8000-000000000020' and valid_on > (now() at time zone 'Asia/Kolkata')::date;
  update gate_pass set status = 'CANCELLED' where id = q;
  perform pg_temp.pass('13000000-0000-4000-8000-000000000020', (now() at time zone 'Asia/Kolkata')::date + 1);
  reset role;
  begin update gate_pass set collector_name = 'Someone else' where id = q; raise exception 'GP3 failed: edited';
  exception when check_violation then null; end;
  begin delete from gate_pass where id = q; raise exception 'GP3 failed: deleted';
  exception when check_violation then null; end;
  begin update gate_pass set status = 'ISSUED' where id = q; raise exception 'GP3 failed: cancelled pass reopened';
  exception when check_violation then null; end;
  set local role schoomano_app;
  perform set_config('app.tenant_id', '20000000-0000-4000-8000-000000000001', true);
  if exists (select 1 from gate_pass) then raise exception 'GP3 failed: other school sees passes'; end if;
  raise notice 'GP3 pass';
end $$;
rollback;
\echo gate_pass_test OK
