-- B163 shared attachments. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
create function pg_temp.att(owner uuid, body bytea, k text default 'HOMEWORK', sz int default null, sum text default null) returns uuid language sql as $$
  insert into attachment (tenant_id, kind, owner_id, file_name, content_type, size_bytes, sha256, content, uploaded_by)
  values ('10000000-0000-4000-8000-000000000001', k, owner, 'sheet.pdf', 'application/pdf', coalesce(sz, octet_length(body)),
          coalesce(sum, encode(sha256(body), 'hex')), body, '13000000-0000-4000-8000-000000000002') returning id $$;
grant execute on function pg_temp.att(uuid, bytea, text, int, text) to schoomano_app;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- AT1: the stored size and checksum must match the bytes; the kind must be known.
do $$ begin
  begin perform pg_temp.att(gen_random_uuid(), '\x25504446'::bytea, 'HOMEWORK', 99); raise exception 'AT1 failed: wrong size'; exception when check_violation then null; end;
  begin perform pg_temp.att(gen_random_uuid(), '\x25504446'::bytea, 'HOMEWORK', null, repeat('0', 64)); raise exception 'AT1 failed: wrong checksum'; exception when check_violation then null; end;
  begin perform pg_temp.att(gen_random_uuid(), '\x25504446'::bytea, 'DIARY'); raise exception 'AT1 failed: unknown kind'; exception when check_violation then null; end;
  raise notice 'AT1 pass';
end $$;

-- AT2: a record has at most 5 files, a file is never edited, another school sees none.
do $$ declare o uuid := gen_random_uuid(); f uuid; begin
  for i in 1..5 loop f := pg_temp.att(o, ('\x2550444600' || lpad(i::text, 2, '0'))::bytea || '\x00'::bytea); end loop;
  begin perform pg_temp.att(o, '\x255044460099'::bytea); raise exception 'AT2 failed: a sixth file'; exception when check_violation then null; end;
  perform pg_temp.att(gen_random_uuid(), '\x255044460098'::bytea);
  begin update attachment set file_name = 'other.pdf' where id = f; raise exception 'AT2 failed: edited'; exception when check_violation or insufficient_privilege then null; end;
  perform set_config('app.tenant_id', '20000000-0000-4000-8000-000000000001', true);
  if exists (select 1 from attachment) then raise exception 'AT2 failed: other school sees files'; end if;
  raise notice 'AT2 pass';
end $$;
rollback;
\echo attachment_test OK
