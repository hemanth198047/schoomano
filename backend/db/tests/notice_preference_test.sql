-- B154 parent notice preferences. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- NP1: a parent who opted out gets the in-app notice but no text message for an announcement; others still get both.
do $$ declare t uuid := '10000000-0000-4000-8000-000000000001'; c uuid := '12000000-0000-4000-8000-000000000001';
  meera uuid := '13000000-0000-4000-8000-000000000010'; karan uuid := '13000000-0000-4000-8000-000000000011';
  anaya uuid := '13000000-0000-4000-8000-000000000020'; nid uuid; aid uuid;
begin
  update person set mobile_e164 = '+919800000010' where id = meera;
  update person set mobile_e164 = '+919800000011' where id = karan;
  insert into notice_preference (tenant_id, person_id, sms_announcements) values (t, meera, false);
  insert into notice (tenant_id, campus_id, family_student_id, kind, title, body, sms_text, created_by)
  values (t, c, anaya, 'ANNOUNCEMENT', 'Family meeting', 'Please meet the principal.', 'Schoomano: a message is waiting for you in the app.', '13000000-0000-4000-8000-000000000001')
  returning id into nid;
  perform notice_publish(nid);
  if (select count(*) from notice_delivery where notice_id = nid and recipient_person_id = meera and channel = 'IN_APP' and status = 'SENT') <> 1 then
    raise exception 'NP1 failed: in-app notice missing for the parent who opted out'; end if;
  if (select count(*) from notice_delivery where notice_id = nid and recipient_person_id = meera and channel = 'SMS' and status = 'SKIPPED'
        and skipped_reason like 'parent chose%') <> 1 then raise exception 'NP1 failed: text message not skipped'; end if;
  if (select count(*) from notice_delivery where notice_id = nid and recipient_person_id = karan and channel = 'SMS' and status = 'PENDING') <> 1 then
    raise exception 'NP1 failed: another parent lost their text message'; end if;

  -- An attendance alert ignores the choice.
  insert into notice (tenant_id, campus_id, family_student_id, kind, title, body, sms_text, created_by)
  values (t, c, anaya, 'ATTENDANCE', 'Anaya absent', 'Anaya was marked absent.', 'Schoomano: a message is waiting for you in the app.', '13000000-0000-4000-8000-000000000001')
  returning id into aid;
  perform notice_publish(aid);
  if (select count(*) from notice_delivery where notice_id = aid and recipient_person_id = meera and channel = 'SMS' and status = 'PENDING') <> 1 then
    raise exception 'NP1 failed: attendance alert was held back'; end if;

  -- Opting back in restores text messages for the next announcement.
  update notice_preference set sms_announcements = true where person_id = meera;
  insert into notice (tenant_id, campus_id, family_student_id, kind, title, body, sms_text, created_by)
  values (t, c, anaya, 'ANNOUNCEMENT', 'Another one', 'Second message here.', 'Schoomano: a message is waiting for you in the app.', '13000000-0000-4000-8000-000000000001')
  returning id into nid;
  perform notice_publish(nid);
  if (select count(*) from notice_delivery where notice_id = nid and recipient_person_id = meera and channel = 'SMS' and status = 'PENDING') <> 1 then
    raise exception 'NP1 failed: opt-in did not restore text messages'; end if;
  raise notice 'NP1 pass';
end $$;

-- NP2: the app role may only read, add and change its own choice, never delete one.
do $$ declare t uuid := '10000000-0000-4000-8000-000000000001'; meera uuid := '13000000-0000-4000-8000-000000000011'; ok boolean := false;
begin
  set local role schoomano_app;
  perform set_config('app.tenant_id', t::text, true);
  insert into notice_preference (tenant_id, person_id, sms_announcements) values (t, meera, false);
  update notice_preference set sms_announcements = true where person_id = meera;
  begin delete from notice_preference where person_id = meera;
  exception when insufficient_privilege then ok := true; end;
  reset role;
  if not ok then raise exception 'NP2 failed: delete allowed'; end if;
  raise notice 'NP2 pass';
end $$;
rollback;
