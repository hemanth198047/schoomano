-- B205: a file lives either in the database or under a key of its own school; the checks on stored bytes still hold. Owner run; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

do $$ declare k text := '10000000-0000-4000-8000-000000000001/ab/' || gen_random_uuid(); begin
  -- F1: a file with a key and no bytes is kept; with both, or neither, it is refused.
  insert into attachment (tenant_id, kind, owner_id, file_name, content_type, size_bytes, sha256, storage_key, uploaded_by) values
    ('10000000-0000-4000-8000-000000000001', 'NOTICE', gen_random_uuid(), 'a.pdf', 'application/pdf', 10, repeat('a', 64), k, '13000000-0000-4000-8000-000000000001');
  begin insert into attachment (tenant_id, kind, owner_id, file_name, content_type, size_bytes, sha256, content, storage_key, uploaded_by) values
    ('10000000-0000-4000-8000-000000000001', 'NOTICE', gen_random_uuid(), 'a.pdf', 'application/pdf', 1, encode(sha256('x'::bytea), 'hex'), 'x'::bytea, k, '13000000-0000-4000-8000-000000000001');
    raise exception 'F1 failed: both homes';
  exception when check_violation then null; end;
  begin insert into attachment (tenant_id, kind, owner_id, file_name, content_type, size_bytes, sha256, uploaded_by) values
    ('10000000-0000-4000-8000-000000000001', 'NOTICE', gen_random_uuid(), 'a.pdf', 'application/pdf', 1, repeat('a', 64), '13000000-0000-4000-8000-000000000001');
    raise exception 'F1 failed: no home';
  exception when check_violation then null; end;
  raise notice 'F1 pass: one home per file';
end $$;

do $$ begin
  -- F2: a key must be of the file's own school and well formed (no path tricks).
  begin insert into attachment (tenant_id, kind, owner_id, file_name, content_type, size_bytes, sha256, storage_key, uploaded_by) values
    ('10000000-0000-4000-8000-000000000001', 'NOTICE', gen_random_uuid(), 'a.pdf', 'application/pdf', 10, repeat('a', 64),
     '10000000-0000-4000-8000-000000000002/ab/' || gen_random_uuid(), '13000000-0000-4000-8000-000000000001');
    raise exception 'F2 failed: another school''s key';
  exception when check_violation then if sqlerrm not like '%own school%' then raise; end if; end;
  begin insert into attachment (tenant_id, kind, owner_id, file_name, content_type, size_bytes, sha256, storage_key, uploaded_by) values
    ('10000000-0000-4000-8000-000000000001', 'NOTICE', gen_random_uuid(), 'a.pdf', 'application/pdf', 10, repeat('a', 64), '../../etc/passwd', '13000000-0000-4000-8000-000000000001');
    raise exception 'F2 failed: path trick';
  exception when check_violation then null; end;
  begin insert into attachment (tenant_id, kind, owner_id, file_name, content_type, size_bytes, sha256, content, uploaded_by) values
    ('10000000-0000-4000-8000-000000000001', 'NOTICE', gen_random_uuid(), 'a.pdf', 'application/pdf', 5, encode(sha256('x'::bytea), 'hex'), 'x'::bytea, '13000000-0000-4000-8000-000000000001');
    raise exception 'F2 failed: size not checked';
  exception when check_violation then null; end;
  raise notice 'F2 pass: keys stay inside the school';
end $$;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000002', true);
do $$ begin
  if (select count(*) from school_file_storage) <> 0 then raise exception 'F3 failed'; end if;
  raise notice 'F3 pass: another school sees no storage choice';
end $$;
rollback;
