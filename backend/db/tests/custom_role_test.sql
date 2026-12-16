-- B140 custom roles. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);
create temp table ids (k text primary key, v uuid);
grant all on ids to schoomano_app;

-- CR1: the key is custom_ plus a slug, the name is unique among live roles, there is at least one permission.
do $$ declare r uuid; begin
  begin insert into custom_role (tenant_id, role_key, display_name, permissions, created_by) values
    ('10000000-0000-4000-8000-000000000001', 'teacher', 'Fake teacher', array['CAMPUS_READ'], '13000000-0000-4000-8000-000000000001');
    raise exception 'CR1 failed: built-in key'; exception when check_violation then null; end;
  begin insert into custom_role (tenant_id, role_key, display_name, permissions, created_by) values
    ('10000000-0000-4000-8000-000000000001', 'custom_empty', 'Empty role', array[]::text[], '13000000-0000-4000-8000-000000000001');
    raise exception 'CR1 failed: no permissions'; exception when check_violation then null; end;
  insert into custom_role (tenant_id, role_key, display_name, permissions, created_by) values
    ('10000000-0000-4000-8000-000000000001', 'custom_librarian', 'Librarian', array['CAMPUS_READ','STUDENT_READ_BASIC'], '13000000-0000-4000-8000-000000000001') returning id into r;
  insert into ids values ('r', r);
  begin insert into custom_role (tenant_id, role_key, display_name, permissions, created_by) values
    ('10000000-0000-4000-8000-000000000001', 'custom_librarian2', 'LIBRARIAN', array['CAMPUS_READ'], '13000000-0000-4000-8000-000000000001');
    raise exception 'CR1 failed: same name'; exception when unique_violation then null; end;
  raise notice 'CR1 pass';
end $$;

-- CR2: a role's permissions and name may change; its key may not; it retires once, and not while someone holds it; never deleted.
do $$ declare r uuid; begin
  select v into r from ids where k = 'r';
  update custom_role set permissions = array['CAMPUS_READ','ATTENDANCE_READ'], display_name = 'School librarian' where id = r;
  begin update custom_role set role_key = 'custom_other' where id = r; raise exception 'CR2 failed: key changed';
  exception when check_violation or insufficient_privilege then null; end;
  reset role;
  begin update custom_role set role_key = 'custom_other' where id = r; raise exception 'CR2 failed: key changed by owner';
  exception when check_violation then null; end;
  insert into role_grant (tenant_id, person_id, role_key, scope_level, scope_id, reason) values
    ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000005', 'custom_librarian', 'CAMPUS', '12000000-0000-4000-8000-000000000001', 'test');
  begin update custom_role set retired_at = now(), retired_by = '13000000-0000-4000-8000-000000000001' where id = r;
    raise exception 'CR2 failed: retired while held'; exception when check_violation then null; end;
  delete from role_grant where role_key = 'custom_librarian';
  update custom_role set retired_at = now(), retired_by = '13000000-0000-4000-8000-000000000001' where id = r;
  begin update custom_role set permissions = array['CAMPUS_READ'] where id = r; raise exception 'CR2 failed: retired role edited';
  exception when check_violation then null; end;
  begin delete from custom_role where id = r; raise exception 'CR2 failed: deleted';
  exception when check_violation then null; end;
  if not exists (select 1 from custom_role where id = r) then raise exception 'CR2 failed: role vanished'; end if;
  raise notice 'CR2 pass';
end $$;
rollback;
\echo custom_role_test OK
