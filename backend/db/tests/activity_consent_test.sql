-- B183 activity parent consent. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
insert into activity (id, tenant_id, campus_id, academic_year_id, name, kind, requires_consent) values
  ('1e000000-0000-4000-8000-0000000000c1', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001',
   '15000000-0000-4000-8000-000000000001', 'Consent club', 'CLUB', true),
  ('1e000000-0000-4000-8000-0000000000c2', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001',
   '15000000-0000-4000-8000-000000000001', 'Free club', 'CLUB', false);
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- AC1: without a "given" answer a child cannot join; a declined answer does not open the door; the latest answer counts.
do $$ begin
  begin insert into activity_member (tenant_id, activity_id, student_person_id) values
    ('10000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-0000000000c1', '13000000-0000-4000-8000-000000000020');
    raise exception 'AC1 failed: joined without consent'; exception when check_violation then null; end;
  insert into activity_consent (tenant_id, activity_id, student_person_id, guardian_person_id, decision) values
    ('10000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-0000000000c1', '13000000-0000-4000-8000-000000000020', '13000000-0000-4000-8000-000000000010', 'DECLINED');
  begin insert into activity_member (tenant_id, activity_id, student_person_id) values
    ('10000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-0000000000c1', '13000000-0000-4000-8000-000000000020');
    raise exception 'AC1 failed: joined after a decline'; exception when check_violation then null; end;
  insert into activity_consent (tenant_id, activity_id, student_person_id, guardian_person_id, decision, decided_at) values
    ('10000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-0000000000c1', '13000000-0000-4000-8000-000000000020', '13000000-0000-4000-8000-000000000010', 'GIVEN', clock_timestamp() + interval '1 second');
  insert into activity_member (tenant_id, activity_id, student_person_id) values
    ('10000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-0000000000c1', '13000000-0000-4000-8000-000000000020');
  insert into activity_member (tenant_id, activity_id, student_person_id) values
    ('10000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-0000000000c2', '13000000-0000-4000-8000-000000000020');
  raise notice 'AC1 pass: consent opens the door, free clubs need none';
end $$;

-- AC2: answers only for activities that ask, only while open; never edited or deleted; isolated.
do $$ begin
  begin insert into activity_consent (tenant_id, activity_id, student_person_id, guardian_person_id, decision) values
    ('10000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-0000000000c2', '13000000-0000-4000-8000-000000000020', '13000000-0000-4000-8000-000000000010', 'GIVEN');
    raise exception 'AC2 failed: consent for an activity that does not ask'; exception when check_violation then null; end;
  begin update activity_consent set decision = 'DECLINED'; raise exception 'AC2 failed: edited';
  exception when check_violation or insufficient_privilege then null; end;
  begin delete from activity_consent; raise exception 'AC2 failed: deleted';
  exception when check_violation or insufficient_privilege then null; end;
  perform set_config('app.tenant_id', '10000000-0000-4000-8000-000000000002', true);
  if (select count(*) from activity_consent) <> 0 then raise exception 'AC2 failed: another school sees answers'; end if;
  raise notice 'AC2 pass: only where asked, permanent, isolated';
end $$;
rollback;
