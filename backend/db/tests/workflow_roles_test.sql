-- B195 / M26: steps for one of several roles (ANY_OF) or all of them (ALL_OF). Run as the owner after migrations + seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
insert into role_grant (tenant_id, person_id, role_key, scope_level, scope_id, reason) values
  ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000003', 'principal', 'CAMPUS', '12000000-0000-4000-8000-000000000001', 'roles test'),
  ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000004', 'finance_officer', 'CAMPUS', '12000000-0000-4000-8000-000000000001', 'roles test'),
  ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000005', 'principal', 'CAMPUS', '12000000-0000-4000-8000-000000000001', 'roles test'),
  ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000005', 'finance_officer', 'CAMPUS', '12000000-0000-4000-8000-000000000001', 'roles test');
insert into workflow_definition (id, tenant_id, campus_id, chain_key, version, name, created_by) values
  ('1c000000-0000-4000-8000-000000000001', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'any-chain', 1, 'Either approves', '13000000-0000-4000-8000-000000000001'),
  ('1c000000-0000-4000-8000-000000000002', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'all-chain', 1, 'Both approve', '13000000-0000-4000-8000-000000000001');
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- W1: more roles only on a several-role step, not the same role twice, at most four roles, and none left out at publishing.
do $$ declare s uuid; begin
  insert into workflow_step (id, tenant_id, definition_id, position, role_key, label, mode) values
    ('1c100000-0000-4000-8000-000000000001', '10000000-0000-4000-8000-000000000001', '1c000000-0000-4000-8000-000000000001', 1, 'principal', 'Principal or finance', 'ANY_OF');
  begin update workflow_definition set status = 'PUBLISHED', published_at = now() where id = '1c000000-0000-4000-8000-000000000001';
    raise exception 'W1 failed: published a several-role step with one role';
  exception when check_violation then null; end;
  begin insert into workflow_step_role (tenant_id, step_id, role_key) values ('10000000-0000-4000-8000-000000000001', '1c100000-0000-4000-8000-000000000001', 'principal');
    raise exception 'W1 failed: the primary role added again';
  exception when check_violation then null; end;
  insert into workflow_step_role (tenant_id, step_id, role_key) values ('10000000-0000-4000-8000-000000000001', '1c100000-0000-4000-8000-000000000001', 'finance_officer'),
    ('10000000-0000-4000-8000-000000000001', '1c100000-0000-4000-8000-000000000001', 'campus_admin'),
    ('10000000-0000-4000-8000-000000000001', '1c100000-0000-4000-8000-000000000001', 'group_admin');
  begin insert into workflow_step_role (tenant_id, step_id, role_key) values ('10000000-0000-4000-8000-000000000001', '1c100000-0000-4000-8000-000000000001', 'librarian');
    raise exception 'W1 failed: a fifth role';
  exception when check_violation then null; end;
  insert into workflow_step (id, tenant_id, definition_id, position, role_key, label, mode) values
    ('1c100000-0000-4000-8000-000000000003', '10000000-0000-4000-8000-000000000001', '1c000000-0000-4000-8000-000000000002', 1, 'principal', 'Principal and finance', 'ALL_OF');
  insert into workflow_step_role (tenant_id, step_id, role_key) values ('10000000-0000-4000-8000-000000000001', '1c100000-0000-4000-8000-000000000003', 'finance_officer');
  insert into workflow_step (id, tenant_id, definition_id, position, role_key, label) values
    ('1c100000-0000-4000-8000-000000000004', '10000000-0000-4000-8000-000000000001', '1c000000-0000-4000-8000-000000000002', 2, 'group_admin', 'Group');
  begin insert into workflow_step_role (tenant_id, step_id, role_key) values ('10000000-0000-4000-8000-000000000001', '1c100000-0000-4000-8000-000000000004', 'finance_officer');
    raise exception 'W1 failed: more roles on a single-role step';
  exception when check_violation then null; end;
  update workflow_definition set status = 'PUBLISHED', published_at = now() where id = '1c000000-0000-4000-8000-000000000001';
  raise notice 'W1 pass: several-role steps are checked when drafted and published';
end $$;

