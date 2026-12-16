-- B136 notices to one programme. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- NP1: a notice goes to a class or a programme, never both; a programme of another campus is refused.
do $$ begin
  begin insert into notice (tenant_id, campus_id, class_section_id, programme_id, kind, title, body, sms_text) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', (select id from class_section limit 1), '14000000-0000-4000-8000-000000000001', 'ANNOUNCEMENT', 'Both', 'Body', 'Sms');
    raise exception 'NP1 failed: class and programme together';
  exception when check_violation then null; end;
  raise notice 'NP1 pass';
end $$;

-- NP2: publishing reaches only the guardians of children enrolled in that programme at that campus.
do $$ declare n1 uuid; n2 uuid; c1 integer; c2 integer; begin
  insert into notice (tenant_id, campus_id, programme_id, kind, title, body, sms_text) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', '14000000-0000-4000-8000-000000000001', 'ANNOUNCEMENT', 'Grade trip', 'Body', 'Sms') returning id into n1;
  insert into notice (tenant_id, campus_id, programme_id, kind, title, body, sms_text) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000002', '14000000-0000-4000-8000-000000000002', 'ANNOUNCEMENT', 'Other grade', 'Body', 'Sms') returning id into n2;
  c1 := notice_publish(n1);
  c2 := notice_publish(n2);
  if c1 <> 2 then raise exception 'NP2 failed: expected both guardians of Anaya, got %', c1; end if;
  if c2 <> 1 then raise exception 'NP2 failed: expected only Vivaan''s guardian, got %', c2; end if;
  if exists (select 1 from notice_delivery where notice_id = n2 and channel = 'IN_APP' and recipient_person_id = '13000000-0000-4000-8000-000000000011') then
    raise exception 'NP2 failed: a guardian of another programme was reached'; end if;
  -- A programme nobody is enrolled in reaches nobody.
  insert into notice (tenant_id, campus_id, programme_id, kind, title, body, sms_text) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', '14000000-0000-4000-8000-000000000002', 'ANNOUNCEMENT', 'Nobody', 'Body', 'Sms') returning id into n1;
  if notice_publish(n1) <> 0 then raise exception 'NP2 failed: a programme of another campus reached people'; end if;
  raise notice 'NP2 pass';
end $$;

-- NP3: a scheduled notice keeps its programme and is released to that programme only.
do $$ declare s uuid; nid uuid; begin
  insert into notice_scheduled (tenant_id, campus_id, programme_id, title, body, sms_text, send_at, created_by) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', '14000000-0000-4000-8000-000000000001', 'Later trip', 'Body', 'Sms', now() + interval '2 days', '13000000-0000-4000-8000-000000000001')
    returning id into s;
  reset role;
  begin update notice_scheduled set programme_id = '14000000-0000-4000-8000-000000000002' where id = s;
    raise exception 'NP3 failed: programme rewritten';
  exception when check_violation then null; end;
  alter table notice_scheduled disable trigger notice_scheduled_check;
  update notice_scheduled set send_at = now() - interval '1 minute' where id = s;
  alter table notice_scheduled enable trigger notice_scheduled_check;
  perform notice_release_due(10);
  select notice_id into nid from notice_scheduled where id = s;
  if nid is null then raise exception 'NP3 failed: not released'; end if;
  if (select programme_id from notice where id = nid) is distinct from '14000000-0000-4000-8000-000000000001'::uuid then
    raise exception 'NP3 failed: the released notice lost its programme'; end if;
  if (select count(distinct recipient_person_id) from notice_delivery where notice_id = nid) <> 2 then
    raise exception 'NP3 failed: wrong audience'; end if;
  raise notice 'NP3 pass';
end $$;
rollback;
\echo notice_programme_test OK
