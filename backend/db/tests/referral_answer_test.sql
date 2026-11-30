-- B102 the counsellor answers a referral. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
insert into person (id, tenant_id, school_ref, given_name, family_name) values
  ('13000000-0000-4000-8000-0000000000d1', '10000000-0000-4000-8000-000000000001', 'STF-TD01', 'Dina', 'Counsellor (synthetic)'),
  ('13000000-0000-4000-8000-0000000000d2', '10000000-0000-4000-8000-000000000001', 'STF-TD02', 'Esha', 'Counsellor (synthetic)');
insert into role_grant (tenant_id, person_id, role_key, scope_level, scope_id, reason) values
  ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-0000000000d1', 'counsellor', 'CAMPUS', '12000000-0000-4000-8000-000000000001', 'test'),
  ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-0000000000d2', 'counsellor', 'CAMPUS', '12000000-0000-4000-8000-000000000001', 'test');
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

create function pg_temp.kase() returns uuid language sql as $$
  insert into student_support_case (tenant_id, student_person_id, category, title, opened_by)
  values ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000020', 'WELLBEING', 'Low mood at school', '13000000-0000-4000-8000-000000000001')
  returning id $$;
create function pg_temp.refer(k uuid, who uuid default '13000000-0000-4000-8000-0000000000d1') returns uuid language sql as $$
  insert into support_case_referral (tenant_id, case_id, kind, counsellor_person_id, reason, created_by)
  values ('10000000-0000-4000-8000-000000000001', k, 'COUNSELLOR', who, 'Struggling to settle since the term began', '13000000-0000-4000-8000-000000000001')
  returning id $$;
create function pg_temp.agency(k uuid) returns uuid language sql as $$
  insert into support_case_referral (tenant_id, case_id, kind, agency, reason, created_by)
  values ('10000000-0000-4000-8000-000000000001', k, 'EXTERNAL', 'Clinic', 'Needs an assessment we cannot give at school', '13000000-0000-4000-8000-000000000001')
  returning id $$;

-- RA1: only the counsellor named accepts, only an open counsellor referral, and who/when is kept for good.
do $$ declare k uuid := pg_temp.kase(); r uuid; a uuid; begin
  r := pg_temp.refer(k); a := pg_temp.agency(k);
  begin update support_case_referral set status = 'ACCEPTED', accepted_by = '13000000-0000-4000-8000-0000000000d2', accepted_at = now() where id = r;
    raise exception 'RA1 failed: another counsellor accepted';
  exception when check_violation then null; end;
  begin update support_case_referral set status = 'ACCEPTED', accepted_at = now() where id = r;
    raise exception 'RA1 failed: accepted with nobody recorded';
  exception when check_violation then null; end;
  begin update support_case_referral set status = 'ACCEPTED', accepted_by = '13000000-0000-4000-8000-0000000000d1', accepted_at = now() where id = a;
    raise exception 'RA1 failed: an agency referral accepted';
  exception when check_violation then null; end;
  update support_case_referral set status = 'ACCEPTED', accepted_by = '13000000-0000-4000-8000-0000000000d1', accepted_at = now() where id = r;
  begin update support_case_referral set accepted_by = '13000000-0000-4000-8000-0000000000d2' where id = r;
    raise exception 'RA1 failed: who accepted was changed';
  exception when check_violation then null; end;
  begin update support_case_referral set status = 'OPEN', accepted_by = null, accepted_at = null where id = r;
    raise exception 'RA1 failed: reopened';
  exception when check_violation then null; end;
  raise notice 'RA1 pass: only the named counsellor accepts, once, and it is kept';
end $$;

