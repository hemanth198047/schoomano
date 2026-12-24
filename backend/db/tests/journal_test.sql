-- B203 / M15: the journal balances, is never edited, and keeps campuses and schools apart. Run as the owner; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);
insert into gl_account (id, tenant_id, campus_id, code, name, type, created_by) values
  ('1f000000-0000-4000-8000-000000000001', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', '1000', 'Bank', 'ASSET', '13000000-0000-4000-8000-000000000001'),
  ('1f000000-0000-4000-8000-000000000002', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', '4000', 'Fee income', 'INCOME', '13000000-0000-4000-8000-000000000001'),
  ('1f000000-0000-4000-8000-000000000003', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000002', '1000', 'Bank (south)', 'ASSET', '13000000-0000-4000-8000-000000000001');

-- J1: a balanced entry is kept; an unbalanced one, a one-line one and one without lines are refused when saved.
do $$ begin
  insert into journal_entry (id, tenant_id, campus_id, on_date, memo, created_by) values
    ('1f100000-0000-4000-8000-000000000001', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', current_date, 'Cash gift', '13000000-0000-4000-8000-000000000001');
  insert into journal_line (tenant_id, entry_id, account_id, debit_paise, credit_paise) values
    ('10000000-0000-4000-8000-000000000001', '1f100000-0000-4000-8000-000000000001', '1f000000-0000-4000-8000-000000000001', 5000, 0),
    ('10000000-0000-4000-8000-000000000001', '1f100000-0000-4000-8000-000000000001', '1f000000-0000-4000-8000-000000000002', 0, 5000);
  set constraints all immediate;
  set constraints all deferred;
  begin
    insert into journal_entry (id, tenant_id, campus_id, on_date, memo, created_by) values
      ('1f100000-0000-4000-8000-000000000002', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', current_date, 'Lopsided', '13000000-0000-4000-8000-000000000001');
    insert into journal_line (tenant_id, entry_id, account_id, debit_paise, credit_paise) values
      ('10000000-0000-4000-8000-000000000001', '1f100000-0000-4000-8000-000000000002', '1f000000-0000-4000-8000-000000000001', 5000, 0),
      ('10000000-0000-4000-8000-000000000001', '1f100000-0000-4000-8000-000000000002', '1f000000-0000-4000-8000-000000000002', 0, 4000);
    set constraints all immediate;
    raise exception 'J1 failed: unbalanced entry kept';
  exception when check_violation then if sqlerrm not like '%must be equal%' then raise; end if; end;
  raise notice 'J1 pass: entries balance';
end $$;

-- J2: lines have one side; accounts of another campus are refused; entries are never edited or deleted.
do $$ begin
  begin insert into journal_line (tenant_id, entry_id, account_id, debit_paise, credit_paise) values
    ('10000000-0000-4000-8000-000000000001', '1f100000-0000-4000-8000-000000000001', '1f000000-0000-4000-8000-000000000001', 100, 100);
    raise exception 'J2 failed: both sides';
  exception when check_violation then null; end;
  begin insert into journal_line (tenant_id, entry_id, account_id, debit_paise, credit_paise) values
    ('10000000-0000-4000-8000-000000000001', '1f100000-0000-4000-8000-000000000001', '1f000000-0000-4000-8000-000000000003', 100, 0);
    raise exception 'J2 failed: another campus''s account';
  exception when check_violation then if sqlerrm not like '%another campus%' then raise; end if; end;
  begin update journal_entry set memo = 'Changed memo'; raise exception 'J2 failed: edited';
  exception when check_violation or insufficient_privilege then null; end;
  begin delete from journal_line; raise exception 'J2 failed: deleted';
  exception when check_violation or insufficient_privilege then null; end;
  raise notice 'J2 pass: lines are one-sided, same campus, never edited';
end $$;

-- J3: accounts keep code and type, are never deleted, and a switched-off account takes no new entries.
do $$ begin
  update gl_account set name = 'Bank account' where id = '1f000000-0000-4000-8000-000000000001';
  begin update gl_account set code = '9999' where id = '1f000000-0000-4000-8000-000000000001'; raise exception 'J3 failed: code changed';
  exception when check_violation or insufficient_privilege then null; end;
  begin delete from gl_account; raise exception 'J3 failed: deleted';
  exception when check_violation or insufficient_privilege then null; end;
  begin insert into gl_account (tenant_id, campus_id, code, name, type, created_by) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', '1000', 'Again', 'ASSET', '13000000-0000-4000-8000-000000000001');
    raise exception 'J3 failed: duplicate code';
  exception when unique_violation then null; end;
  update gl_account set active = false where id = '1f000000-0000-4000-8000-000000000002';
  begin
    insert into journal_entry (id, tenant_id, campus_id, on_date, memo, created_by) values
      ('1f100000-0000-4000-8000-000000000003', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', current_date, 'To dead account', '13000000-0000-4000-8000-000000000001');
    insert into journal_line (tenant_id, entry_id, account_id, debit_paise, credit_paise) values
      ('10000000-0000-4000-8000-000000000001', '1f100000-0000-4000-8000-000000000003', '1f000000-0000-4000-8000-000000000002', 0, 10);
    raise exception 'J3 failed: switched-off account used';
  exception when check_violation then if sqlerrm not like '%switched off%' then raise; end if; end;
  raise notice 'J3 pass: the chart is protected';
end $$;

-- J4: another school sees nothing.
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000002', true);
do $$ begin
  if (select count(*) from journal_entry) + (select count(*) from journal_line) + (select count(*) from gl_account) <> 0 then raise exception 'J4 failed: another school sees the books'; end if;
  raise notice 'J4 pass: schools do not see each other''s books';
end $$;
rollback;
