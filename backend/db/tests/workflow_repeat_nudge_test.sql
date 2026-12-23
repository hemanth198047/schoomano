-- B181 repeating reminders. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
insert into workflow_definition (id, tenant_id, campus_id, chain_key, version, name, created_by) values
  ('1e000000-0000-4000-8000-000000000001', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'repeat-test', 1, 'Repeat chain', '13000000-0000-4000-8000-000000000001');
insert into workflow_step (tenant_id, definition_id, position, role_key, label) values
  ('10000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-000000000001', 1, 'principal', 'Principal');
update workflow_definition set status = 'PUBLISHED', published_at = now() where id = '1e000000-0000-4000-8000-000000000001';
insert into workflow_request (id, tenant_id, campus_id, definition_id, requester_id, subject, submitted_at) values
  ('1e000000-0000-4000-8000-000000000002', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001',
   '1e000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000002', 'Old request', now() - interval '30 hours');
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- RN1: the first reminder is round 1; before the repeat interval has passed it is not due again; with no repeat it never is.
do $$ begin
  if (select round_no from workflow_overdue(interval '24 hours', interval '72 hours', interval '12 hours') where req_id = '1e000000-0000-4000-8000-000000000002') <> 1 then
    raise exception 'RN1 failed: first reminder is not round 1'; end if;
  insert into workflow_nudge (tenant_id, request_id, position, kind, round) values ('10000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-000000000002', 1, 'REMINDER', 1);
  if (select count(*) from workflow_overdue(interval '24 hours', interval '72 hours', interval '12 hours') where req_id = '1e000000-0000-4000-8000-000000000002') <> 0 then
    raise exception 'RN1 failed: reminded again before the repeat interval'; end if;
  if (select count(*) from workflow_overdue(interval '24 hours', interval '72 hours', null) where req_id = '1e000000-0000-4000-8000-000000000002') <> 0 then
    raise exception 'RN1 failed: repeated with no repeat interval'; end if;
  raise notice 'RN1 pass: round 1, then waits';
end $$;

-- RN2: after the interval the next round is due; a round is recorded once; three reminders at most; no reminders once escalation is due.
do $$ begin
  if (select round_no from workflow_overdue(interval '24 hours', interval '72 hours', interval '0') where req_id = '1e000000-0000-4000-8000-000000000002') <> 2 then
    raise exception 'RN2 failed: round 2 not due'; end if;
  insert into workflow_nudge (tenant_id, request_id, position, kind, round) values ('10000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-000000000002', 1, 'REMINDER', 2);
  begin insert into workflow_nudge (tenant_id, request_id, position, kind, round) values ('10000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-000000000002', 1, 'REMINDER', 2);
    raise exception 'RN2 failed: round 2 recorded twice';
  exception when unique_violation then null; end;
  insert into workflow_nudge (tenant_id, request_id, position, kind, round) values ('10000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-000000000002', 1, 'REMINDER', 3);
  if (select count(*) from workflow_overdue(interval '24 hours', interval '72 hours', interval '0') where req_id = '1e000000-0000-4000-8000-000000000002' and nudge_kind = 'REMINDER') <> 0 then
    raise exception 'RN2 failed: a fourth reminder is due'; end if;
  begin insert into workflow_nudge (tenant_id, request_id, position, kind, round) values ('10000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-000000000002', 1, 'REMINDER', 4);
    raise exception 'RN2 failed: round 4 accepted';
  exception when check_violation then null; end;
  if (select count(*) from workflow_overdue(interval '24 hours', interval '1 hour', interval '0') where req_id = '1e000000-0000-4000-8000-000000000002' and nudge_kind = 'REMINDER') <> 0 then
    raise exception 'RN2 failed: reminded after escalation was due'; end if;
  if (select round_no from workflow_overdue(interval '24 hours', interval '1 hour', interval '0') where req_id = '1e000000-0000-4000-8000-000000000002' and nudge_kind = 'ESCALATION') <> 1 then
    raise exception 'RN2 failed: escalation round 1 not due'; end if;
  raise notice 'RN2 pass: numbered rounds, three at most';
end $$;
rollback;
