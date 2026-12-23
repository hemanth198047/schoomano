-- B174 bank lines and matching. Run as the schema owner after migrations + dev seeds; rolls back.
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
create function pg_temp.line(amt bigint, d text) returns uuid language sql as $$
  insert into bank_line (tenant_id, campus_id, on_date, description, amount_paise, dedupe_key, created_by)
  values ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', '2026-12-10', 'ZZ ' || d, amt, md5(d || amt::text), '13000000-0000-4000-8000-000000000001') returning id $$;

-- BL1: a line matches a payment of the same amount and direction, once; unmatching frees both.
do $$ declare i uuid; p uuid; l uuid; l2 uuid; begin
  i := pg_temp.inv(250000); p := pg_temp.cash(i, 250000);
  l := pg_temp.line(250000, 'a'); l2 := pg_temp.line(250000, 'b');
  update bank_line set matched_kind = 'PAYMENT', matched_id = p, matched_by = '13000000-0000-4000-8000-000000000001', matched_at = now() where id = l;
  begin update bank_line set matched_kind = 'PAYMENT', matched_id = p, matched_by = '13000000-0000-4000-8000-000000000001', matched_at = now() where id = l2;
    raise exception 'BL1 failed: one payment matched twice';
  exception when unique_violation then null; end;
  begin update bank_line set matched_kind = 'PAYMENT', matched_id = p, matched_by = '13000000-0000-4000-8000-000000000001', matched_at = now() where id = l;
    raise exception 'BL1 failed: matched again without unmatching';
  exception when check_violation then null; end;
  update bank_line set matched_kind = null, matched_id = null, matched_by = null, matched_at = null where id = l;
  update bank_line set matched_kind = 'PAYMENT', matched_id = p, matched_by = '13000000-0000-4000-8000-000000000001', matched_at = now() where id = l2;
  raise notice 'BL1 pass: one line per payment';
end $$;

-- BL2: the amount, the direction and the record must agree; lines are never edited or removed.
do $$ declare i uuid; p uuid; wrong uuid; neg uuid; begin
  i := pg_temp.inv(90000); p := pg_temp.cash(i, 90000);
  wrong := pg_temp.line(80000, 'c'); neg := pg_temp.line(-90000, 'd');
  begin update bank_line set matched_kind = 'PAYMENT', matched_id = p, matched_by = '13000000-0000-4000-8000-000000000001', matched_at = now() where id = wrong;
    raise exception 'BL2 failed: wrong amount matched';
  exception when check_violation then null; end;
  begin update bank_line set matched_kind = 'PAYMENT', matched_id = p, matched_by = '13000000-0000-4000-8000-000000000001', matched_at = now() where id = neg;
    raise exception 'BL2 failed: money out matched to money in';
  exception when check_violation then null; end;
  begin update bank_line set matched_kind = 'PAYMENT', matched_id = gen_random_uuid(), matched_by = '13000000-0000-4000-8000-000000000001', matched_at = now() where id = wrong;
    raise exception 'BL2 failed: missing record matched';
  exception when check_violation then null; end;
  begin update bank_line set amount_paise = 90000 where id = wrong; raise exception 'BL2 failed: edited';
  exception when insufficient_privilege then null; end;
  begin delete from bank_line where id = wrong; raise exception 'BL2 failed: deleted';
  exception when insufficient_privilege then null; end;
  raise notice 'BL2 pass: matches must agree';
end $$;

-- BL3: a refund is money out and matches a negative line.
do $$ declare i uuid; p uuid; r uuid; l uuid; begin
  i := pg_temp.inv(60000); p := pg_temp.cash(i, 60000);
  insert into payment_refund (tenant_id, payment_id, invoice_id, amount_paise, method, reason, refunded_by)
  values ('10000000-0000-4000-8000-000000000001', p, i, 20000, 'CASH', 'Child left the school', '13000000-0000-4000-8000-000000000001') returning id into r;
  l := pg_temp.line(-20000, 'e');
  update bank_line set matched_kind = 'REFUND', matched_id = r, matched_by = '13000000-0000-4000-8000-000000000001', matched_at = now() where id = l;
  raise notice 'BL3 pass: refunds match money out';
end $$;
rollback;
