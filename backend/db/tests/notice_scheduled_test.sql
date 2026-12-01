-- B114 scheduled notices. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- NS1: the time must be 5 minutes to 90 days away, the wording is fixed, only a waiting one can be cancelled.
do $$ declare s uuid; begin
  begin insert into notice_scheduled (tenant_id, campus_id, title, body, sms_text, send_at, created_by) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'Too soon', 'Body', 'Sms', now() + interval '1 minute', '13000000-0000-4000-8000-000000000001');
    raise exception 'NS1 failed: too soon accepted';
  exception when check_violation then null; end;
  begin insert into notice_scheduled (tenant_id, campus_id, title, body, sms_text, send_at, created_by) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'Too far', 'Body', 'Sms', now() + interval '91 days', '13000000-0000-4000-8000-000000000001');
    raise exception 'NS1 failed: too far accepted';
  exception when check_violation then null; end;
  insert into notice_scheduled (tenant_id, campus_id, title, body, sms_text, send_at, created_by) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'Sports day', 'Bring kit', 'Sms', now() + interval '2 days', '13000000-0000-4000-8000-000000000001')
    returning id into s;
  begin update notice_scheduled set title = 'Edited title' where id = s;
    raise exception 'NS1 failed: title edited';
  exception when insufficient_privilege then null; end;
  reset role;
  begin update notice_scheduled set body = 'rewritten' where id = s;
    raise exception 'NS1 failed: body rewritten by the owner';
  exception when check_violation then null; end;
  set local role schoomano_app;
  begin update notice_scheduled set status = 'SENT' where id = s;
    raise exception 'NS1 failed: sent without a notice';
  exception when check_violation then null; end;
  update notice_scheduled set status = 'CANCELLED', cancelled_at = now() where id = s;
  begin update notice_scheduled set status = 'SCHEDULED', cancelled_at = null where id = s;
    raise exception 'NS1 failed: cancelled one revived';
  exception when check_violation then null; end;
  raise notice 'NS1 pass: schedule limits and cancel-once';
end $$;

-- NS2: a due notice is released as an ordinary announcement, once; a not-yet-due one waits.
do $$ declare due uuid; later uuid; n integer; nid uuid; begin
  reset role;
  insert into notice_scheduled (tenant_id, campus_id, title, body, sms_text, send_at, created_by, created_at) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'Due now', 'Body', 'Sms', now() + interval '10 minutes', '13000000-0000-4000-8000-000000000001', now()) returning id into due;
  insert into notice_scheduled (tenant_id, campus_id, title, body, sms_text, send_at, created_by) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'Not yet', 'Body', 'Sms', now() + interval '1 day', '13000000-0000-4000-8000-000000000001') returning id into later;
  alter table notice_scheduled disable trigger notice_scheduled_check;
  update notice_scheduled set send_at = now() - interval '1 minute' where id = due;
  alter table notice_scheduled enable trigger notice_scheduled_check;
  select notice_release_due(10) into n;
  if n < 1 then raise exception 'NS2 failed: nothing released (%)', n; end if;
  select notice_id into nid from notice_scheduled where id = due;
  if nid is null or not exists (select 1 from notice where id = nid and kind = 'ANNOUNCEMENT' and title = 'Due now') then
    raise exception 'NS2 failed: no announcement made';
  end if;
  if (select status from notice_scheduled where id = later) <> 'SCHEDULED' then raise exception 'NS2 failed: future one released'; end if;
  select notice_release_due(10) into n;
  if n <> 0 or (select count(*) from notice where title = 'Due now') <> 1 then raise exception 'NS2 failed: released twice'; end if;
  raise notice 'NS2 pass: due notices are released once';
end $$;

set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- NS3: a waiting notice can be moved within the allowed window; a failed one can be cancelled, or revived with a new time.
do $$ declare s uuid; f uuid; begin
  insert into notice_scheduled (tenant_id, campus_id, title, body, sms_text, send_at, created_by) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'Move me', 'Body', 'Sms', now() + interval '2 days', '13000000-0000-4000-8000-000000000001')
    returning id into s;
  update notice_scheduled set send_at = now() + interval '3 days' where id = s;
  begin update notice_scheduled set send_at = now() + interval '1 minute' where id = s;
    raise exception 'NS3 failed: moved too soon';
  exception when check_violation then null; end;
  begin update notice_scheduled set send_at = now() + interval '200 days' where id = s;
    raise exception 'NS3 failed: moved too far';
  exception when check_violation then null; end;
  update notice_scheduled set status = 'CANCELLED', cancelled_at = now() where id = s;
  begin update notice_scheduled set send_at = now() + interval '4 days' where id = s;
    raise exception 'NS3 failed: cancelled notice moved';
  exception when check_violation then null; end;
  reset role;
  insert into notice_scheduled (tenant_id, campus_id, title, body, sms_text, send_at, created_by) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'Failed one', 'Body', 'Sms', now() + interval '2 days', '13000000-0000-4000-8000-000000000001')
    returning id into f;
  update notice_scheduled set status = 'FAILED', attempts = 3, last_error = 'boom' where id = f;
  set local role schoomano_app;
  update notice_scheduled set send_at = now() + interval '1 day' where id = f;
  if not exists (select 1 from notice_scheduled where id = f and status = 'SCHEDULED' and attempts = 0 and last_error is null) then
    raise exception 'NS3 failed: failed notice not revived';
  end if;
  reset role;
  update notice_scheduled set status = 'FAILED', attempts = 3, last_error = 'boom' where id = f;
  set local role schoomano_app;
  update notice_scheduled set status = 'CANCELLED', cancelled_at = now() where id = f;
  raise notice 'NS3 pass: moving and reviving';
end $$;
rollback;
