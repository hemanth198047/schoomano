-- B129 health screenings. Run as the schema owner after migrations and dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- HC1: only enrolled children, never a future date, a follow-up says what was found.
do $$ begin
  begin insert into health_screening (tenant_id, student_person_id, kind, result, screened_on, recorded_by) values
    ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000004', 'VISION', 'NORMAL', '2026-01-10', '13000000-0000-4000-8000-000000000005');
    raise exception 'HC1 failed: non-student accepted';
  exception when check_violation then null; end;
  begin insert into health_screening (tenant_id, student_person_id, kind, result, screened_on, recorded_by) values
    ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000020', 'VISION', 'NORMAL', (now() at time zone 'Asia/Kolkata')::date + 2, '13000000-0000-4000-8000-000000000005');
    raise exception 'HC1 failed: future date accepted';
  exception when check_violation then null; end;
  begin insert into health_screening (tenant_id, student_person_id, kind, result, screened_on, recorded_by) values
    ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000020', 'VISION', 'FOLLOW_UP', '2026-01-10', '13000000-0000-4000-8000-000000000005');
    raise exception 'HC1 failed: follow-up without findings';
  exception when check_violation then null; end;
  begin insert into health_screening (tenant_id, student_person_id, kind, result, screened_on, recorded_by) values
    ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000020', 'XRAY', 'NORMAL', '2026-01-10', '13000000-0000-4000-8000-000000000005');
    raise exception 'HC1 failed: unknown kind';
  exception when check_violation then null; end;
  insert into health_screening (tenant_id, student_person_id, kind, result, findings, screened_on, recorded_by) values
    ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000020', 'VISION', 'FOLLOW_UP', 'Left eye 6/12, see an optometrist', '2026-01-10', '13000000-0000-4000-8000-000000000005');
  raise notice 'HC1 pass';
end $$;

-- HC2: never edited or deleted; voiding needs who and a real reason, works once.
do $$ begin
  begin update health_screening set kind = 'DENTAL'; raise exception 'HC2 failed: record edited';
  exception when check_violation then null; end;
  begin delete from health_screening; raise exception 'HC2 failed: record deleted';
  exception when check_violation or insufficient_privilege then null; end;
  begin update health_screening set voided_at = now(), voided_by = '13000000-0000-4000-8000-000000000005', void_reason = 'short';
    raise exception 'HC2 failed: voided with a thin reason';
  exception when check_violation then null; end;
  begin update health_screening set result = 'NORMAL', voided_at = now(), voided_by = '13000000-0000-4000-8000-000000000005', void_reason = 'Entered against the wrong child';
    raise exception 'HC2 failed: record changed while voiding';
  exception when check_violation then null; end;
  update health_screening set voided_at = now(), voided_by = '13000000-0000-4000-8000-000000000005', void_reason = 'Entered against the wrong child';
  begin update health_screening set voided_at = null, voided_by = null, void_reason = null; raise exception 'HC2 failed: void undone';
  exception when check_violation then null; end;
  raise notice 'HC2 pass';
end $$;

-- HC3: isolation between schools.
do $$ begin
  perform set_config('app.tenant_id', '20000000-0000-4000-8000-000000000001', true);
  if (select count(*) from health_screening) <> 0 then raise exception 'HC3 failed: other tenant sees screenings'; end if;
  perform set_config('app.tenant_id', '', true);
  if (select count(*) from health_screening) <> 0 then raise exception 'HC3 failed: visible without tenant'; end if;
  raise notice 'HC3 pass';
end $$;
rollback;
\echo health_screening_test OK
