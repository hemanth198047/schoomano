-- B134 activity waiting lists. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
insert into activity (id, tenant_id, campus_id, academic_year_id, name, kind, capacity) values
  ('1e000000-0000-4000-8000-0000000000a1', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001',
   '15000000-0000-4000-8000-000000000001', 'Chess WL', 'CLUB', 1),
  ('1e000000-0000-4000-8000-0000000000a2', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001',
   '15000000-0000-4000-8000-000000000001', 'Open WL', 'CLUB', null);
insert into person (id, tenant_id, school_ref, given_name, family_name) values
  ('13000000-0000-4000-8000-0000000000b9', '10000000-0000-4000-8000-000000000001', 'STU-WL-1', 'Waiting', 'Child');
insert into student_enrollment (tenant_id, student_person_id, campus_id, academic_year_id, programme_id) values
  ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-0000000000b9', '12000000-0000-4000-8000-000000000001', '15000000-0000-4000-8000-000000000001',
   '14000000-0000-4000-8000-000000000001');
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);
create temp table ids (k text primary key, v uuid);
grant all on ids to schoomano_app;

-- WL1: a child can wait only for an open activity that is full, in a year they are enrolled, and not when already a member.
do $$ declare w uuid; begin
  begin insert into activity_waitlist (tenant_id, activity_id, student_person_id, added_by) values
    ('10000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-0000000000a1', '13000000-0000-4000-8000-0000000000b9', '13000000-0000-4000-8000-000000000002');
    raise exception 'WL1 failed: waited while seats were free'; exception when check_violation then null; end;
  insert into activity_member (tenant_id, activity_id, student_person_id) values
    ('10000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-0000000000a1', '13000000-0000-4000-8000-000000000020');
  begin insert into activity_waitlist (tenant_id, activity_id, student_person_id, added_by) values
    ('10000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-0000000000a1', '13000000-0000-4000-8000-000000000020', '13000000-0000-4000-8000-000000000002');
    raise exception 'WL1 failed: a member waited'; exception when check_violation then null; end;
  begin insert into activity_waitlist (tenant_id, activity_id, student_person_id, added_by) values
    ('10000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-0000000000a1', '13000000-0000-4000-8000-000000000021', '13000000-0000-4000-8000-000000000002');
    raise exception 'WL1 failed: a child of another year waited'; exception when check_violation then null; end;
  begin insert into activity_waitlist (tenant_id, activity_id, student_person_id, added_by) values
    ('10000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-0000000000a2', '13000000-0000-4000-8000-0000000000b9', '13000000-0000-4000-8000-000000000002');
    raise exception 'WL1 failed: waited for an activity without a limit'; exception when check_violation then null; end;
  insert into activity_waitlist (tenant_id, activity_id, student_person_id, added_by) values
    ('10000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-0000000000a1', '13000000-0000-4000-8000-0000000000b9', '13000000-0000-4000-8000-000000000002') returning id into w;
  insert into ids values ('w', w);
  begin insert into activity_waitlist (tenant_id, activity_id, student_person_id, added_by) values
    ('10000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-0000000000a1', '13000000-0000-4000-8000-0000000000b9', '13000000-0000-4000-8000-000000000002');
    raise exception 'WL1 failed: waited twice'; exception when unique_violation then null; end;
  raise notice 'WL1 pass';
end $$;

-- WL2: an entry is closed once with who did it, never edited, deleted or reopened.
do $$ declare w uuid; begin
  select v into w from ids where k = 'w';
  begin update activity_waitlist set status = 'REMOVED' where id = w; raise exception 'WL2 failed: closed without who';
  exception when check_violation then null; end;
  begin update activity_waitlist set student_person_id = '13000000-0000-4000-8000-000000000020' where id = w; raise exception 'WL2 failed: edited';
  exception when check_violation or insufficient_privilege then null; end;
  update activity_waitlist set status = 'PROMOTED', closed_by = '13000000-0000-4000-8000-000000000002', closed_at = now() where id = w;
  begin update activity_waitlist set status = 'REMOVED', closed_by = '13000000-0000-4000-8000-000000000002', closed_at = now() where id = w;
    raise exception 'WL2 failed: closed twice'; exception when check_violation then null; end;
  begin update activity_waitlist set status = 'WAITING', closed_by = null, closed_at = null where id = w; raise exception 'WL2 failed: reopened';
  exception when check_violation then null; end;
  perform set_config('app.tenant_id', '20000000-0000-4000-8000-000000000001', true);
  if exists (select 1 from activity_waitlist) then raise exception 'WL2 failed: other school sees the list'; end if;
  raise notice 'WL2 pass';
end $$;
rollback;
\echo activity_waitlist_test OK
