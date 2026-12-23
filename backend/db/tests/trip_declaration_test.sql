-- B157 signed consent and medical declaration. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
insert into trip (id, tenant_id, campus_id, academic_year_id, name, destination, trip_date, consent_deadline, created_by, requires_declaration) values
  ('1e000000-0000-4000-8000-0000000000d1', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001',
   '15000000-0000-4000-8000-000000000001', 'Declared trip', 'Hill camp', (now() at time zone 'Asia/Kolkata')::date + 10, (now() at time zone 'Asia/Kolkata')::date + 5, '13000000-0000-4000-8000-000000000002', true),
  ('1e000000-0000-4000-8000-0000000000d2', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001',
   '15000000-0000-4000-8000-000000000001', 'Plain trip', 'Park', (now() at time zone 'Asia/Kolkata')::date + 10, (now() at time zone 'Asia/Kolkata')::date + 5, '13000000-0000-4000-8000-000000000002', false);
insert into trip_participant (tenant_id, trip_id, student_person_id) values
  ('10000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-0000000000d1', '13000000-0000-4000-8000-000000000020'),
  ('10000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-0000000000d2', '13000000-0000-4000-8000-000000000020');
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- TD1: on a trip that asks for it, consent needs a signature, a medical declaration and a phone number; a refusal carries none.
do $$ declare t uuid := '10000000-0000-4000-8000-000000000001'; trip uuid := '1e000000-0000-4000-8000-0000000000d1';
  s uuid := '13000000-0000-4000-8000-000000000020'; g uuid := '13000000-0000-4000-8000-000000000010';
begin
  begin insert into trip_consent (tenant_id, trip_id, student_person_id, guardian_person_id, decision) values (t, trip, s, g, 'GIVEN');
    raise exception 'TD1 failed: consent without a declaration'; exception when check_violation then null; end;
  begin insert into trip_consent (tenant_id, trip_id, student_person_id, guardian_person_id, decision, signed_name, medical_declaration, emergency_phone)
    values (t, trip, s, g, 'GIVEN', 'Me', 'none', '9800000010'); raise exception 'TD1 failed: short signature'; exception when check_violation then null; end;
  begin insert into trip_consent (tenant_id, trip_id, student_person_id, guardian_person_id, decision, signed_name, medical_declaration, emergency_phone)
    values (t, trip, s, g, 'GIVEN', 'Meera Rao', '  ', '9800000010'); raise exception 'TD1 failed: blank declaration'; exception when check_violation then null; end;
  begin insert into trip_consent (tenant_id, trip_id, student_person_id, guardian_person_id, decision, signed_name, medical_declaration, emergency_phone)
    values (t, trip, s, g, 'GIVEN', 'Meera Rao', 'none', 'call me'); raise exception 'TD1 failed: bad phone'; exception when check_violation then null; end;
  insert into trip_consent (tenant_id, trip_id, student_person_id, guardian_person_id, decision, signed_name, medical_declaration, emergency_phone)
    values (t, trip, s, g, 'GIVEN', 'Meera Rao', 'Asthma, inhaler in the bag', '+919800000010');
  begin insert into trip_consent (tenant_id, trip_id, student_person_id, guardian_person_id, decision, signed_name) values (t, trip, s, g, 'DECLINED', 'Meera Rao');
    raise exception 'TD1 failed: refusal carries a signature'; exception when check_violation then null; end;
  insert into trip_consent (tenant_id, trip_id, student_person_id, guardian_person_id, decision) values (t, trip, s, g, 'DECLINED');
  raise notice 'TD1 pass';
end $$;

-- TD2: a trip that does not ask takes a plain consent, and refuses a stray declaration.
do $$ declare t uuid := '10000000-0000-4000-8000-000000000001'; trip uuid := '1e000000-0000-4000-8000-0000000000d2';
  s uuid := '13000000-0000-4000-8000-000000000020'; g uuid := '13000000-0000-4000-8000-000000000010';
begin
  insert into trip_consent (tenant_id, trip_id, student_person_id, guardian_person_id, decision) values (t, trip, s, g, 'GIVEN');
  begin insert into trip_consent (tenant_id, trip_id, student_person_id, guardian_person_id, decision, medical_declaration) values (t, trip, s, g, 'GIVEN', 'none');
    raise exception 'TD2 failed: stray declaration'; exception when check_violation then null; end;
  raise notice 'TD2 pass';
end $$;
rollback;
\echo trip_declaration_test OK
