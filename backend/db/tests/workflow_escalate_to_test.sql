-- B182 named escalation person on a chain. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- EN1: the person must exist in this school; once drafted the choice cannot be changed by the application.
do $$ begin
  insert into workflow_definition (id, tenant_id, campus_id, chain_key, version, name, created_by, escalate_to) values
    ('1f000000-0000-4000-8000-000000000001', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'named-esc', 1, 'Named escalation',
     '13000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000004');
  begin insert into workflow_definition (tenant_id, campus_id, chain_key, version, name, created_by, escalate_to) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'named-esc2', 1, 'Unknown person', '13000000-0000-4000-8000-000000000001', gen_random_uuid());
    raise exception 'EN1 failed: unknown person accepted';
  exception when foreign_key_violation then null; end;
  begin update workflow_definition set escalate_to = '13000000-0000-4000-8000-000000000005' where id = '1f000000-0000-4000-8000-000000000001';
    raise exception 'EN1 failed: escalation person changed';
  exception when insufficient_privilege then null; end;
  if (select escalate_to from workflow_definition where id = '1f000000-0000-4000-8000-000000000001') <> '13000000-0000-4000-8000-000000000004'::uuid then
    raise exception 'EN1 failed: not stored'; end if;
  raise notice 'EN1 pass: a real person, fixed at drafting';
end $$;
rollback;
