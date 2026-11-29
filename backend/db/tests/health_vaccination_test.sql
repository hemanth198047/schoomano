-- B72 vaccination records. Run as the schema owner after migrations and dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- V1: only enrolled children, never a future date, well-formed.
do $$ begin
  begin insert into health_vaccination (tenant_id, student_person_id, vaccine, given_on, recorded_by) values
    ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000004', 'MMR', '2026-01-10', '13000000-0000-4000-8000-000000000005');
    raise exception 'V1 failed: non-student accepted';
  exception when check_violation then null; end;
  begin insert into health_vaccination (tenant_id, student_person_id, vaccine, given_on, recorded_by) values
    ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000020', 'MMR', (now() at time zone 'Asia/Kolkata')::date + 2, '13000000-0000-4000-8000-000000000005');
    raise exception 'V1 failed: future date accepted';
  exception when check_violation then null; end;
  begin insert into health_vaccination (tenant_id, student_person_id, vaccine, given_on, recorded_by) values
    ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000020', 'x', '2026-01-10', '13000000-0000-4000-8000-000000000005');
    raise exception 'V1 failed: one-letter vaccine accepted';
  exception when check_violation then null; end;
  insert into health_vaccination (tenant_id, student_person_id, vaccine, dose, given_on, recorded_by) values
    ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000020', 'MMR', 'Dose 1', '2026-01-10', '13000000-0000-4000-8000-000000000005');
  raise notice 'V1 pass: vaccinations are for enrolled children, not in the future';
end $$;

-- V2: never edited or deleted; voiding needs who and a real reason, works once.
do $$ begin
  begin update health_vaccination set vaccine = 'Polio'; raise exception 'V2 failed: record edited';
  exception when check_violation then null; end;
  begin delete from health_vaccination; raise exception 'V2 failed: record deleted';
  exception when check_violation or insufficient_privilege then null; end;
  begin update health_vaccination set voided_at = now(), voided_by = '13000000-0000-4000-8000-000000000005', void_reason = 'short';
    raise exception 'V2 failed: voided with a thin reason';
  exception when check_violation then null; end;
  begin update health_vaccination set vaccine = 'Polio', voided_at = now(), voided_by = '13000000-0000-4000-8000-000000000005', void_reason = 'Entered against the wrong child';
    raise exception 'V2 failed: record changed while voiding';
  exception when check_violation then null; end;
  update health_vaccination set voided_at = now(), voided_by = '13000000-0000-4000-8000-000000000005', void_reason = 'Entered against the wrong child';
  begin update health_vaccination set voided_at = null, voided_by = null, void_reason = null; raise exception 'V2 failed: void undone';
  exception when check_violation then null; end;
  raise notice 'V2 pass: records are voided with a reason, never changed';
end $$;

-- V3: isolation between schools.
do $$ begin
  perform set_config('app.tenant_id', '20000000-0000-4000-8000-000000000001', true);
  if (select count(*) from health_vaccination) <> 0 then raise exception 'V3 failed: other tenant sees vaccinations'; end if;
  perform set_config('app.tenant_id', '', true);
  if (select count(*) from health_vaccination) <> 0 then raise exception 'V3 failed: visible without tenant'; end if;
  perform set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);
  raise notice 'V3 pass: vaccinations isolated per tenant';
end $$;
rollback;
