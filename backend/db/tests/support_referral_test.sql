-- B99 referrals from a support case. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;

-- Two staff for the test: a current counsellor, and a teacher who is not one. Set up as owner, before dropping to the app role.
insert into person (id, tenant_id, school_ref, given_name, family_name) values
  ('13000000-0000-4000-8000-0000000000c1', '10000000-0000-4000-8000-000000000001', 'STF-TC01', 'Chitra', 'Counsellor (synthetic)'),
  ('13000000-0000-4000-8000-0000000000c2', '10000000-0000-4000-8000-000000000001', 'STF-TC02', 'Dev', 'Former counsellor (synthetic)');
insert into role_grant (tenant_id, person_id, role_key, scope_level, scope_id, reason, valid_from, valid_to) values
  ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-0000000000c1', 'counsellor', 'CAMPUS', '12000000-0000-4000-8000-000000000001', 'test', now() - interval '1 day', null),
  ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-0000000000c2', 'counsellor', 'CAMPUS', '12000000-0000-4000-8000-000000000001', 'test', now() - interval '10 days', now() - interval '1 day');

set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

create function pg_temp.kase() returns uuid language sql as $$
  insert into student_support_case (tenant_id, student_person_id, category, title, opened_by)
  values ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000020', 'WELLBEING', 'Low mood at school', '13000000-0000-4000-8000-000000000001')
  returning id $$;
create function pg_temp.to_counsellor(k uuid, who uuid default '13000000-0000-4000-8000-0000000000c1') returns uuid language sql as $$
  insert into support_case_referral (tenant_id, case_id, kind, counsellor_person_id, reason, created_by)
  values ('10000000-0000-4000-8000-000000000001', k, 'COUNSELLOR', who, 'Struggling to settle since the term began', '13000000-0000-4000-8000-000000000001')
  returning id $$;
create function pg_temp.to_agency(k uuid, name text default 'Child guidance clinic') returns uuid language sql as $$
  insert into support_case_referral (tenant_id, case_id, kind, agency, reason, created_by)
  values ('10000000-0000-4000-8000-000000000001', k, 'EXTERNAL', name, 'Needs an assessment we cannot give at school', '13000000-0000-4000-8000-000000000001')
  returning id $$;

-- SR1: the shape of a referral: a counsellor or an agency, never both or neither; the reason is real.
do $$ declare k uuid := pg_temp.kase(); begin
  perform pg_temp.to_counsellor(k);
  perform pg_temp.to_agency(k);
  begin
    insert into support_case_referral (tenant_id, case_id, kind, reason, created_by)
    values ('10000000-0000-4000-8000-000000000001', k, 'COUNSELLOR', 'Counsellor missing from this one', '13000000-0000-4000-8000-000000000001');
    raise exception 'SR1 failed: counsellor referral with no counsellor';
  exception when check_violation then null; end;
  begin
    insert into support_case_referral (tenant_id, case_id, kind, counsellor_person_id, agency, reason, created_by)
    values ('10000000-0000-4000-8000-000000000001', k, 'EXTERNAL', '13000000-0000-4000-8000-0000000000c1', 'Clinic', 'Both a counsellor and an agency given', '13000000-0000-4000-8000-000000000001');
    raise exception 'SR1 failed: agency referral that also names a counsellor';
  exception when check_violation then null; end;
  begin perform pg_temp.to_agency(k, ' x ');
    raise exception 'SR1 failed: one-letter agency name accepted';
  exception when check_violation then null; end;
  begin
    insert into support_case_referral (tenant_id, case_id, kind, agency, reason, created_by)
    values ('10000000-0000-4000-8000-000000000001', k, 'EXTERNAL', 'Clinic', 'Too short', '13000000-0000-4000-8000-000000000001');
    raise exception 'SR1 failed: a 9-character reason accepted';
  exception when check_violation then null; end;
  raise notice 'SR1 pass: a referral names a counsellor or an agency, with a reason';
end $$;

-- SR2: only someone who holds the counsellor role right now can be referred to.
do $$ declare k uuid := pg_temp.kase(); begin
  begin perform pg_temp.to_counsellor(k, '13000000-0000-4000-8000-000000000002');
    raise exception 'SR2 failed: referred to a teacher';
  exception when check_violation then null; end;
  begin perform pg_temp.to_counsellor(k, '13000000-0000-4000-8000-0000000000c2');
    raise exception 'SR2 failed: referred to someone whose counsellor role has ended';
  exception when check_violation then null; end;
  perform pg_temp.to_counsellor(k);
  raise notice 'SR2 pass: only a current counsellor can be referred to';
end $$;

