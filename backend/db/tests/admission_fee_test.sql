-- B168 admission fees. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
insert into admission_application (id, tenant_id, campus_id, academic_year_id, grade_level_id, child_given_name, guardian_given_name, guardian_mobile_e164, source, created_by)
  select '4a000000-0000-4000-8000-0000000000f3', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', '15000000-0000-4000-8000-000000000001',
         g.id, 'Fee Child', 'Guardian', '+919800011144', 'PHONE', '13000000-0000-4000-8000-000000000002'
    from grade_level g join programme p on p.id = g.programme_id where p.campus_id = '12000000-0000-4000-8000-000000000001' limit 1;
create function pg_temp.fee(amt bigint default 50000) returns uuid language sql as $$
  insert into admission_fee (tenant_id, application_id, amount_paise, created_by)
  values ('10000000-0000-4000-8000-000000000001', '4a000000-0000-4000-8000-0000000000f3', amt, '13000000-0000-4000-8000-000000000002') returning id $$;
grant execute on function pg_temp.fee(bigint) to schoomano_app;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- AF1: one fee per application, a sensible amount; it can change while due.
do $$ declare f uuid; begin
  begin perform pg_temp.fee(5); raise exception 'AF1 failed: tiny amount'; exception when check_violation then null; end;
  f := pg_temp.fee(50000);
  begin perform pg_temp.fee(60000); raise exception 'AF1 failed: second fee'; exception when unique_violation then null; end;
  update admission_fee set amount_paise = 75000 where id = f;
  raise notice 'AF1 pass';
end $$;

-- AF2: paid needs a method, waived needs a reason; a settled fee is final and never deleted.
do $$ declare f uuid; me uuid := '13000000-0000-4000-8000-000000000002'; today date := (now() at time zone 'Asia/Kolkata')::date; begin
  select id into f from admission_fee;
  begin update admission_fee set status = 'PAID', closed_on = today, closed_by = me where id = f; raise exception 'AF2 failed: paid without method';
  exception when check_violation then null; end;
  begin update admission_fee set status = 'WAIVED', closed_on = today, closed_by = me where id = f; raise exception 'AF2 failed: waived without reason';
  exception when check_violation then null; end;
  begin update admission_fee set status = 'PAID', method = 'CASH', closed_on = today + 1, closed_by = me where id = f; raise exception 'AF2 failed: future day';
  exception when check_violation then null; end;
  update admission_fee set status = 'PAID', method = 'UPI', reference = 'UPI123', closed_on = today, closed_by = me where id = f;
  begin update admission_fee set status = 'WAIVED', method = null, reference = null, waive_reason = 'Changed my mind', closed_on = today, closed_by = me where id = f;
    raise exception 'AF2 failed: settled twice'; exception when check_violation then null; end;
  begin delete from admission_fee where id = f; raise exception 'AF2 failed: deleted'; exception when check_violation or insufficient_privilege then null; end;
  raise notice 'AF2 pass';
end $$;

-- AF3: a closed application takes no new fee; another school sees none.
do $$ begin
  reset role;
  insert into admission_application (id, tenant_id, campus_id, academic_year_id, grade_level_id, child_given_name, guardian_given_name, guardian_mobile_e164, source, status, created_by)
    select '4a000000-0000-4000-8000-0000000000f4', tenant_id, campus_id, academic_year_id, grade_level_id, 'Closed Child', 'Guardian', '+919800011155', 'PHONE', 'WITHDRAWN', created_by
      from admission_application where id = '4a000000-0000-4000-8000-0000000000f3';
  set local role schoomano_app; perform set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);
  begin insert into admission_fee (tenant_id, application_id, amount_paise, created_by) values ('10000000-0000-4000-8000-000000000001', '4a000000-0000-4000-8000-0000000000f4', 50000, '13000000-0000-4000-8000-000000000002'); raise exception 'AF3 failed: fee on a withdrawn application'; exception when check_violation then null; end;
  perform set_config('app.tenant_id', '20000000-0000-4000-8000-000000000001', true);
  if exists (select 1 from admission_fee) then raise exception 'AF3 failed: other school sees fees'; end if;
  raise notice 'AF3 pass';
end $$;
rollback;
\echo admission_fee_test OK
