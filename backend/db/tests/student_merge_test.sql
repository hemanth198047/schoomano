-- B212: a merged student record points to the one kept, cannot be un-merged, and takes no new links or enrollments. Owner run; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
insert into person (id, tenant_id, school_ref, given_name) values ('13000000-0000-4000-8000-0000000a0001', '10000000-0000-4000-8000-000000000001', 'DUP-1', 'Dup');
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);
do $$ begin
  begin update person set status = 'MERGED' where id = '13000000-0000-4000-8000-0000000a0001'; raise exception 'M1 failed';
  exception when check_violation then null; end;
  begin update person set status = 'MERGED', merged_into = id where id = '13000000-0000-4000-8000-0000000a0001'; raise exception 'M1 failed: self';
  exception when check_violation then null; end;
  update person set status = 'MERGED', merged_into = '13000000-0000-4000-8000-000000000020' where id = '13000000-0000-4000-8000-0000000a0001';
  raise notice 'M1 pass: merges into another active record only';
  begin update person set status = 'ACTIVE', merged_into = null where id = '13000000-0000-4000-8000-0000000a0001'; raise exception 'M2 failed';
  exception when check_violation then null; end;
  raise notice 'M2 pass: a merge cannot be undone';
  begin insert into guardian_relationship (tenant_id, guardian_person_id, student_person_id, relationship_type)
    values ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000010', '13000000-0000-4000-8000-0000000a0001', 'MOTHER');
    raise exception 'M3 failed';
  exception when check_violation then null; end;
  begin update person set status = 'MERGED', merged_into = '13000000-0000-4000-8000-0000000a0001' where id = '13000000-0000-4000-8000-000000000021'; raise exception 'M3 failed: into a merged record';
  exception when check_violation then null; end;
  raise notice 'M3 pass: a merged record takes no new links and cannot be kept';
end $$;
rollback;
