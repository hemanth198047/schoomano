-- B152 partial payments and goods received. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
insert into budget (id, tenant_id, campus_id, academic_year_id, category, amount_paise) values
  ('1b000000-0000-4000-8000-000000000011', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001',
   '15000000-0000-4000-8000-000000000001', 'Partial pay (test)', 1000000);
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);
create temp table ids (k text primary key, v uuid);
grant all on ids to schoomano_app;

-- PP1: payments add up to the amount; each needs an approved request; the request is PAID only when they add up exactly.
do $$ declare r uuid; t uuid := '10000000-0000-4000-8000-000000000001'; me uuid := '13000000-0000-4000-8000-000000000001';
begin
  insert into purchase_request (tenant_id, campus_id, academic_year_id, budget_id, title, amount_paise, requested_by) values
    (t, '12000000-0000-4000-8000-000000000001', '15000000-0000-4000-8000-000000000001', '1b000000-0000-4000-8000-000000000011', 'Projector', 100000, '13000000-0000-4000-8000-000000000002') returning id into r;
  insert into ids values ('r', r);
  update purchase_request set status = 'APPROVED', decided_by = me where id = r;
  insert into vendor_payment (tenant_id, request_id, amount_paise, paid_on, reference, paid_by) values (t, r, 40000, current_date, 'ADV-1', me);
  begin update purchase_request set status = 'PAID' where id = r; raise exception 'PP1 failed: marked paid with part paid';
  exception when check_violation then null; end;
  begin insert into vendor_payment (tenant_id, request_id, amount_paise, paid_on, reference, paid_by) values (t, r, 60001, current_date, 'ADV-2', me);
    raise exception 'PP1 failed: payments beyond the amount'; exception when check_violation then null; end;
  insert into vendor_payment (tenant_id, request_id, amount_paise, paid_on, reference, paid_by) values (t, r, 60000, current_date, 'FINAL', me);
  update purchase_request set status = 'PAID' where id = r;
  begin insert into vendor_payment (tenant_id, request_id, amount_paise, paid_on, reference, paid_by) values (t, r, 1, current_date, 'LATE', me);
    raise exception 'PP1 failed: paid after settled'; exception when check_violation then null; end;
  raise notice 'PP1 pass';
end $$;

-- PP2: goods received count against the request, never beyond it, only once it is approved, never in the future, and are permanent.
do $$ declare r uuid; q uuid; t uuid := '10000000-0000-4000-8000-000000000001'; me uuid := '13000000-0000-4000-8000-000000000001';
begin
  select v into r from ids where k = 'r';
  insert into purchase_request (tenant_id, campus_id, academic_year_id, budget_id, title, amount_paise, requested_by) values
    (t, '12000000-0000-4000-8000-000000000001', '15000000-0000-4000-8000-000000000001', '1b000000-0000-4000-8000-000000000011', 'Chairs', 50000, '13000000-0000-4000-8000-000000000002') returning id into q;
  begin insert into goods_receipt (tenant_id, request_id, value_paise, received_on, note, received_by) values (t, q, 100, current_date, 'Early delivery', me);
    raise exception 'PP2 failed: received before approval'; exception when check_violation then null; end;
  update purchase_request set status = 'APPROVED', decided_by = me where id = q;
  begin insert into goods_receipt (tenant_id, request_id, value_paise, received_on, note, received_by) values (t, q, 100, current_date + 1, 'Tomorrow', me);
    raise exception 'PP2 failed: future day'; exception when check_violation then null; end;
  insert into goods_receipt (tenant_id, request_id, value_paise, received_on, note, received_by) values (t, q, 30000, current_date, '30 chairs', me);
  begin insert into goods_receipt (tenant_id, request_id, value_paise, received_on, note, received_by) values (t, q, 20001, current_date, 'Too many', me);
    raise exception 'PP2 failed: more than the request'; exception when check_violation then null; end;
  insert into goods_receipt (tenant_id, request_id, value_paise, received_on, note, received_by) values (t, q, 20000, current_date, 'Last 20 chairs', me);
  -- a paid request can still have goods received against it
  insert into goods_receipt (tenant_id, request_id, value_paise, received_on, note, received_by) values (t, r, 100000, current_date, 'Projector', me);
  raise notice 'PP2 pass';
end $$;
reset role;
do $$ begin
  begin update goods_receipt set value_paise = 1; raise exception 'PP2 failed: receipt edited'; exception when check_violation then null; end;
  begin delete from goods_receipt; raise exception 'PP2 failed: receipt deleted'; exception when check_violation then null; end;
  raise notice 'PP2b pass';
end $$;
rollback;
\echo partial_payment_test OK
