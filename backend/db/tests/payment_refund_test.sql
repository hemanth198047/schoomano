-- B123 refunds. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

create function pg_temp.inv(total bigint) returns uuid language plpgsql as $$
declare v_id uuid;
begin
  insert into invoice (tenant_id, campus_id, academic_year_id, student_person_id, number, due_on, total_paise, issued_by)
  values ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', '15000000-0000-4000-8000-000000000001',
          '13000000-0000-4000-8000-000000000020', fee_next_invoice_number('15000000-0000-4000-8000-000000000001'),
          '2026-12-31', total, '13000000-0000-4000-8000-000000000001') returning id into v_id;
  insert into invoice_line (tenant_id, invoice_id, description, amount_paise) values ('10000000-0000-4000-8000-000000000001', v_id, 'Tuition', total);
  return v_id;
end $$;
create function pg_temp.cash(inv uuid, amt bigint) returns uuid language sql as $$
  insert into payment (tenant_id, invoice_id, amount_paise, method, status, created_by, completed_at)
  values ('10000000-0000-4000-8000-000000000001', inv, amt, 'CASH', 'SUCCEEDED', '13000000-0000-4000-8000-000000000001', now()) returning id $$;
create function pg_temp.refund(pay uuid, inv uuid, amt bigint, m text default 'CASH', ref text default null) returns uuid language sql as $$
  insert into payment_refund (tenant_id, payment_id, invoice_id, amount_paise, method, reference, reason, refunded_by)
  values ('10000000-0000-4000-8000-000000000001', pay, inv, amt, m, ref, 'Child left the school', '13000000-0000-4000-8000-000000000001') returning id $$;
create function pg_temp.st(inv uuid) returns text language sql as $$ select status || ':' || paid_paise from invoice where id = inv $$;

-- RF1: a refund lowers what the invoice shows as paid, and a later payment can use the room it frees.
do $$ declare i uuid; p uuid; q uuid; begin
  i := pg_temp.inv(100000); p := pg_temp.cash(i, 100000);
  if pg_temp.st(i) <> 'PAID:100000' then raise exception 'RF1 failed: not paid %', pg_temp.st(i); end if;
  perform pg_temp.refund(p, i, 30000);
  if pg_temp.st(i) <> 'PARTIALLY_PAID:70000' then raise exception 'RF1 failed: after part refund %', pg_temp.st(i); end if;
  q := pg_temp.cash(i, 30000);
  if pg_temp.st(i) <> 'PAID:100000' then raise exception 'RF1 failed: after repay %', pg_temp.st(i); end if;
  begin perform pg_temp.cash(i, 1); raise exception 'RF1 failed: overpaid';
  exception when check_violation then null; end;
  perform pg_temp.refund(p, i, 70000); perform pg_temp.refund(q, i, 30000);
  if pg_temp.st(i) <> 'ISSUED:0' then raise exception 'RF1 failed: fully refunded %', pg_temp.st(i); end if;
  raise notice 'RF1 pass';
end $$;

-- RF2: refunds never exceed the payment, need a reference for cheque or bank, and are never changed.
do $$ declare i uuid; p uuid; r uuid; begin
  i := pg_temp.inv(100000); perform pg_temp.cash(i, 50000); p := pg_temp.cash(i, 50000); r := pg_temp.refund(p, i, 20000);
  begin perform pg_temp.refund(p, i, 30001); raise exception 'RF2 failed: more than the payment';
  exception when check_violation then null; end;
  perform pg_temp.refund(p, i, 30000);
  begin perform pg_temp.refund(p, i, 1); raise exception 'RF2 failed: refunded a spent payment';
  exception when check_violation then null; end;
  i := pg_temp.inv(50000); p := pg_temp.cash(i, 50000);
  begin perform pg_temp.refund(p, i, 100, 'CHEQUE'); raise exception 'RF2 failed: cheque without number';
  exception when check_violation then null; end;
  perform pg_temp.refund(p, i, 100, 'CHEQUE', '000123');
  begin update payment_refund set amount_paise = 1 where id = r; raise exception 'RF2 failed: edited';
  exception when insufficient_privilege then null; end;
  reset role;
  begin update payment_refund set amount_paise = 1 where id = r; raise exception 'RF2 failed: edited by owner';
  exception when check_violation then null; end;
  begin delete from payment_refund where id = r; raise exception 'RF2 failed: deleted by owner';
  exception when check_violation then null; end;
  set local role schoomano_app;
  perform set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);
  raise notice 'RF2 pass';
end $$;

-- RF3: a refund must name the payment's own invoice and a payment that was actually taken.
do $$ declare a uuid; b uuid; p uuid; pend uuid; begin
  a := pg_temp.inv(10000); b := pg_temp.inv(10000); p := pg_temp.cash(a, 10000); perform pg_temp.cash(b, 10000);
  begin perform pg_temp.refund(p, b, 100); raise exception 'RF3 failed: wrong invoice';
  exception when check_violation then null; end;
  insert into payment (tenant_id, invoice_id, amount_paise, method, status, gateway_order_id, created_by)
  values ('10000000-0000-4000-8000-000000000001', b, 500, 'GATEWAY', 'PENDING', 'order_rf3', '13000000-0000-4000-8000-000000000010') returning id into pend;
  begin perform pg_temp.refund(pend, b, 100); raise exception 'RF3 failed: refunded a pending payment';
  exception when check_violation then null; end;
  raise notice 'RF3 pass';
end $$;

-- RF4: another school cannot see or add refunds.
do $$ declare i uuid; p uuid; begin
  i := pg_temp.inv(10000); p := pg_temp.cash(i, 10000); perform pg_temp.refund(p, i, 100);
  perform set_config('app.tenant_id', '20000000-0000-4000-8000-000000000001', true);
  if (select count(*) from payment_refund) <> 0 then raise exception 'RF4 failed: other school sees refunds'; end if;
  perform set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);
  raise notice 'RF4 pass';
end $$;
rollback;
\echo payment_refund_test OK
