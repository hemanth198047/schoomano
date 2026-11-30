-- B83 assigning maintenance requests. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
insert into staff_profile (tenant_id, person_id, campus_id, employee_no, designation, employment_type, joined_on) values
  ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000002', '12000000-0000-4000-8000-000000000001', 'ZZ-FA-1', 'Caretaker', 'FULL_TIME', '2020-01-01');
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- FA1: only active staff of the campus can be assigned; the assignee can change or be cleared while the request is open.
do $$ declare rid uuid; begin
  insert into maintenance_request (tenant_id, campus_id, title, reported_by) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'Leaking tap', '13000000-0000-4000-8000-000000000001') returning id into rid;
  begin update maintenance_request set assigned_to = '13000000-0000-4000-8000-000000000020' where id = rid;
    raise exception 'FA1 failed: a non-staff person was assigned';
  exception when check_violation then null; end;
  update maintenance_request set assigned_to = '13000000-0000-4000-8000-000000000002' where id = rid;
  update maintenance_request set assigned_to = null where id = rid;
  update maintenance_request set assigned_to = '13000000-0000-4000-8000-000000000002' where id = rid;
  raise notice 'FA1 pass: only active campus staff can be assigned';
end $$;

-- FA2: once resolved, the assignee is kept.
do $$ declare rid uuid; begin
  select id into rid from maintenance_request where title = 'Leaking tap';
  update maintenance_request set status = 'IN_PROGRESS' where id = rid;
  update maintenance_request set status = 'RESOLVED', resolution = 'Washer replaced', resolved_at = now() where id = rid;
  begin update maintenance_request set assigned_to = null where id = rid;
    raise exception 'FA2 failed: assignee cleared after resolution';
  exception when check_violation then null; end;
  raise notice 'FA2 pass: a resolved request keeps its assignee';
end $$;

rollback;
