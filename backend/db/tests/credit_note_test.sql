-- B145 credit notes. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);
create temp table ids (k text primary key, v uuid);
grant all on ids to schoomano_app;
do $$ declare i uuid; t uuid := '10000000-0000-4000-8000-000000000001'; me uuid := '13000000-0000-4000-8000-000000000001';
begin
  insert into invoice (tenant_id, campus_id, academic_year_id, student_person_id, number, due_on, total_paise, issued_by)
    values (t, '12000000-0000-4000-8000-000000000001', '15000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000020', 'CN-TEST-1', current_date + 30, 100000, me) returning id into i;
  insert into invoice_line (tenant_id, invoice_id, description, amount_paise) values (t, i, 'Tuition', 100000);
  set constraints all immediate;
  insert into ids values ('i', i);
end $$;
set local role schoomano_app;

-- CN1: a credit lowers the total and numbers itself; it cannot exceed what is unpaid, clear the invoice, or be made on a closed one.
do $$ declare i uuid; t uuid := '10000000-0000-4000-8000-000000000001'; me uuid := '13000000-0000-4000-8000-000000000001'; tot bigint; num text;
begin
  select v into i from ids where k='i';
  begin insert into credit_note (tenant_id, invoice_id, number, amount_paise, reason, created_by) values (t, i, 'x', 100000, 'Waiver for all', me);
    raise exception 'CN1 failed: cleared the invoice'; exception when check_violation then null; end;
  begin insert into credit_note (tenant_id, invoice_id, number, amount_paise, reason, created_by) values (t, i, 'x', 100001, 'Waiver too big', me);
    raise exception 'CN1 failed: more than unpaid'; exception when check_violation then null; end;
  insert into credit_note (tenant_id, invoice_id, number, amount_paise, reason, created_by) values (t, i, 'x', 25000, 'Sibling waiver', me) returning number into num;
  if num <> 'CN-TEST-1/C1' then raise exception 'CN1 failed: number %', num; end if;
  select total_paise into tot from invoice where id = i;
  if tot <> 75000 then raise exception 'CN1 failed: total %', tot; end if;
  begin update invoice set total_paise = 1000 where id = i; raise exception 'CN1 failed: total edited directly';
  exception when check_violation or insufficient_privilege then null; end;
  reset role;
  begin update invoice set total_paise = 1000 where id = i; raise exception 'CN1 failed: total edited by owner';
  exception when check_violation then null; end;
  raise notice 'CN1 pass';
end $$;

-- CN2: with money already paid, the credit cannot go below it; credit equal to the unpaid part settles the invoice. Notes are kept.
do $$ declare i uuid; t uuid := '10000000-0000-4000-8000-000000000001'; me uuid := '13000000-0000-4000-8000-000000000001'; st text; c uuid;
begin
  select v into i from ids where k='i';
  insert into payment (tenant_id, invoice_id, amount_paise, method, status, created_by, completed_at) values (t, i, 30000, 'CASH', 'SUCCEEDED', me, now());
  begin insert into credit_note (tenant_id, invoice_id, number, amount_paise, reason, created_by) values (t, i, 'x', 50000, 'Too much credit', me);
    raise exception 'CN2 failed: below paid'; exception when check_violation then null; end;
  insert into credit_note (tenant_id, invoice_id, number, amount_paise, reason, created_by) values (t, i, 'x', 45000, 'Rest waived', me) returning id into c;
  select status into st from invoice where id = i;
  if st <> 'PAID' then raise exception 'CN2 failed: status %', st; end if;
  begin insert into credit_note (tenant_id, invoice_id, number, amount_paise, reason, created_by) values (t, i, 'x', 1000, 'After paid in full', me);
    raise exception 'CN2 failed: on a paid invoice'; exception when check_violation then null; end;
  begin update credit_note set amount_paise = 1 where id = c; raise exception 'CN2 failed: edited'; exception when check_violation or insufficient_privilege then null; end;
  begin delete from credit_note where id = c; raise exception 'CN2 failed: deleted'; exception when check_violation or insufficient_privilege then null; end;
  reset role;
  begin update credit_note set amount_paise = 1 where id = c; raise exception 'CN2 failed: edited by owner'; exception when check_violation then null; end;
  raise notice 'CN2 pass';
end $$;

-- CN3: a cancelled invoice takes no credit.
do $$ declare i uuid; t uuid := '10000000-0000-4000-8000-000000000001'; me uuid := '13000000-0000-4000-8000-000000000001';
begin
  reset role;
  set constraints all deferred;
  insert into invoice (tenant_id, campus_id, academic_year_id, student_person_id, number, due_on, total_paise, issued_by)
    values (t, '12000000-0000-4000-8000-000000000001', '15000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000020', 'CN-TEST-2', current_date + 30, 50000, me) returning id into i;
  insert into invoice_line (tenant_id, invoice_id, description, amount_paise) values (t, i, 'Tuition', 50000);
  set constraints all immediate;
  update invoice set status = 'CANCELLED', cancelled_at = now(), cancel_reason = 'Issued in error' where id = i;
  begin insert into credit_note (tenant_id, invoice_id, number, amount_paise, reason, created_by) values (t, i, 'x', 1000, 'On a cancelled one', me);
    raise exception 'CN3 failed: cancelled invoice'; exception when check_violation then null; end;
  raise notice 'CN3 pass';
end $$;
rollback;
\echo credit_note_test OK