-- SR3: a referral is written once (no edit, no delete), starts open, and ends once; withdrawing needs a reason.
do $$ declare k uuid := pg_temp.kase(); r uuid; begin
  r := pg_temp.to_counsellor(k);
  begin update support_case_referral set reason = 'A completely different reason' where id = r;
    raise exception 'SR3 failed: reason edited';
  exception when check_violation or insufficient_privilege then null; end;
  begin delete from support_case_referral where id = r;
    raise exception 'SR3 failed: deleted';
  exception when check_violation or insufficient_privilege then null; end;
  -- The trigger must refuse these on its own, not only because the app role lacks the privilege.
  reset role;
  begin update support_case_referral set reason = 'A completely different reason' where id = r;
    raise exception 'SR3 failed: reason edited by the owner';
  exception when check_violation then null; end;
  begin delete from support_case_referral where id = r;
    raise exception 'SR3 failed: deleted by the owner';
  exception when check_violation then null; end;
  set local role schoomano_app;
  begin
    insert into support_case_referral (tenant_id, case_id, kind, agency, reason, created_by, status, concluded_by, concluded_at)
    values ('10000000-0000-4000-8000-000000000001', k, 'EXTERNAL', 'Clinic', 'Born already finished, which is wrong', '13000000-0000-4000-8000-000000000001', 'COMPLETED', '13000000-0000-4000-8000-000000000001', now());
    raise exception 'SR3 failed: referral created already ended';
  exception when check_violation then null; end;
  begin update support_case_referral set status = 'WITHDRAWN', concluded_by = '13000000-0000-4000-8000-000000000001', concluded_at = now() where id = r;
    raise exception 'SR3 failed: withdrawn with no reason';
  exception when check_violation then null; end;
  begin update support_case_referral set status = 'COMPLETED', concluded_at = now() where id = r;
    raise exception 'SR3 failed: ended with nobody recorded as ending it';
  exception when check_violation then null; end;
  update support_case_referral set status = 'COMPLETED', outcome_note = 'Three sessions held', concluded_by = '13000000-0000-4000-8000-0000000000c1', concluded_at = now() where id = r;
  begin update support_case_referral set status = 'WITHDRAWN', outcome_note = 'Changed our minds', concluded_by = '13000000-0000-4000-8000-000000000001', concluded_at = now() where id = r;
    raise exception 'SR3 failed: ended twice';
  exception when check_violation then null; end;
  raise notice 'SR3 pass: referrals are kept as written and end once';
end $$;

-- SR4: at most 5 open at once (ended ones do not count); a closed case takes no new ones but an open one can still end.
do $$ declare k uuid := pg_temp.kase(); r1 uuid; begin
  r1 := pg_temp.to_agency(k, 'Agency one');
  for i in 2..5 loop perform pg_temp.to_agency(k, 'Agency ' || i); end loop;
  begin perform pg_temp.to_agency(k, 'Agency six');
    raise exception 'SR4 failed: a 6th open referral accepted';
  exception when check_violation then null; end;
  update support_case_referral set status = 'COMPLETED', concluded_by = '13000000-0000-4000-8000-000000000001', concluded_at = now() where id = r1;
  perform pg_temp.to_agency(k, 'Agency six');
  update support_case_referral set status = 'COMPLETED', concluded_by = '13000000-0000-4000-8000-000000000001', concluded_at = now() where case_id = k and agency = 'Agency 2';
  update student_support_case set status = 'CLOSED', closed_reason = 'Settled well', closed_at = now() where id = k;
  begin perform pg_temp.to_agency(k, 'Too late');
    raise exception 'SR4 failed: referral added to a closed case';
  exception when check_violation then null; end;
  update support_case_referral set status = 'COMPLETED', outcome_note = 'Report came after closing', concluded_by = '13000000-0000-4000-8000-000000000001', concluded_at = now()
   where case_id = k and agency = 'Agency six';
  raise notice 'SR4 pass: five open at most; closed cases take none but may record an outcome';
end $$;

-- SR5: referrals are private to the school: another tenant sees none, and cannot write into this one.
do $$ declare k uuid := pg_temp.kase(); n int; begin
  perform pg_temp.to_agency(k);
  perform set_config('app.tenant_id', '20000000-0000-4000-8000-000000000001', true);
  select count(*) into n from support_case_referral;
  if n <> 0 then raise exception 'SR5 failed: another tenant sees % referrals', n; end if;
  begin
    insert into support_case_referral (tenant_id, case_id, kind, agency, reason, created_by)
    values ('10000000-0000-4000-8000-000000000001', k, 'EXTERNAL', 'Clinic', 'Written across the tenant boundary', '13000000-0000-4000-8000-000000000001');
    raise exception 'SR5 failed: wrote into another tenant';
  exception when insufficient_privilege or check_violation then null; end;
  perform set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);
  raise notice 'SR5 pass: referrals stay inside their school';
end $$;

rollback;
