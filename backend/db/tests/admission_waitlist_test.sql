-- B169 admission waitlist and priority. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
insert into admission_application (id, tenant_id, campus_id, academic_year_id, grade_level_id, child_given_name, guardian_given_name, guardian_mobile_e164, source, status, created_by)
  select '4a000000-0000-4000-8000-0000000000f5', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', '15000000-0000-4000-8000-000000000001',
         g.id, 'Wait Child', 'Guardian', '+919800011166', 'PHONE', 'ENQUIRY', '13000000-0000-4000-8000-000000000002'
    from grade_level g join programme p on p.id = g.programme_id where p.campus_id = '12000000-0000-4000-8000-000000000001' limit 1;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- AW1: a priority other than normal needs a reason.
do $$ begin
  begin update admission_application set priority = 'SIBLING' where id = '4a000000-0000-4000-8000-0000000000f5'; raise exception 'AW1 failed: priority without reason';
  exception when check_violation then null; end;
  begin update admission_application set priority_note = 'Sister in Grade 4' where id = '4a000000-0000-4000-8000-0000000000f5'; raise exception 'AW1 failed: reason without priority';
  exception when check_violation then null; end;
  update admission_application set priority = 'SIBLING', priority_note = 'Sister in Grade 4' where id = '4a000000-0000-4000-8000-0000000000f5';
  raise notice 'AW1 pass';
end $$;

-- AW2: only an applied application can be waitlisted, and moving on takes it off the list.
do $$ begin
  begin update admission_application set waitlisted_at = now() where id = '4a000000-0000-4000-8000-0000000000f5'; raise exception 'AW2 failed: waitlisted an enquiry';
  exception when check_violation then null; end;
  update admission_application set status = 'APPLIED' where id = '4a000000-0000-4000-8000-0000000000f5';
  update admission_application set waitlisted_at = now() where id = '4a000000-0000-4000-8000-0000000000f5';
  update admission_application set status = 'OFFERED' where id = '4a000000-0000-4000-8000-0000000000f5';
  if (select waitlisted_at from admission_application where id = '4a000000-0000-4000-8000-0000000000f5') is not null then raise exception 'AW2 failed: still on the waitlist after the offer'; end if;
  raise notice 'AW2 pass';
end $$;
rollback;
\echo admission_waitlist_test OK
