-- B196 / M26: triggers open requests for overdue compliance items and invoices, once each. Run as the owner; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
insert into workflow_definition (id, tenant_id, campus_id, chain_key, version, name, created_by, status, published_at) values
  ('1d000000-0000-4000-8000-000000000001', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'trig-chain', 1, 'Overdue review', '13000000-0000-4000-8000-000000000001', 'DRAFT', null);
insert into workflow_step (tenant_id, definition_id, position, role_key, label) values
  ('10000000-0000-4000-8000-000000000001', '1d000000-0000-4000-8000-000000000001', 1, 'principal', 'Principal');
update workflow_definition set status = 'PUBLISHED', published_at = now() where id = '1d000000-0000-4000-8000-000000000001';
insert into compliance_item (id, tenant_id, campus_id, title, category, owner_name, next_due_on, created_by) values
  ('1d100000-0000-4000-8000-000000000001', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'Fire drill', 'FIRE_SAFETY', 'Asha', current_date - 3, '13000000-0000-4000-8000-000000000001'),
  ('1d100000-0000-4000-8000-000000000002', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'Not yet due', 'FIRE_SAFETY', 'Asha', current_date + 10, '13000000-0000-4000-8000-000000000001');
insert into invoice (id, tenant_id, campus_id, academic_year_id, student_person_id, number, due_on, total_paise, paid_paise, status, issued_by) values
  ('1d200000-0000-4000-8000-000000000001', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', '15000000-0000-4000-8000-000000000001',
   '13000000-0000-4000-8000-000000000020', 'TRIG-1', current_date - 40, 500000, 0, 'ISSUED', '13000000-0000-4000-8000-000000000001'),
  ('1d200000-0000-4000-8000-000000000002', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', '15000000-0000-4000-8000-000000000001',
   '13000000-0000-4000-8000-000000000020', 'TRIG-2', current_date - 5, 500000, 0, 'ISSUED', '13000000-0000-4000-8000-000000000001');
insert into invoice_line (tenant_id, invoice_id, description, amount_paise) values
  ('10000000-0000-4000-8000-000000000001', '1d200000-0000-4000-8000-000000000001', 'Tuition', 500000),
  ('10000000-0000-4000-8000-000000000001', '1d200000-0000-4000-8000-000000000002', 'Tuition', 500000);
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- G1: a trigger needs a chain of the campus, is limited to 5, and is never edited.
do $$ begin
  begin insert into workflow_trigger (tenant_id, campus_id, event, chain_key, created_by) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'COMPLIANCE_OVERDUE', 'no-such-chain', '13000000-0000-4000-8000-000000000001');
    raise exception 'G1 failed: a trigger for an unknown chain';
  exception when check_violation then null; end;
  insert into workflow_trigger (id, tenant_id, campus_id, event, chain_key, created_by) values
    ('1d300000-0000-4000-8000-000000000001', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'COMPLIANCE_OVERDUE', 'trig-chain', '13000000-0000-4000-8000-000000000001');
  begin insert into workflow_trigger (tenant_id, campus_id, event, chain_key, created_by) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'COMPLIANCE_OVERDUE', 'trig-chain', '13000000-0000-4000-8000-000000000001');
    raise exception 'G1 failed: the same trigger twice';
  exception when unique_violation then null; end;
  begin update workflow_trigger set after_days = 9 where id = '1d300000-0000-4000-8000-000000000001';
    raise exception 'G1 failed: edited';
  exception when check_violation or insufficient_privilege then null; end;
  raise notice 'G1 pass: triggers are checked and fixed';
end $$;

-- G2: one request per overdue item, none for items not yet due, and none again on the next pass.
do $$ declare n int; begin
  select count(*) into n from workflow_triggers_run();
  if n <> 1 then raise exception 'G2 failed: % requests opened for compliance', n; end if;
  if (select subject from workflow_request where subject like 'Overdue: %') <> 'Overdue: Fire drill' then raise exception 'G2 failed: wrong request'; end if;
  if (select requester_id from workflow_request where subject = 'Overdue: Fire drill') <> '13000000-0000-4000-8000-000000000001' then raise exception 'G2 failed: requester'; end if;
  select count(*) into n from workflow_triggers_run();
  if n <> 0 then raise exception 'G2 failed: opened again (%)', n; end if;
  raise notice 'G2 pass: once per overdue item';
end $$;

-- G3: an invoice trigger waits for its number of days and opens one request per invoice.
do $$ declare n int; begin
  insert into workflow_trigger (tenant_id, campus_id, event, chain_key, after_days, created_by) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'INVOICE_OVERDUE', 'trig-chain', 30, '13000000-0000-4000-8000-000000000001');
  select count(*) into n from workflow_triggers_run();
  if n <> 1 then raise exception 'G3 failed: % invoice requests', n; end if;
  if not exists (select 1 from workflow_request where subject = 'Overdue invoice TRIG-1' and details like '%5000 rupees%') then raise exception 'G3 failed: wrong invoice request'; end if;
  select count(*) into n from workflow_triggers_run();
  if n <> 0 then raise exception 'G3 failed: opened again'; end if;
  update workflow_trigger set retired_at = now() where event = 'INVOICE_OVERDUE';
  raise notice 'G3 pass: invoices follow their own wait';
end $$;
rollback;
