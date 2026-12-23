-- B150 activity fees. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);
create temp table ids (k text primary key, v uuid);
grant all on ids to schoomano_app;
do $$ declare a uuid; t uuid := '10000000-0000-4000-8000-000000000001';
begin
  insert into activity (tenant_id, campus_id, academic_year_id, name, kind)
    values (t, '12000000-0000-4000-8000-000000000001', '15000000-0000-4000-8000-000000000001', 'Fee test club', 'CLUB') returning id into a;
  insert into ids values ('a', a);
end $$;
set local role schoomano_app;

-- AF1: the fee starts at zero, can be set and changed while nobody is invoiced, and cannot be negative or absurd.
do $$ declare a uuid; f bigint;
begin
  select v into a from ids where k = 'a';
  select fee_paise into f from activity where id = a; if f <> 0 then raise exception 'AF1 failed: default fee %', f; end if;
  update activity set fee_paise = 150000 where id = a;
  update activity set fee_paise = 175000 where id = a;
  begin update activity set fee_paise = -1 where id = a; raise exception 'AF1 failed: negative fee'; exception when check_violation then null; end;
  begin update activity set fee_paise = 10000001 where id = a; raise exception 'AF1 failed: huge fee'; exception when check_violation then null; end;
  raise notice 'AF1 pass';
end $$;

-- AF2: once a member is invoiced the fee is fixed; a closed activity keeps its fee.
do $$ declare a uuid; i uuid; t uuid := '10000000-0000-4000-8000-000000000001'; me uuid := '13000000-0000-4000-8000-000000000001';
begin
  select v into a from ids where k = 'a';
  set constraints all deferred;
  insert into invoice (tenant_id, campus_id, academic_year_id, student_person_id, number, due_on, total_paise, batch_key, issued_by)
    values (t, '12000000-0000-4000-8000-000000000001', '15000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000020', 'AF-TEST-1', current_date + 30, 175000, 'activity-' || a::text, me) returning id into i;
  insert into invoice_line (tenant_id, invoice_id, description, amount_paise) values (t, i, 'Activity: Fee test club', 175000);
  begin update activity set fee_paise = 100000 where id = a; raise exception 'AF2 failed: fee changed after invoicing'; exception when check_violation then null; end;
  update activity set lead_name = 'Ms Rao' where id = a;
  raise notice 'AF2 pass';
end $$;
do $$ declare b uuid; t uuid := '10000000-0000-4000-8000-000000000001';
begin
  insert into activity (tenant_id, campus_id, academic_year_id, name, kind, status)
    values (t, '12000000-0000-4000-8000-000000000001', '15000000-0000-4000-8000-000000000001', 'Fee test closed', 'CLUB', 'OPEN') returning id into b;
  update activity set fee_paise = 5000 where id = b;
  update activity set status = 'CLOSED' where id = b;
  begin update activity set fee_paise = 9000 where id = b; raise exception 'AF2 failed: closed activity fee changed'; exception when check_violation then null; end;
  raise notice 'AF2b pass';
end $$;
rollback;
\echo activity_fee_test OK
