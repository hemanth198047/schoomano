-- B100 files attached to a lesson plan. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- The seeds hold no syllabus unit, so make one as the owner, then go back to the app role.
reset role;
create function pg_temp.unit() returns uuid language sql as $$
  insert into curriculum_unit (tenant_id, grade_level_id, subject_id, ordinal, title, created_by)
  select '10000000-0000-4000-8000-000000000001', g.id, s.id, 191, 'File test unit', '13000000-0000-4000-8000-000000000001'
    from grade_level g join subject s on s.programme_id = g.programme_id limit 1 returning id $$;
create temp table unit_for_test as select pg_temp.unit() as id;
grant select on unit_for_test to schoomano_app;
set local role schoomano_app;

create function pg_temp.plan() returns uuid language sql as $$
  insert into lesson_plan (tenant_id, unit_id, title, objectives, author_id)
  values ('10000000-0000-4000-8000-000000000001', (select id from unit_for_test), 'Fractions in the kitchen', 'Add halves and quarters', '13000000-0000-4000-8000-000000000002')
  returning id $$;
create function pg_temp.file(p uuid, body bytea default '\x255044462d312e340a', declared int default null, hash text default null) returns uuid language sql as $$
  insert into lesson_plan_file (tenant_id, plan_id, file_name, content_type, size_bytes, sha256, content, uploaded_by)
  values ('10000000-0000-4000-8000-000000000001', p, 'worksheet.pdf', 'application/pdf', coalesce(declared, octet_length(body)),
          coalesce(hash, encode(sha256(body), 'hex')), body, '13000000-0000-4000-8000-000000000002')
  returning id $$;

-- LF1: what is stored must be what was declared: size and checksum; and the file kind and size are limited.
do $$ declare p uuid; begin
  p := pg_temp.plan();
  perform pg_temp.file(p);
  begin perform pg_temp.file(p, declared => 3);
    raise exception 'LF1 failed: wrong size accepted';
  exception when check_violation then null; end;
  begin perform pg_temp.file(p, hash => repeat('a', 64));
    raise exception 'LF1 failed: wrong checksum accepted';
  exception when check_violation then null; end;
  begin
    insert into lesson_plan_file (tenant_id, plan_id, file_name, content_type, size_bytes, sha256, content, uploaded_by)
    values ('10000000-0000-4000-8000-000000000001', p, 'run.exe', 'application/x-msdownload', 3, encode(sha256('\x414243'), 'hex'), '\x414243', '13000000-0000-4000-8000-000000000002');
    raise exception 'LF1 failed: an executable type accepted';
  exception when check_violation then null; end;
  raise notice 'LF1 pass: size, checksum and type are checked';
end $$;

-- LF2: at most 5 files per plan, counted per plan; removing one makes room.
do $$ declare p uuid := pg_temp.plan(); q uuid := pg_temp.plan(); f uuid; begin
  f := pg_temp.file(p);
  for i in 2..5 loop perform pg_temp.file(p); end loop;
  begin perform pg_temp.file(p);
    raise exception 'LF2 failed: a 6th file accepted';
  exception when check_violation then null; end;
  perform pg_temp.file(q);
  delete from lesson_plan_file where id = f;
  perform pg_temp.file(p);
  raise notice 'LF2 pass: five files a plan, and the count is per plan';
end $$;

-- LF3: a file is never edited (the trigger refuses it even for the owner, not only the app role's missing privilege), but can be removed.
do $$ declare p uuid := pg_temp.plan(); f uuid; begin
  f := pg_temp.file(p);
  reset role;
  begin update lesson_plan_file set file_name = 'other.pdf' where id = f;
    raise exception 'LF3 failed: file edited by the owner';
  exception when check_violation then null; end;
  set local role schoomano_app;
  begin update lesson_plan_file set file_name = 'other.pdf' where id = f;
    raise exception 'LF3 failed: file edited by the app';
  exception when insufficient_privilege then null; end;
  delete from lesson_plan_file where id = f;
  if exists (select 1 from lesson_plan_file where id = f) then raise exception 'LF3 failed: file not removed'; end if;
  raise notice 'LF3 pass: files are never edited and can be removed';
end $$;

-- LF4: deleting the plan deletes its files.
do $$ declare p uuid := pg_temp.plan(); n int; begin
  perform pg_temp.file(p); perform pg_temp.file(p);
  delete from lesson_plan where id = p;
  select count(*) into n from lesson_plan_file where plan_id = p;
  if n <> 0 then raise exception 'LF4 failed: % files outlived their plan', n; end if;
  raise notice 'LF4 pass: files go with their plan';
end $$;

-- LF5: files stay inside their school.
do $$ declare p uuid := pg_temp.plan(); n int; begin
  perform pg_temp.file(p);
  perform set_config('app.tenant_id', '20000000-0000-4000-8000-000000000001', true);
  select count(*) into n from lesson_plan_file;
  if n <> 0 then raise exception 'LF5 failed: another school sees % files', n; end if;
  begin
    insert into lesson_plan_file (tenant_id, plan_id, file_name, content_type, size_bytes, sha256, content, uploaded_by)
    values ('10000000-0000-4000-8000-000000000001', p, 'x.pdf', 'application/pdf', 3, encode(sha256('\x414243'), 'hex'), '\x414243', '13000000-0000-4000-8000-000000000002');
    raise exception 'LF5 failed: wrote into another school';
  exception when insufficient_privilege or check_violation then null; end;
  perform set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);
  raise notice 'LF5 pass: files stay inside their school';
end $$;

rollback;
