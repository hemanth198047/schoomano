-- B170 files waiting with a scheduled notice are copied to the sent notice. Run as the schema owner; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;

-- NF1: the files go out with the notice, both copies are whole, a second release adds nothing.
do $$ declare due uuid; n integer; nid uuid; begin
  insert into notice_scheduled (tenant_id, campus_id, title, body, sms_text, send_at, created_by, created_at) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'With a file', 'Body', 'Sms', now() + interval '10 minutes', '13000000-0000-4000-8000-000000000001', now() - interval '1 hour') returning id into due;
  insert into attachment (tenant_id, kind, owner_id, file_name, content_type, size_bytes, sha256, content, uploaded_by) values
    ('10000000-0000-4000-8000-000000000001', 'NOTICE_SCHEDULED', due, 'list.pdf', 'application/pdf', 3, encode(sha256('\x255044'::bytea), 'hex'), '\x255044', '13000000-0000-4000-8000-000000000001');
  alter table notice_scheduled disable trigger notice_scheduled_check;
  update notice_scheduled set send_at = now() - interval '1 minute' where id = due;
  alter table notice_scheduled enable trigger notice_scheduled_check;
  select notice_release_due(10) into n;
  select notice_id into nid from notice_scheduled where id = due;
  if nid is null then raise exception 'NF1 failed: not sent'; end if;
  if (select count(*) from attachment where kind = 'NOTICE' and owner_id = nid and file_name = 'list.pdf' and sha256 = encode(sha256('\x255044'::bytea), 'hex')) <> 1 then
    raise exception 'NF1 failed: file not copied to the sent notice';
  end if;
  select notice_release_due(10) into n;
  if (select count(*) from attachment where kind = 'NOTICE' and owner_id = nid) <> 1 then raise exception 'NF1 failed: copied twice'; end if;
  raise notice 'NF1 pass: files go out with the notice';
end $$;

-- NF2: a notice that is not yet due keeps its files waiting.
do $$ declare later uuid; begin
  insert into notice_scheduled (tenant_id, campus_id, title, body, sms_text, send_at, created_by) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'Waiting', 'Body', 'Sms', now() + interval '1 day', '13000000-0000-4000-8000-000000000001') returning id into later;
  insert into attachment (tenant_id, kind, owner_id, file_name, content_type, size_bytes, sha256, content, uploaded_by) values
    ('10000000-0000-4000-8000-000000000001', 'NOTICE_SCHEDULED', later, 'w.pdf', 'application/pdf', 3, encode(sha256('\x255044'::bytea), 'hex'), '\x255044', '13000000-0000-4000-8000-000000000001');
  perform notice_release_due(10);
  if (select count(*) from attachment where kind = 'NOTICE' and file_name = 'w.pdf') <> 0 then raise exception 'NF2 failed: sent early'; end if;
  raise notice 'NF2 pass: waiting files stay put';
end $$;
rollback;
