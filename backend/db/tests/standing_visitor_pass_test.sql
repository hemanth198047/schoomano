-- B184 standing visitor passes. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
insert into standing_visitor_pass (id, tenant_id, campus_id, host_person_id, visitor_name, purpose, weekdays, valid_from, valid_until) values
  ('5a000000-0000-4000-8000-0000000000a1', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001',
   '13000000-0000-4000-8000-000000000001', 'Vendor Rao', 'Weekly stationery delivery', '{2}', '2026-12-01', '2026-12-31');
insert into visitor_visit (id, tenant_id, campus_id, visitor_name, purpose, host_person_id, checked_in_by) values
  ('5b000000-0000-4000-8000-0000000000a1', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'Vendor Rao',
   'Weekly stationery delivery', '13000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000001'),
  ('5b000000-0000-4000-8000-0000000000a2', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'Vendor Rao',
   'Weekly stationery delivery', '13000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000001');
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- SP1: arrival only on a valid day for the named weekday, once a day, and only with the matching visit.
do $$ begin
  begin insert into standing_pass_arrival (tenant_id, pass_id, visit_id, arrived_on) values
    ('10000000-0000-4000-8000-000000000001', '5a000000-0000-4000-8000-0000000000a1', '5b000000-0000-4000-8000-0000000000a1', '2026-12-23');
    raise exception 'SP1 failed: arrived on the wrong weekday'; exception when check_violation then null; end;
  begin insert into standing_pass_arrival (tenant_id, pass_id, visit_id, arrived_on) values
    ('10000000-0000-4000-8000-000000000001', '5a000000-0000-4000-8000-0000000000a1', '5b000000-0000-4000-8000-0000000000a1', '2027-01-05');
    raise exception 'SP1 failed: arrived after the pass ran out'; exception when check_violation then null; end;
  insert into standing_pass_arrival (tenant_id, pass_id, visit_id, arrived_on) values
    ('10000000-0000-4000-8000-000000000001', '5a000000-0000-4000-8000-0000000000a1', '5b000000-0000-4000-8000-0000000000a1', '2026-12-22');
  begin insert into standing_pass_arrival (tenant_id, pass_id, visit_id, arrived_on) values
    ('10000000-0000-4000-8000-000000000001', '5a000000-0000-4000-8000-0000000000a1', '5b000000-0000-4000-8000-0000000000a2', '2026-12-22');
    raise exception 'SP1 failed: arrived twice in a day'; exception when unique_violation then null; end;
  raise notice 'SP1 pass: right weekday, in period, once a day';
end $$;

-- SP2: a pass is never edited, only ended; once ended it takes no arrivals; arrivals are permanent; isolated.
do $$ begin
  begin update standing_visitor_pass set status = 'ACTIVE', weekdays = '{1,2}'; raise exception 'SP2 failed: edited';
  exception when check_violation or insufficient_privilege then null; end;
  update standing_visitor_pass set status = 'ENDED', ended_at = now();
  begin update standing_visitor_pass set status = 'ACTIVE', ended_at = null; raise exception 'SP2 failed: revived';
  exception when check_violation then null; end;
  begin insert into standing_pass_arrival (tenant_id, pass_id, visit_id, arrived_on) values
    ('10000000-0000-4000-8000-000000000001', '5a000000-0000-4000-8000-0000000000a1', '5b000000-0000-4000-8000-0000000000a2', '2026-12-29');
    raise exception 'SP2 failed: ended pass took an arrival'; exception when check_violation then null; end;
  begin delete from standing_visitor_pass; raise exception 'SP2 failed: deleted';
  exception when check_violation or insufficient_privilege then null; end;
  begin delete from standing_pass_arrival; raise exception 'SP2 failed: arrival deleted';
  exception when check_violation or insufficient_privilege then null; end;
  perform set_config('app.tenant_id', '10000000-0000-4000-8000-000000000002', true);
  if (select count(*) from standing_visitor_pass) <> 0 then raise exception 'SP2 failed: another school sees passes'; end if;
  raise notice 'SP2 pass: never edited, ended for good, permanent, isolated';
end $$;
rollback;
