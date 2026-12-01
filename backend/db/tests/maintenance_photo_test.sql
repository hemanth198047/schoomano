-- B117 maintenance photos. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

create function pg_temp.req() returns uuid language sql as $$
  insert into maintenance_request (tenant_id, campus_id, title, reported_by)
  values ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'Leaking tap', '13000000-0000-4000-8000-000000000001')
  returning id $$;
create function pg_temp.photo(r uuid, body bytea default '\x89504e470d0a1a0a', declared int default null, hash text default null, kind text default 'image/png') returns uuid language sql as $$
  insert into maintenance_photo (tenant_id, request_id, file_name, content_type, size_bytes, sha256, content, uploaded_by)
  values ('10000000-0000-4000-8000-000000000001', r, 'tap.png', kind, coalesce(declared, octet_length(body)),
          coalesce(hash, encode(sha256(body), 'hex')), body, '13000000-0000-4000-8000-000000000001')
  returning id $$;

-- MP1: what is stored is what was declared, and only pictures.
do $$ declare r uuid := pg_temp.req(); begin
  perform pg_temp.photo(r);
  begin perform pg_temp.photo(r, declared => 3); raise exception 'MP1 failed: wrong size accepted';
  exception when check_violation then null; end;
  begin perform pg_temp.photo(r, hash => repeat('a', 64)); raise exception 'MP1 failed: wrong checksum accepted';
  exception when check_violation then null; end;
  begin perform pg_temp.photo(r, kind => 'application/pdf'); raise exception 'MP1 failed: a PDF accepted';
  exception when check_violation then null; end;
  raise notice 'MP1 pass: size, checksum and type are checked';
end $$;

-- MP2: five photos a request, counted per request; a resolved request takes none.
do $$ declare r uuid := pg_temp.req(); o uuid := pg_temp.req(); done uuid := pg_temp.req(); begin
  for i in 1..5 loop perform pg_temp.photo(r); end loop;
  begin perform pg_temp.photo(r); raise exception 'MP2 failed: a 6th photo accepted';
  exception when check_violation then null; end;
  perform pg_temp.photo(o);
  update maintenance_request set status = 'IN_PROGRESS' where id = done;
  update maintenance_request set status = 'RESOLVED', resolution = 'Fixed', resolved_at = now() where id = done;
  begin perform pg_temp.photo(done); raise exception 'MP2 failed: photo added to a resolved request';
  exception when check_violation then null; end;
  raise notice 'MP2 pass: five a request, none once resolved';
end $$;

-- MP3: photos are permanent, even for the owner.
do $$ declare r uuid := pg_temp.req(); p uuid; begin
  p := pg_temp.photo(r);
  reset role;
  begin update maintenance_photo set file_name = 'x.png' where id = p; raise exception 'MP3 failed: edited by the owner';
  exception when check_violation then null; end;
  begin delete from maintenance_photo where id = p; raise exception 'MP3 failed: deleted by the owner';
  exception when check_violation then null; end;
  set local role schoomano_app;
  raise notice 'MP3 pass: photos are permanent';
end $$;
rollback;
