-- B178 workflow delegation. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
-- Farah holds 'principal' at North; Sunita (delegate) does not; Ravi is the requester.
insert into role_grant (tenant_id, person_id, role_key, scope_level, scope_id, reason) values
  ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000003', 'principal', 'CAMPUS', '12000000-0000-4000-8000-000000000001', 'delegation test');
insert into workflow_definition (id, tenant_id, campus_id, chain_key, version, name, created_by) values
  ('1d000000-0000-4000-8000-000000000001', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'deleg-test', 1, 'Delegation chain', '13000000-0000-4000-8000-000000000001');
insert into workflow_step (tenant_id, definition_id, position, role_key, label) values
  ('10000000-0000-4000-8000-000000000001', '1d000000-0000-4000-8000-000000000001', 1, 'principal', 'Principal');
update workflow_definition set status = 'PUBLISHED', published_at = now() where id = '1d000000-0000-4000-8000-000000000001';
insert into workflow_request (id, tenant_id, campus_id, definition_id, requester_id, subject) values
  ('1d000000-0000-4000-8000-000000000002', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001',
   '1d000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000002', 'Buy chairs'),
  ('1d000000-0000-4000-8000-000000000003', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001',
   '1d000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000003', 'Farah asks for a fan');

set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- D1: a delegation needs a delegator who holds the role, a different delegate, and at most 60 days.
do $$ begin
  begin insert into workflow_delegation (tenant_id, campus_id, delegator_id, delegate_id, role_key, ends_at)
    values ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000004', '13000000-0000-4000-8000-000000000005', 'principal', now() + interval '1 day');
    raise exception 'D1 failed: delegated a role not held';
  exception when check_violation then null; end;
  begin insert into workflow_delegation (tenant_id, campus_id, delegator_id, delegate_id, role_key, ends_at)
    values ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000003', '13000000-0000-4000-8000-000000000003', 'principal', now() + interval '1 day');
    raise exception 'D1 failed: delegated to oneself';
  exception when check_violation then null; end;
  begin insert into workflow_delegation (tenant_id, campus_id, delegator_id, delegate_id, role_key, ends_at)
    values ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000003', '13000000-0000-4000-8000-000000000004', 'principal', now() + interval '61 days');
    raise exception 'D1 failed: delegation longer than 60 days';
  exception when check_violation then null; end;
  raise notice 'D1 pass: holder, someone else, 60 days';
end $$;

-- D2: before the delegation, Sunita cannot decide; with it she can, the decision names who she stood in for, and chains do not work.
do $$ begin
  begin insert into workflow_decision (tenant_id, request_id, position, decider_id, decision) values
    ('10000000-0000-4000-8000-000000000001', '1d000000-0000-4000-8000-000000000002', 1, '13000000-0000-4000-8000-000000000004', 'APPROVED');
    raise exception 'D2 failed: decided without the role';
  exception when check_violation then null; end;
  insert into workflow_delegation (id, tenant_id, campus_id, delegator_id, delegate_id, role_key, ends_at) values
    ('1d000000-0000-4000-8000-0000000000d1', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000003', '13000000-0000-4000-8000-000000000004', 'principal', now() + interval '2 days');
  -- Nisha is not delegated: Sunita cannot pass it on.
  begin insert into workflow_delegation (tenant_id, campus_id, delegator_id, delegate_id, role_key, ends_at) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000004', '13000000-0000-4000-8000-000000000005', 'principal', now() + interval '1 day');
    raise exception 'D2 failed: a delegate delegated again';
  exception when check_violation then null; end;
  insert into workflow_decision (tenant_id, request_id, position, decider_id, decision) values
    ('10000000-0000-4000-8000-000000000001', '1d000000-0000-4000-8000-000000000002', 1, '13000000-0000-4000-8000-000000000004', 'APPROVED');
  if (select delegated_by from workflow_decision where request_id = '1d000000-0000-4000-8000-000000000002') is distinct from '13000000-0000-4000-8000-000000000003'::uuid then
    raise exception 'D2 failed: decision does not name the delegator'; end if;
  raise notice 'D2 pass: stands in, recorded, no chains';
end $$;

-- D3: a delegate never decides a request made by the person they stand in for.
do $$ begin
  begin insert into workflow_decision (tenant_id, request_id, position, decider_id, decision) values
    ('10000000-0000-4000-8000-000000000001', '1d000000-0000-4000-8000-000000000003', 1, '13000000-0000-4000-8000-000000000004', 'APPROVED');
    raise exception 'D3 failed: delegate approved the delegator''s own request';
  exception when check_violation then null; end;
  raise notice 'D3 pass: not the delegator''s own request';
end $$;

-- D4: ended delegations stop working, are never edited or deleted, and end only once.
do $$ begin
  update workflow_delegation set revoked_at = clock_timestamp() where id = '1d000000-0000-4000-8000-0000000000d1';
  if workflow_delegator('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000004', 'principal', '12000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000002') is not null then
    raise exception 'D4 failed: an ended delegation still works'; end if;
  begin update workflow_delegation set revoked_at = null where id = '1d000000-0000-4000-8000-0000000000d1'; raise exception 'D4 failed: delegation reopened';
  exception when check_violation then null; end;
  begin update workflow_delegation set ends_at = now() + interval '9 days' where id = '1d000000-0000-4000-8000-0000000000d1'; raise exception 'D4 failed: delegation edited';
  exception when check_violation or insufficient_privilege then null; end;
  begin delete from workflow_delegation; raise exception 'D4 failed: delegation deleted';
  exception when check_violation or insufficient_privilege then null; end;
  perform set_config('app.tenant_id', '10000000-0000-4000-8000-000000000002', true);
  if (select count(*) from workflow_delegation) <> 0 then raise exception 'D4 failed: another school sees delegations'; end if;
  raise notice 'D4 pass: ended, permanent, isolated';
end $$;
rollback;
