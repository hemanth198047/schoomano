-- B119 late fee rule. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
insert into fee_head (id, tenant_id, campus_id, code, name) values
  ('1f500000-0000-4000-8000-000000000001', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'LATE', 'Late fee'),
  ('1f500000-0000-4000-8000-000000000002', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000002', 'LATE-O', 'Other campus late fee'),
  ('1f500000-0000-4000-8000-000000000003', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'LATE-R', 'Retired late fee');
update fee_head set status = 'RETIRED' where id = '1f500000-0000-4000-8000-000000000003';
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- LR1: real money and a sensible grace; the head must be this campus's and in use, on first setting and on change.
do $$ begin
  begin insert into fee_late_rule (tenant_id, campus_id, fee_head_id, grace_days, amount_paise, updated_by) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', '1f500000-0000-4000-8000-000000000001', 5, 0, '13000000-0000-4000-8000-000000000001');
    raise exception 'LR1 failed: zero amount';
  exception when check_violation then null; end;
  begin insert into fee_late_rule (tenant_id, campus_id, fee_head_id, grace_days, amount_paise, updated_by) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', '1f500000-0000-4000-8000-000000000001', 90, 5000, '13000000-0000-4000-8000-000000000001');
    raise exception 'LR1 failed: 90 grace days';
  exception when check_violation then null; end;
  begin insert into fee_late_rule (tenant_id, campus_id, fee_head_id, grace_days, amount_paise, updated_by) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', '1f500000-0000-4000-8000-000000000002', 5, 5000, '13000000-0000-4000-8000-000000000001');
    raise exception 'LR1 failed: head of another campus';
  exception when check_violation then null; end;
  begin insert into fee_late_rule (tenant_id, campus_id, fee_head_id, grace_days, amount_paise, updated_by) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', '1f500000-0000-4000-8000-000000000003', 5, 5000, '13000000-0000-4000-8000-000000000001');
    raise exception 'LR1 failed: retired head';
  exception when check_violation then null; end;
  insert into fee_late_rule (tenant_id, campus_id, fee_head_id, grace_days, amount_paise, updated_by) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', '1f500000-0000-4000-8000-000000000001', 5, 5000, '13000000-0000-4000-8000-000000000001');
  begin insert into fee_late_rule (tenant_id, campus_id, fee_head_id, grace_days, amount_paise, updated_by) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', '1f500000-0000-4000-8000-000000000001', 7, 6000, '13000000-0000-4000-8000-000000000001');
    raise exception 'LR1 failed: second rule for a campus';
  exception when unique_violation then null; end;
  begin update fee_late_rule set fee_head_id = '1f500000-0000-4000-8000-000000000003' where campus_id = '12000000-0000-4000-8000-000000000001';
    raise exception 'LR1 failed: changed to a retired head';
  exception when check_violation then null; end;
  update fee_late_rule set grace_days = 10, amount_paise = 7500 where campus_id = '12000000-0000-4000-8000-000000000001';
  raise notice 'LR1 pass: late fee rule';
end $$;
rollback;
