-- B197 / M30: the history of operational checks is append-only and isolated by school. Run as the owner; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);
do $$ begin
  insert into ops_check_event (tenant_id, check_key, level) values ('10000000-0000-4000-8000-000000000001', 'breakglass', 'ATTENTION');
  begin update ops_check_event set level = 'OK'; raise exception 'H1 failed: edited';
  exception when check_violation or insufficient_privilege then null; end;
  begin delete from ops_check_event; raise exception 'H1 failed: deleted';
  exception when check_violation or insufficient_privilege then null; end;
  begin insert into ops_check_event (tenant_id, check_key, level) values ('10000000-0000-4000-8000-000000000002', 'breakglass', 'OK');
    raise exception 'H1 failed: another school';
  exception when insufficient_privilege or check_violation then null; end;
  begin insert into ops_check_event (tenant_id, check_key, level) values ('10000000-0000-4000-8000-000000000001', 'Bad Key', 'OK');
    raise exception 'H1 failed: bad key';
  exception when check_violation then null; end;
  raise notice 'H1 pass: the history is append-only and per school';
end $$;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000002', true);
do $$ begin
  if (select count(*) from ops_check_event) <> 0 then raise exception 'H2 failed: another school sees the history'; end if;
  raise notice 'H2 pass: schools do not see each other''s history';
end $$;
rollback;
