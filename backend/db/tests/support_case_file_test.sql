-- B101 files kept with a support case. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

create function pg_temp.kase() returns uuid language sql as $$
  insert into student_support_case (tenant_id, student_person_id, category, title, opened_by)
  values ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000020', 'LEARNING', 'Reading support', '13000000-0000-4000-8000-000000000001')
  returning id $$;
create function pg_temp.file(k uuid, body bytea default '\x255044462d312e340a', declared int default null, hash text default null) returns uuid language sql as $$
  insert into support_case_file (tenant_id, case_id, file_name, content_type, size_bytes, sha256, content, uploaded_by)
  values ('10000000-0000-4000-8000-000000000001', k, 'report.pdf', 'application/pdf', coalesce(declared, octet_length(body)),
          coalesce(hash, encode(sha256(body), 'hex')), body, '13000000-0000-4000-8000-000000000001')
  returning id $$;

-- CF1: what is stored is what was declared, and only the accepted kinds.
do $$ declare k uuid := pg_temp.kase(); begin
  perform pg_temp.file(k);
  begin perform pg_temp.file(k, declared => 3); raise exception 'CF1 failed: wrong size accepted';
  exception when check_violation then null; end;
  begin perform pg_temp.file(k, hash => repeat('a', 64)); raise exception 'CF1 failed: wrong checksum accepted';
  exception when check_violation then null; end;
  begin
    insert into support_case_file (tenant_id, case_id, file_name, content_type, size_bytes, sha256, content, uploaded_by)
    values ('10000000-0000-4000-8000-000000000001', k, 'run.exe', 'application/x-msdownload', 3, encode(sha256('\x414243'), 'hex'), '\x414243', '13000000-0000-4000-8000-000000000001');
    raise exception 'CF1 failed: an executable type accepted';
  exception when check_violation then null; end;
  raise notice 'CF1 pass: size, checksum and type are checked';
end $$;

-- CF2: at most 10 files a case, counted per case.
do $$ declare k uuid := pg_temp.kase(); j uuid := pg_temp.kase(); begin
  for i in 1..10 loop perform pg_temp.file(k); end loop;
  begin perform pg_temp.file(k); raise exception 'CF2 failed: an 11th file accepted';
  exception when check_violation then null; end;
  perform pg_temp.file(j);
  raise notice 'CF2 pass: ten files a case, counted per case';
end $$;

-- CF3: files are permanent (the trigger refuses even the owner, not only the app role's missing privilege).
do $$ declare k uuid := pg_temp.kase(); f uuid; begin
  f := pg_temp.file(k);
  reset role;
  begin update support_case_file set file_name = 'other.pdf' where id = f; raise exception 'CF3 failed: edited by the owner';
  exception when check_violation then null; end;
  begin delete from support_case_file where id = f; raise exception 'CF3 failed: deleted by the owner';
  exception when check_violation then null; end;
  set local role schoomano_app;
  begin update support_case_file set file_name = 'other.pdf' where id = f; raise exception 'CF3 failed: edited by the app';
  exception when insufficient_privilege then null; end;
  begin delete from support_case_file where id = f; raise exception 'CF3 failed: deleted by the app';
  exception when insufficient_privilege then null; end;
  raise notice 'CF3 pass: case files are permanent';
end $$;

-- CF4: a closed case takes no new files.
do $$ declare k uuid := pg_temp.kase(); begin
  perform pg_temp.file(k);
  update student_support_case set status = 'CLOSED', closed_reason = 'Settled well', closed_at = now() where id = k;
  begin perform pg_temp.file(k); raise exception 'CF4 failed: file added to a closed case';
  exception when check_violation then null; end;
  raise notice 'CF4 pass: closed cases take no files';
end $$;

-- CF5: files stay inside their school.
do $$ declare k uuid := pg_temp.kase(); n int; begin
  perform pg_temp.file(k);
  perform set_config('app.tenant_id', '20000000-0000-4000-8000-000000000001', true);
  select count(*) into n from support_case_file;
  if n <> 0 then raise exception 'CF5 failed: another school sees % files', n; end if;
  begin
    insert into support_case_file (tenant_id, case_id, file_name, content_type, size_bytes, sha256, content, uploaded_by)
    values ('10000000-0000-4000-8000-000000000001', k, 'x.pdf', 'application/pdf', 3, encode(sha256('\x414243'), 'hex'), '\x414243', '13000000-0000-4000-8000-000000000001');
    raise exception 'CF5 failed: wrote into another school';
  exception when insufficient_privilege or check_violation then null; end;
  perform set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);
  raise notice 'CF5 pass: files stay inside their school';
end $$;

rollback;
