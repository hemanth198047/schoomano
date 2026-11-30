-- B85 files kept with compliance evidence. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

create function pg_temp.evidence() returns uuid language plpgsql as $$
declare iid uuid; eid uuid; begin
  insert into compliance_item (tenant_id, campus_id, title, category, owner_name, next_due_on, created_by)
    values ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'File test ' || gen_random_uuid(), 'OTHER', 'Office', current_date, '13000000-0000-4000-8000-000000000001')
    returning id into iid;
  insert into compliance_evidence (tenant_id, item_id, done_on, recorded_by)
    values ('10000000-0000-4000-8000-000000000001', iid, current_date, '13000000-0000-4000-8000-000000000001') returning id into eid;
  return eid;
end $$;
create function pg_temp.attach(eid uuid, bytes bytea, size int default null, ctype text default 'application/pdf') returns void language sql as $$
  insert into compliance_evidence_file (tenant_id, evidence_id, file_name, content_type, size_bytes, sha256, content, uploaded_by)
  values ('10000000-0000-4000-8000-000000000001', eid, 'scan.pdf', ctype, coalesce(size, octet_length(bytes)), repeat('a', 64), bytes, '13000000-0000-4000-8000-000000000001') $$;

-- EF1: the stored size must match the bytes, and only the accepted types are kept.
do $$ declare e uuid := pg_temp.evidence(); begin
  perform pg_temp.attach(e, '\x25504446'::bytea);
  begin perform pg_temp.attach(e, '\x25504446'::bytea, 99); raise exception 'EF1 failed: wrong size accepted';
  exception when check_violation then null; end;
  begin perform pg_temp.attach(e, '\x25504446'::bytea, null, 'text/html'); raise exception 'EF1 failed: html accepted';
  exception when check_violation then null; end;
  raise notice 'EF1 pass: size and type are checked';
end $$;

-- EF2: at most 5 files per item of evidence.
do $$ declare e uuid := pg_temp.evidence(); n int; begin
  for n in 1..5 loop perform pg_temp.attach(e, '\x25504446'::bytea); end loop;
  begin perform pg_temp.attach(e, '\x25504446'::bytea); raise exception 'EF2 failed: sixth file accepted';
  exception when check_violation then null; end;
  raise notice 'EF2 pass: five files at most';
end $$;

-- EF3: files are permanent.
do $$ declare e uuid := pg_temp.evidence(); begin
  perform pg_temp.attach(e, '\x25504446'::bytea);
  begin update compliance_evidence_file set file_name = 'other.pdf'; raise exception 'EF3 failed: file edited';
  exception when insufficient_privilege or check_violation then null; end;
  begin delete from compliance_evidence_file; raise exception 'EF3 failed: file deleted';
  exception when insufficient_privilege or check_violation then null; end;
  raise notice 'EF3 pass: files are permanent';
end $$;

rollback;
