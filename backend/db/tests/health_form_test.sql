-- B147 health forms from guardians. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- HF1: who may send a form, and what it must hold.
do $$ declare t uuid := '10000000-0000-4000-8000-000000000001'; meera uuid := '13000000-0000-4000-8000-000000000010'; anaya uuid := '13000000-0000-4000-8000-000000000020';
  ravi uuid := '13000000-0000-4000-8000-000000000002'; id1 uuid;
begin
  begin insert into health_form (tenant_id, student_person_id, submitted_by, allergies) values (t, anaya, ravi, 'Peanuts'); raise exception 'HF1 failed: a non-guardian sent a form';
  exception when check_violation then null; end;
  begin insert into health_form (tenant_id, student_person_id, submitted_by) values (t, anaya, meera); raise exception 'HF1 failed: an empty form';
  exception when check_violation then null; end;
  begin insert into health_form (tenant_id, student_person_id, submitted_by, allergies, status) values (t, anaya, meera, 'Peanuts', 'ACCEPTED'); raise exception 'HF1 failed: a form born accepted';
  exception when check_violation then null; end;
  update guardian_relationship set status = 'SUSPENDED' where guardian_person_id = '13000000-0000-4000-8000-000000000011' and student_person_id = anaya;
  begin insert into health_form (tenant_id, student_person_id, submitted_by, allergies) values (t, anaya, '13000000-0000-4000-8000-000000000011', 'Peanuts'); raise exception 'HF1 failed: a suspended guardian sent a form';
  exception when check_violation then null; end;
  insert into health_form (tenant_id, student_person_id, submitted_by, allergies) values (t, anaya, meera, 'Peanuts') returning id into id1;
  begin insert into health_form (tenant_id, student_person_id, submitted_by, conditions) values (t, anaya, meera, 'Asthma'); raise exception 'HF1 failed: two waiting forms';
  exception when unique_violation then null; end;
  begin delete from health_form where id = id1; raise exception 'HF1 failed: delete';
  exception when check_violation then null; end;
  if (select count(*) from health_form where id = id1) <> 1 then raise exception 'HF1 failed: delete went through'; end if;
  raise notice 'HF1 pass';
end $$;

-- HF2: the nurse accepts or declines; accepting updates only the filled-in details; a review is final.
do $$ declare t uuid := '10000000-0000-4000-8000-000000000001'; meera uuid := '13000000-0000-4000-8000-000000000010'; anaya uuid := '13000000-0000-4000-8000-000000000021';
  nurse uuid := '13000000-0000-4000-8000-000000000005'; id1 uuid; id2 uuid;
begin
  delete from health_record where student_person_id = anaya;
  insert into health_record (tenant_id, student_person_id, blood_group, conditions, updated_by) values (t, anaya, 'B+', 'Mild asthma', nurse);
  insert into health_form (tenant_id, student_person_id, submitted_by, allergies, medicines) values (t, anaya, meera, 'Peanuts', 'Inhaler') returning id into id1;
  begin update health_form set allergies = 'None' where id = id1; raise exception 'HF2 failed: content edited';
  exception when check_violation then null; end;
  begin update health_form set status = 'DECLINED', reviewed_by = nurse where id = id1; raise exception 'HF2 failed: decline without a reason';
  exception when check_violation then null; end;
  update health_form set status = 'ACCEPTED', reviewed_by = nurse where id = id1;
  if (select allergies from health_record where student_person_id = anaya) is distinct from 'Peanuts'
     or (select medicines from health_record where student_person_id = anaya) is distinct from 'Inhaler' then raise exception 'HF2 failed: record not updated'; end if;
  if (select blood_group from health_record where student_person_id = anaya) is distinct from 'B+'
     or (select conditions from health_record where student_person_id = anaya) is distinct from 'Mild asthma' then raise exception 'HF2 failed: other details overwritten'; end if;
  begin update health_form set status = 'DECLINED', reviewed_by = nurse, review_note = 'Changed my mind' where id = id1; raise exception 'HF2 failed: review reopened';
  exception when check_violation then null; end;
  -- a declined form leaves the record alone and frees the child for a new form
  insert into health_form (tenant_id, student_person_id, submitted_by, blood_group) values (t, anaya, meera, 'O-') returning id into id2;
  update health_form set status = 'DECLINED', reviewed_by = nurse, review_note = 'Please bring the report' where id = id2;
  if (select blood_group from health_record where student_person_id = anaya) <> 'B+' then raise exception 'HF2 failed: decline changed the record'; end if;
  insert into health_form (tenant_id, student_person_id, submitted_by, blood_group) values (t, anaya, meera, 'B+');
  raise notice 'HF2 pass';
end $$;
rollback;
\echo health_form_test OK
