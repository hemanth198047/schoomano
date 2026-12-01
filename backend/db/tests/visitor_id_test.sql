-- B108 which kind of ID the gate checked. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- VI1: only a known kind of ID is kept (no free text, so no number slips in), it is optional, and it cannot be edited later.
do $$ declare v uuid; begin
  insert into visitor_visit (tenant_id, campus_id, visitor_name, purpose, checked_in_by, id_checked) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'Checked Visitor', 'Parent meeting',
     '13000000-0000-4000-8000-000000000001', 'AADHAAR') returning id into v;
  insert into visitor_visit (tenant_id, campus_id, visitor_name, purpose, checked_in_by) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'Unchecked Visitor', 'Delivery',
     '13000000-0000-4000-8000-000000000001');
  begin insert into visitor_visit (tenant_id, campus_id, visitor_name, purpose, checked_in_by, id_checked) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'Number Visitor', 'Delivery',
     '13000000-0000-4000-8000-000000000001', '1234 5678 9012');
    raise exception 'VI1 failed: an ID number was accepted';
  exception when check_violation then null; end;
  begin update visitor_visit set id_checked = 'PASSPORT' where id = v;
    raise exception 'VI1 failed: ID kind edited after check-in';
  exception when check_violation or insufficient_privilege then null; end;
  raise notice 'VI1 pass: only a kind of ID is kept';
end $$;
rollback;
