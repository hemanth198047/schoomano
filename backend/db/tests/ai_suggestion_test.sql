-- B211: an AI draft is decided once and kept. Owner run; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);
do $$
declare s uuid;
begin
  insert into ai_suggestion (tenant_id, requested_by, kind, input_chars, output)
  values ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000010', 'NOTICE_DRAFT', 40, 'Dear parents') returning id into s;
  begin update ai_suggestion set status = 'ACCEPTED' where id = s; raise exception 'A1 failed: no decision time';
  exception when check_violation then null; end;
  begin update ai_suggestion set output = 'changed' where id = s; raise exception 'A1 failed: edited';
  exception when check_violation or insufficient_privilege then null; end;
  raise notice 'A1 pass: the draft cannot be edited';
  update ai_suggestion set status = 'ACCEPTED', decided_at = now() where id = s;
  begin update ai_suggestion set status = 'DISCARDED', decided_at = now() where id = s; raise exception 'A2 failed';
  exception when check_violation then null; end;
  begin delete from ai_suggestion; raise exception 'A2 failed: deleted';
  exception when check_violation or insufficient_privilege then null; end;
  raise notice 'A2 pass: decided once and kept';
  begin insert into ai_suggestion (tenant_id, requested_by, kind, input_chars, output)
    values ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000010', 'NOTICE_DRAFT', 5000, 'x'); raise exception 'A3 failed';
  exception when check_violation then null; end;
  raise notice 'A3 pass: input length is bounded';
end $$;
rollback;
