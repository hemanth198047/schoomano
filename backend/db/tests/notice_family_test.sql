-- B149 notices to one family. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- NF1: the family of a child is their guardians plus the guardians of children in the same household, only at that campus.
do $$ declare t uuid := '10000000-0000-4000-8000-000000000001'; c uuid := '12000000-0000-4000-8000-000000000001';
  anaya uuid := '13000000-0000-4000-8000-000000000020'; vivaan uuid := '13000000-0000-4000-8000-000000000021';
  meera uuid := '13000000-0000-4000-8000-000000000010'; karan uuid := '13000000-0000-4000-8000-000000000011'; h uuid; n int; nid uuid;
begin
  -- The seed has Vivaan on the other campus and the two in one household; bring Vivaan to this campus and start without a household.
  update student_enrollment set campus_id = c where student_person_id = vivaan;
  delete from household_member where person_id in (anaya, vivaan);
  -- Without a household, a child's family is just their own guardians (Anaya: Meera and Karan; Vivaan: Meera).
  select count(*) into n from notice_audience_family(t, c, anaya); if n <> 2 then raise exception 'NF1 failed: Anaya alone reaches % guardians', n; end if;
  select count(*) into n from notice_audience_family(t, c, vivaan); if n <> 1 then raise exception 'NF1 failed: Vivaan alone reaches % guardians', n; end if;
  -- Publishing a family notice delivers to that family only, not the whole campus (Vivaan alone: Meera).
  insert into notice (tenant_id, campus_id, family_student_id, kind, title, body, sms_text, created_by)
  values (t, c, vivaan, 'ANNOUNCEMENT', 'Family meeting', 'Please meet the principal.', 'Schoomano: a message is waiting for you in the app.', '13000000-0000-4000-8000-000000000001')
  returning id into nid;
  if notice_publish(nid) <> 1 then raise exception 'NF1 failed: published to the wrong number'; end if;
  if (select count(distinct recipient_person_id) from notice_delivery where notice_id = nid and channel = 'IN_APP') <> 1 then raise exception 'NF1 failed: deliveries'; end if;
  -- In one household, Vivaan's family now includes Karan, who only has Anaya.
  insert into household (tenant_id, name) values (t, 'Test household') returning id into h;
  insert into household_member (tenant_id, household_id, person_id, member_role) values (t, h, anaya, 'STUDENT'), (t, h, vivaan, 'STUDENT');
  select count(*) into n from notice_audience_family(t, c, vivaan); if n <> 2 then raise exception 'NF1 failed: household reaches % guardians', n; end if;
  if not exists (select 1 from notice_audience_family(t, c, vivaan) where guardian_id = karan) then raise exception 'NF1 failed: Karan missing'; end if;
  -- Another campus has none of these children enrolled.
  select count(*) into n from notice_audience_family(t, '12000000-0000-4000-8000-000000000002', vivaan); if n <> 0 then raise exception 'NF1 failed: other campus reaches %', n; end if;
  -- A guardian who may not receive notices is left out.
  update guardian_relationship set can_receive_notices = false where guardian_person_id = karan and student_person_id = anaya;
  select count(*) into n from notice_audience_family(t, c, vivaan); if n <> 1 then raise exception 'NF1 failed: Karan still reached'; end if;
  update guardian_relationship set can_receive_notices = true where guardian_person_id = karan and student_person_id = anaya;

  raise notice 'NF1 pass';
end $$;

-- NF2: a family notice cannot also name a class or a programme, in either table.
do $$ declare t uuid := '10000000-0000-4000-8000-000000000001'; c uuid := '12000000-0000-4000-8000-000000000001';
  anaya uuid := '13000000-0000-4000-8000-000000000020'; sec uuid := md5('section-CBSE-K12-8-A')::uuid; prog uuid := '14000000-0000-4000-8000-000000000001';
begin
  begin insert into notice (tenant_id, campus_id, family_student_id, class_section_id, kind, title, body, sms_text, created_by)
    values (t, c, anaya, sec, 'ANNOUNCEMENT', 'x y z', 'b', 's', '13000000-0000-4000-8000-000000000001'); raise exception 'NF2 failed: class and family';
  exception when check_violation then null; end;
  begin insert into notice (tenant_id, campus_id, family_student_id, programme_id, kind, title, body, sms_text, created_by)
    values (t, c, anaya, prog, 'ANNOUNCEMENT', 'x y z', 'b', 's', '13000000-0000-4000-8000-000000000001'); raise exception 'NF2 failed: programme and family';
  exception when check_violation then null; end;
  begin insert into notice_scheduled (tenant_id, campus_id, family_student_id, programme_id, title, body, sms_text, send_at, created_by)
    values (t, c, anaya, prog, 'x y z', 'b', 's', now() + interval '1 day', '13000000-0000-4000-8000-000000000001'); raise exception 'NF2 failed: scheduled both';
  exception when check_violation then null; end;
  raise notice 'NF2 pass';
end $$;

-- NF3: a scheduled family notice cannot be redirected to another child, and releasing it delivers to the family.
do $$ declare t uuid := '10000000-0000-4000-8000-000000000001'; c uuid := '12000000-0000-4000-8000-000000000001';
  anaya uuid := '13000000-0000-4000-8000-000000000020'; vivaan uuid := '13000000-0000-4000-8000-000000000021'; sid uuid; nid uuid;
begin
  insert into notice_scheduled (tenant_id, campus_id, family_student_id, title, body, sms_text, send_at, created_by)
  values (t, c, anaya, 'Family visit', 'b', 's', now() + interval '1 day', '13000000-0000-4000-8000-000000000001') returning id into sid;
  begin update notice_scheduled set family_student_id = vivaan where id = sid; raise exception 'NF3 failed: redirected';
  exception when check_violation then null; end;
  alter table notice_scheduled disable trigger user;
  update notice_scheduled set send_at = now() - interval '1 minute' where id = sid;
  alter table notice_scheduled enable trigger user;
  if notice_release_due(10) < 1 then raise exception 'NF3 failed: not released'; end if;
  select notice_id into nid from notice_scheduled where id = sid;
  if nid is null or (select family_student_id from notice where id = nid) is distinct from anaya then raise exception 'NF3 failed: family lost on release'; end if;
  if (select count(*) from notice_delivery where notice_id = nid and channel = 'IN_APP') <> 2 then raise exception 'NF3 failed: release deliveries'; end if;
  raise notice 'NF3 pass';
end $$;
rollback;
\echo notice_family_test OK