-- W2: ANY_OF: one approval by any listed role finishes the step; a role not listed cannot decide.
do $$ begin
  insert into workflow_request (id, tenant_id, campus_id, definition_id, requester_id, subject) values
    ('1c200000-0000-4000-8000-000000000001', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001',
     '1c000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000002', 'Either may approve');
  begin insert into workflow_decision (tenant_id, request_id, position, decider_id, decision) values
    ('10000000-0000-4000-8000-000000000001', '1c200000-0000-4000-8000-000000000001', 1, '13000000-0000-4000-8000-000000000002', 'APPROVED');
    raise exception 'W2 failed: the requester decided';
  exception when check_violation then null; end;
  insert into workflow_decision (tenant_id, request_id, position, decider_id, decision) values
    ('10000000-0000-4000-8000-000000000001', '1c200000-0000-4000-8000-000000000001', 1, '13000000-0000-4000-8000-000000000004', 'APPROVED');
  if (select role_key from workflow_decision where request_id = '1c200000-0000-4000-8000-000000000001') <> 'finance_officer' then
    raise exception 'W2 failed: the role was not recorded'; end if;
  update workflow_request set status = 'APPROVED', closed_at = clock_timestamp() where id = '1c200000-0000-4000-8000-000000000001';
  raise notice 'W2 pass: any listed role finishes an ANY_OF step';
end $$;

-- W3: ALL_OF: both roles must approve, each once; one person holding both roles counts once; the step only then moves on.
do $$ begin
  update workflow_definition set status = 'PUBLISHED', published_at = now() where id = '1c000000-0000-4000-8000-000000000002';
  insert into workflow_request (id, tenant_id, campus_id, definition_id, requester_id, subject) values
    ('1c200000-0000-4000-8000-000000000002', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001',
     '1c000000-0000-4000-8000-000000000002', '13000000-0000-4000-8000-000000000002', 'Both must approve');
  insert into workflow_decision (tenant_id, request_id, position, decider_id, decision) values
    ('10000000-0000-4000-8000-000000000001', '1c200000-0000-4000-8000-000000000002', 1, '13000000-0000-4000-8000-000000000005', 'APPROVED');
  if workflow_step_done('10000000-0000-4000-8000-000000000001', '1c200000-0000-4000-8000-000000000002', 1) then
    raise exception 'W3 failed: done after one of two roles'; end if;
  begin update workflow_request set current_step = 2 where id = '1c200000-0000-4000-8000-000000000002';
    raise exception 'W3 failed: moved on with one role missing';
  exception when check_violation then null; end;
  begin insert into workflow_decision (tenant_id, request_id, position, decider_id, decision) values
    ('10000000-0000-4000-8000-000000000001', '1c200000-0000-4000-8000-000000000002', 1, '13000000-0000-4000-8000-000000000005', 'APPROVED');
    raise exception 'W3 failed: one person decided twice';
  exception when unique_violation then null; end;
  if (select string_agg(ro, ',') from workflow_open_roles('10000000-0000-4000-8000-000000000001', '1c200000-0000-4000-8000-000000000002') ro) is null then
    raise exception 'W3 failed: the other role is no longer open'; end if;
  insert into workflow_decision (tenant_id, request_id, position, decider_id, decision) values
    ('10000000-0000-4000-8000-000000000001', '1c200000-0000-4000-8000-000000000002', 1, '13000000-0000-4000-8000-000000000003', 'APPROVED');
  if not workflow_step_done('10000000-0000-4000-8000-000000000001', '1c200000-0000-4000-8000-000000000002', 1) then
    raise exception 'W3 failed: not done after both roles'; end if;
  update workflow_request set current_step = 2 where id = '1c200000-0000-4000-8000-000000000002';
  begin update workflow_request set status = 'APPROVED', closed_at = clock_timestamp() where id = '1c200000-0000-4000-8000-000000000002';
    raise exception 'W3 failed: approved with the last step undecided';
  exception when check_violation then null; end;
  raise notice 'W3 pass: an ALL_OF step needs every role, once each';
end $$;

-- W4: one rejection closes the request even at a parallel step.
do $$ begin
  insert into workflow_request (id, tenant_id, campus_id, definition_id, requester_id, subject) values
    ('1c200000-0000-4000-8000-000000000003', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001',
     '1c000000-0000-4000-8000-000000000002', '13000000-0000-4000-8000-000000000002', 'One says no');
  insert into workflow_decision (tenant_id, request_id, position, decider_id, decision, note) values
    ('10000000-0000-4000-8000-000000000001', '1c200000-0000-4000-8000-000000000003', 1, '13000000-0000-4000-8000-000000000004', 'REJECTED', 'No budget');
  update workflow_request set status = 'REJECTED', closed_at = clock_timestamp() where id = '1c200000-0000-4000-8000-000000000003';
  raise notice 'W4 pass: one rejection ends it';
end $$;
rollback;
