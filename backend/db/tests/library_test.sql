-- B208: library loans respect copies, campus membership, renewals and are kept. Owner run; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);
do $$
declare i uuid; l uuid;
begin
  insert into library_item (tenant_id, campus_id, title, copies, created_by)
  values ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'DB book', 1, '13000000-0000-4000-8000-000000000010') returning id into i;
  insert into library_loan (tenant_id, item_id, borrower_id, issued_on, due_on, issued_by)
  values ('10000000-0000-4000-8000-000000000001', i, '13000000-0000-4000-8000-000000000020', current_date, current_date + 14, '13000000-0000-4000-8000-000000000010') returning id into l;
  raise notice 'L1 pass: an enrolled child borrows the only copy';
  begin insert into library_loan (tenant_id, item_id, borrower_id, issued_on, due_on, issued_by)
    values ('10000000-0000-4000-8000-000000000001', i, '13000000-0000-4000-8000-000000000020', current_date, current_date + 14, '13000000-0000-4000-8000-000000000010');
    raise exception 'L2 failed: no copy left';
  exception when check_violation then if sqlerrm not like '%no copy%' then raise; end if; end;
  raise notice 'L2 pass: no loan beyond the copies held';
  begin insert into library_loan (tenant_id, item_id, borrower_id, issued_on, due_on, issued_by)
    values ('10000000-0000-4000-8000-000000000001', i, '13000000-0000-4000-8000-000000000021', current_date, current_date + 14, '13000000-0000-4000-8000-000000000010');
    raise exception 'L3 failed: stranger borrowed';
  exception when check_violation then if sqlerrm not like '%not a student or staff%' then raise; end if; end;
  raise notice 'L3 pass: only members of the campus borrow';
  update library_loan set due_on = due_on + 7, renewals = 1 where id = l;
  update library_loan set due_on = due_on + 7, renewals = 2 where id = l;
  begin update library_loan set due_on = due_on + 7, renewals = 3 where id = l; raise exception 'L4 failed';
  exception when check_violation then null; end;
  raise notice 'L4 pass: two renewals at most';
  begin update library_item set copies = 1 where id = i; update library_item set copies = 1, active = true where id = i; end;
  update library_loan set returned_on = current_date, returned_by = '13000000-0000-4000-8000-000000000010' where id = l;
  begin update library_loan set due_on = due_on + 1, renewals = 2 where id = l; raise exception 'L5 failed';
  exception when check_violation then null; end;
  begin delete from library_loan where id = l; raise exception 'L6 failed';
  exception when check_violation or insufficient_privilege then null; end;
  raise notice 'L5 pass: a returned loan is closed and kept';
  update library_item set active = false where id = i;
  begin insert into library_loan (tenant_id, item_id, borrower_id, issued_on, due_on, issued_by)
    values ('10000000-0000-4000-8000-000000000001', i, '13000000-0000-4000-8000-000000000020', current_date, current_date + 14, '13000000-0000-4000-8000-000000000010');
    raise exception 'L7 failed';
  exception when check_violation then if sqlerrm not like '%withdrawn%' then raise; end if; end;
  raise notice 'L7 pass: withdrawn titles are not lent';
end $$;
rollback;
