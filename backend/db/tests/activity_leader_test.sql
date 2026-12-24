-- B189 activity leaders. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
insert into activity (id, tenant_id, campus_id, academic_year_id, name, kind) values
  ('1e000000-0000-4000-8000-0000000000d1', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', '15000000-0000-4000-8000-000000000001', 'Leader club', 'CLUB'),
  ('1e000000-0000-4000-8000-0000000000d2', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', '15000000-0000-4000-8000-000000000001', 'Shut club', 'CLUB');
update activity set status = 'CLOSED' where id = '1e000000-0000-4000-8000-0000000000d2';
insert into person (id, tenant_id, school_ref, given_name, family_name) values
  ('13000000-0000-4000-8000-0000000000d1', '10000000-0000-4000-8000-000000000001', 'STF-D1', 'Lead', 'One'),
  ('13000000-0000-4000-8000-0000000000d2', '10000000-0000-4000-8000-000000000001', 'STF-D2', 'Lead', 'Two'),
  ('13000000-0000-4000-8000-0000000000d3', '10000000-0000-4000-8000-000000000001', 'STF-D3', 'Lead', 'Three'),
  ('13000000-0000-4000-8000-0000000000d4', '10000000-0000-4000-8000-000000000001', 'STF-D4', 'Lead', 'Four'),
  ('13000000-0000-4000-8000-0000000000d5', '10000000-0000-4000-8000-000000000001', 'STF-D5', 'Lead', 'Five');
insert into staff_profile (tenant_id, person_id, campus_id, employee_no, designation, employment_type, joined_on, status)
  select '10000000-0000-4000-8000-000000000001', id, '12000000-0000-4000-8000-000000000001', 'E-' || school_ref, 'Teacher', 'FULL_TIME', '2020-04-01', 'ACTIVE'
    from person where school_ref in ('STF-D1','STF-D2','STF-D3','STF-D4');
insert into staff_profile (tenant_id, person_id, campus_id, employee_no, designation, employment_type, joined_on, status) values
  ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-0000000000d5', '12000000-0000-4000-8000-000000000002', 'E-STF-D5', 'Teacher', 'FULL_TIME', '2020-04-01', 'ACTIVE');
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- AL1: staff of the campus lead an open activity, once each, at most three at a time.
do $$ begin
  begin insert into activity_leader (tenant_id, activity_id, person_id, added_by) values
    ('10000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-0000000000d1', '13000000-0000-4000-8000-0000000000d5', '13000000-0000-4000-8000-000000000001');
    raise exception 'AL1 failed: staff of another campus'; exception when check_violation then null; end;
  insert into activity_leader (tenant_id, activity_id, person_id, added_by) values
    ('10000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-0000000000d1', '13000000-0000-4000-8000-0000000000d1', '13000000-0000-4000-8000-000000000001'),
    ('10000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-0000000000d1', '13000000-0000-4000-8000-0000000000d2', '13000000-0000-4000-8000-000000000001'),
    ('10000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-0000000000d1', '13000000-0000-4000-8000-0000000000d3', '13000000-0000-4000-8000-000000000001');
  begin insert into activity_leader (tenant_id, activity_id, person_id, added_by) values
    ('10000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-0000000000d1', '13000000-0000-4000-8000-0000000000d4', '13000000-0000-4000-8000-000000000001');
    raise exception 'AL1 failed: fourth leader'; exception when check_violation then null; end;
  begin insert into activity_leader (tenant_id, activity_id, person_id, added_by) values
    ('10000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-0000000000d1', '13000000-0000-4000-8000-0000000000d1', '13000000-0000-4000-8000-000000000001');
    raise exception 'AL1 failed: same leader twice'; exception when unique_violation or check_violation then null; end;
  begin insert into activity_leader (tenant_id, activity_id, person_id, added_by) values
    ('10000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-0000000000d2', '13000000-0000-4000-8000-0000000000d1', '13000000-0000-4000-8000-000000000001');
    raise exception 'AL1 failed: leader on a closed activity'; exception when check_violation then null; end;
  begin insert into activity_leader (tenant_id, activity_id, person_id, added_by) values
    ('10000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-0000000000d1', '13000000-0000-4000-8000-000000000020', '13000000-0000-4000-8000-000000000001');
    raise exception 'AL1 failed: a student as leader'; exception when check_violation then null; end;
  raise notice 'AL1 pass: staff only, once, three at most, open activities';
end $$;

-- AL2: an appointment is ended, not edited or deleted; an ended one makes room; isolated.
do $$ begin
  update activity_leader set ended_at = now() where person_id = '13000000-0000-4000-8000-0000000000d3';
  begin update activity_leader set ended_at = null; raise exception 'AL2 failed: revived';
  exception when check_violation then null; end;
  begin update activity_leader set person_id = '13000000-0000-4000-8000-0000000000d4'; raise exception 'AL2 failed: edited';
  exception when check_violation or insufficient_privilege then null; end;
  begin delete from activity_leader; raise exception 'AL2 failed: deleted';
  exception when check_violation or insufficient_privilege then null; end;
  insert into activity_leader (tenant_id, activity_id, person_id, added_by) values
    ('10000000-0000-4000-8000-000000000001', '1e000000-0000-4000-8000-0000000000d1', '13000000-0000-4000-8000-0000000000d4', '13000000-0000-4000-8000-000000000001');
  perform set_config('app.tenant_id', '10000000-0000-4000-8000-000000000002', true);
  if (select count(*) from activity_leader) <> 0 then raise exception 'AL2 failed: another school sees leaders'; end if;
  raise notice 'AL2 pass: ended not edited, room made, isolated';
end $$;
rollback;