-- RA2: declining is the named counsellor's, needs a reason, and is only possible before accepting.
do $$ declare k uuid := pg_temp.kase(); r uuid; s uuid; begin
  r := pg_temp.refer(k); s := pg_temp.refer(k);
  begin update support_case_referral set status = 'DECLINED', concluded_by = '13000000-0000-4000-8000-0000000000d1', concluded_at = now() where id = r;
    raise exception 'RA2 failed: declined with no reason';
  exception when check_violation then null; end;
  begin update support_case_referral set status = 'DECLINED', outcome_note = 'Not my area', concluded_by = '13000000-0000-4000-8000-0000000000d2', concluded_at = now() where id = r;
    raise exception 'RA2 failed: declined by another counsellor';
  exception when check_violation then null; end;
  update support_case_referral set status = 'DECLINED', outcome_note = 'Not my area', concluded_by = '13000000-0000-4000-8000-0000000000d1', concluded_at = now() where id = r;
  begin update support_case_referral set status = 'COMPLETED', concluded_by = '13000000-0000-4000-8000-0000000000d1', concluded_at = now() where id = r;
    raise exception 'RA2 failed: a declined referral ended again';
  exception when check_violation then null; end;
  update support_case_referral set status = 'ACCEPTED', accepted_by = '13000000-0000-4000-8000-0000000000d1', accepted_at = now() where id = s;
  begin update support_case_referral set status = 'DECLINED', outcome_note = 'Changed my mind', concluded_by = '13000000-0000-4000-8000-0000000000d1', concluded_at = now() where id = s;
    raise exception 'RA2 failed: declined after accepting';
  exception when check_violation then null; end;
  raise notice 'RA2 pass: declining needs a reason and is only before accepting';
end $$;

-- RA3: an accepted referral is ended like any other, once.
do $$ declare k uuid := pg_temp.kase(); r uuid; begin
  r := pg_temp.refer(k);
  update support_case_referral set status = 'ACCEPTED', accepted_by = '13000000-0000-4000-8000-0000000000d1', accepted_at = now() where id = r;
  update support_case_referral set status = 'COMPLETED', outcome_note = 'Three sessions held', concluded_by = '13000000-0000-4000-8000-0000000000d1', concluded_at = now() where id = r;
  begin update support_case_referral set status = 'WITHDRAWN', outcome_note = 'Changed our minds', concluded_by = '13000000-0000-4000-8000-000000000001', concluded_at = now() where id = r;
    raise exception 'RA3 failed: ended twice';
  exception when check_violation then null; end;
  raise notice 'RA3 pass: an accepted referral ends once';
end $$;

-- RA4: accepted referrals still count as open for the limit of 5; declined and ended ones do not.
do $$ declare k uuid := pg_temp.kase(); r uuid; begin
  r := pg_temp.refer(k);
  update support_case_referral set status = 'ACCEPTED', accepted_by = '13000000-0000-4000-8000-0000000000d1', accepted_at = now() where id = r;
  for i in 2..5 loop perform pg_temp.agency(k); end loop;
  begin perform pg_temp.agency(k); raise exception 'RA4 failed: a 6th active referral accepted';
  exception when check_violation then null; end;
  update support_case_referral set status = 'COMPLETED', concluded_by = '13000000-0000-4000-8000-0000000000d1', concluded_at = now() where id = r;
  perform pg_temp.agency(k);
  raise notice 'RA4 pass: accepted referrals count as active';
end $$;

-- RA5: the SUPPORT kind of staff notice works, and an unknown kind is still refused.
do $$ declare n int; begin
  n := notice_tell_staff('SUPPORT', '12000000-0000-4000-8000-000000000001', 'A child has been referred to you', 'Open Student support to see it.',
        array['13000000-0000-4000-8000-0000000000d1']::uuid[], null);
  if n <> 1 then raise exception 'RA5 failed: % people told', n; end if;
  begin perform notice_tell_staff('GOSSIP', '12000000-0000-4000-8000-000000000001', 'x', 'y', array['13000000-0000-4000-8000-0000000000d1']::uuid[], null);
    raise exception 'RA5 failed: an unknown notice kind accepted';
  exception when check_violation then null; end;
  raise notice 'RA5 pass: the SUPPORT notice kind works';
end $$;

rollback;
