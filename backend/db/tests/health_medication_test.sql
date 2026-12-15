-- B131 medication at school. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);
create temp table ids (k text primary key, v uuid);
grant all on ids to schoomano_app;

-- HM1: only enrolled children; end not before start; consent noted.
do $$ declare m uuid; today date := (now() at time zone 'Asia/Kolkata')::date; begin
  begin insert into health_medication (tenant_id, student_person_id, medicine, dose, schedule, start_on, consent_note, recorded_by) values
    ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000002', 'Salbutamol', '2 puffs', 'When wheezing', today, 'Mother agreed by phone', '13000000-0000-4000-8000-000000000005');
    raise exception 'HM1 failed: non-student'; exception when check_violation then null; end;
  begin insert into health_medication (tenant_id, student_person_id, medicine, dose, schedule, start_on, end_on, consent_note, recorded_by) values
    ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000020', 'Salbutamol', '2 puffs', 'When wheezing', today, today - 1, 'Mother agreed by phone', '13000000-0000-4000-8000-000000000005');
    raise exception 'HM1 failed: ends before it starts'; exception when check_violation then null; end;
  begin insert into health_medication (tenant_id, student_person_id, medicine, dose, schedule, start_on, consent_note, recorded_by) values
    ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000020', 'Salbutamol', '2 puffs', 'When wheezing', today, 'ok', '13000000-0000-4000-8000-000000000005');
    raise exception 'HM1 failed: no real consent note'; exception when check_violation then null; end;
  insert into health_medication (tenant_id, student_person_id, medicine, dose, schedule, start_on, end_on, consent_note, recorded_by) values
    ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000020', 'Salbutamol', '2 puffs', 'When wheezing', today, today + 30, 'Mother agreed by phone', '13000000-0000-4000-8000-000000000005') returning id into m;
  insert into ids values ('m', m);
  raise notice 'HM1 pass';
end $$;

-- HM2: doses are for an active medication within its dates, never in the future, never edited or deleted.
do $$ declare m uuid; d uuid; today date := (now() at time zone 'Asia/Kolkata')::date; begin
  select v into m from ids where k = 'm';
  insert into health_medication_dose (tenant_id, medication_id, outcome, recorded_by) values ('10000000-0000-4000-8000-000000000001', m, 'GIVEN', '13000000-0000-4000-8000-000000000005') returning id into d;
  begin insert into health_medication_dose (tenant_id, medication_id, given_at, outcome, recorded_by) values
    ('10000000-0000-4000-8000-000000000001', m, now() + interval '2 hours', 'GIVEN', '13000000-0000-4000-8000-000000000005');
    raise exception 'HM2 failed: future dose'; exception when check_violation then null; end;
  begin update health_medication_dose set outcome = 'MISSED' where id = d; raise exception 'HM2 failed: dose edited';
  exception when check_violation or insufficient_privilege then null; end;
  reset role;
  begin update health_medication_dose set outcome = 'MISSED' where id = d; raise exception 'HM2 failed: dose edited by owner';
  exception when check_violation then null; end;
  begin delete from health_medication_dose where id = d; raise exception 'HM2 failed: dose deleted by owner';
  exception when check_violation then null; end;
  set local role schoomano_app; perform set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);
  -- a medication that has not started yet or has ended takes no dose
  insert into health_medication (id, tenant_id, student_person_id, medicine, dose, schedule, start_on, consent_note, recorded_by) values
    ('3a000000-0000-4000-8000-0000000000d1', '10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000020', 'Later', '1 tab', 'Daily', today + 5, 'Mother agreed by phone', '13000000-0000-4000-8000-000000000005');
  begin insert into health_medication_dose (tenant_id, medication_id, outcome, recorded_by) values ('10000000-0000-4000-8000-000000000001', '3a000000-0000-4000-8000-0000000000d1', 'GIVEN', '13000000-0000-4000-8000-000000000005');
    raise exception 'HM2 failed: dose before start'; exception when check_violation then null; end;
  raise notice 'HM2 pass';
end $$;

-- HM3: stopping needs who and a reason, works once, and ends the doses; the medication is never edited.
do $$ declare m uuid; begin
  select v into m from ids where k = 'm';
  begin update health_medication set medicine = 'Other' where id = m; raise exception 'HM3 failed: edited'; exception when check_violation then null; end;
  begin update health_medication set status = 'STOPPED' where id = m; raise exception 'HM3 failed: stopped without who or why'; exception when check_violation then null; end;
  update health_medication set status = 'STOPPED', stopped_by = '13000000-0000-4000-8000-000000000005', stopped_at = now(), stop_reason = 'Course finished early' where id = m;
  begin insert into health_medication_dose (tenant_id, medication_id, outcome, recorded_by) values ('10000000-0000-4000-8000-000000000001', m, 'GIVEN', '13000000-0000-4000-8000-000000000005');
    raise exception 'HM3 failed: dose after stop'; exception when check_violation then null; end;
  begin update health_medication set status = 'STOPPED', stop_reason = 'Stopping again today' where id = m; raise exception 'HM3 failed: stopped twice'; exception when check_violation then null; end;
  perform set_config('app.tenant_id', '20000000-0000-4000-8000-000000000001', true);
  if exists (select 1 from health_medication) or exists (select 1 from health_medication_dose) then raise exception 'HM3 failed: other school sees medication'; end if;
  raise notice 'HM3 pass';
end $$;
rollback;
\echo health_medication_test OK
