-- B118 planned maintenance. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- MPL1: a plan needs a sensible interval and a first date that is not past; it can be stopped, never edited or revived.
do $$ declare p uuid; begin
  begin insert into maintenance_plan (tenant_id, campus_id, title, every_days, next_due, created_by) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'Too often', 3, current_date + 1, '13000000-0000-4000-8000-000000000001');
    raise exception 'MPL1 failed: 3-day interval accepted';
  exception when check_violation then null; end;
  begin insert into maintenance_plan (tenant_id, campus_id, title, every_days, next_due, created_by) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'In the past', 30, current_date - 5, '13000000-0000-4000-8000-000000000001');
    raise exception 'MPL1 failed: past date accepted';
  exception when check_violation then null; end;
  insert into maintenance_plan (tenant_id, campus_id, title, every_days, next_due, created_by) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'Service extinguishers', 180, current_date + 10, '13000000-0000-4000-8000-000000000001')
    returning id into p;
  begin update maintenance_plan set title = 'Other' where id = p;
    raise exception 'MPL1 failed: edited by the app';
  exception when insufficient_privilege then null; end;
  reset role;
  begin update maintenance_plan set every_days = 30 where id = p;
    raise exception 'MPL1 failed: edited by the owner';
  exception when check_violation then null; end;
  set local role schoomano_app;
  update maintenance_plan set active = false, stopped_at = now() where id = p;
  reset role;
  begin update maintenance_plan set active = true, stopped_at = null where id = p;
    raise exception 'MPL1 failed: stopped plan revived';
  exception when check_violation then null; end;
  set local role schoomano_app;
  raise notice 'MPL1 pass: plan rules';
end $$;

-- MPL2: a due plan raises one request and moves past today; an unresolved one stops a second; a stopped plan raises nothing.
do $$ declare p uuid; q uuid; s uuid; n integer; begin
  reset role;
  insert into maintenance_plan (tenant_id, campus_id, title, every_days, next_due, created_by) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'Clean tanks', 30, current_date, '13000000-0000-4000-8000-000000000001') returning id into p;
  insert into maintenance_plan (tenant_id, campus_id, title, every_days, next_due, created_by) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'Not yet', 30, current_date + 5, '13000000-0000-4000-8000-000000000001') returning id into q;
  insert into maintenance_plan (tenant_id, campus_id, title, every_days, next_due, created_by) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'Stopped one', 30, current_date, '13000000-0000-4000-8000-000000000001') returning id into s;
  update maintenance_plan set active = false, stopped_at = now() where id = s;
  select maintenance_raise_due(100) into n;
  if n < 1 or (select count(*) from maintenance_request where plan_id = p) <> 1 then raise exception 'MPL2 failed: due plan raised % ', n; end if;
  if exists (select 1 from maintenance_request where plan_id in (q, s)) then raise exception 'MPL2 failed: raised for a future or stopped plan'; end if;
  if (select next_due from maintenance_plan where id = p) <> current_date + 30 then raise exception 'MPL2 failed: next date wrong'; end if;
  -- a long outage: many missed intervals move to the next date after today, with one request only
  update maintenance_plan set next_due = current_date - 100 where id = p;
  update maintenance_request set status = 'IN_PROGRESS' where plan_id = p;
  select maintenance_raise_due(100) into n;
  if (select count(*) from maintenance_request where plan_id = p) <> 1 then raise exception 'MPL2 failed: piled up a second request'; end if;
  if (select next_due from maintenance_plan where id = p) <= current_date then raise exception 'MPL2 failed: still due after catching up'; end if;
  -- once the last one is resolved the next due date raises again
  update maintenance_request set status = 'RESOLVED', resolution = 'Done', resolved_at = now() where plan_id = p;
  update maintenance_plan set next_due = current_date where id = p;
  select maintenance_raise_due(100) into n;
  if (select count(*) from maintenance_request where plan_id = p) <> 2 then raise exception 'MPL2 failed: no new request after resolving'; end if;
  raise notice 'MPL2 pass: due plans raise one request at a time';
end $$;
rollback;
