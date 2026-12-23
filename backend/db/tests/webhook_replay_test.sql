-- B176 replaying a delivery. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
insert into webhook_endpoint (id, tenant_id, name, url, secret, event_types) values
  ('1f000000-0000-4000-8000-0000000000f1', '10000000-0000-4000-8000-000000000001', 'Replay', 'https://f.example.test/hook', 'whsec_f', '{attendance.absent}');
insert into outbox_event (id, tenant_id, aggregate_type, aggregate_id, event_type, payload, occurred_at) values
  ('1e100000-0000-4000-8000-0000000000f1', '10000000-0000-4000-8000-000000000001', 'attendance', 'x', 'attendance.absent', '{}', now()),
  ('1e100000-0000-4000-8000-0000000000f2', '10000000-0000-4000-8000-000000000001', 'attendance', 'x', 'attendance.absent', '{}', now());
insert into webhook_delivery (id, tenant_id, endpoint_id, outbox_event_id, status, attempts, last_error) values
  ('1d000000-0000-4000-8000-0000000000f1', '10000000-0000-4000-8000-000000000001', '1f000000-0000-4000-8000-0000000000f1', '1e100000-0000-4000-8000-0000000000f1', 'FAILED', 5, 'timeout'),
  ('1d000000-0000-4000-8000-0000000000f2', '10000000-0000-4000-8000-000000000001', '1f000000-0000-4000-8000-0000000000f1', '1e100000-0000-4000-8000-0000000000f2', 'PENDING', 0, null);
alter table outbox_event disable trigger all;
update outbox_event set occurred_at = now() - interval '40 days' where id = '1e100000-0000-4000-8000-0000000000f2';
alter table outbox_event enable trigger all;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- WR1: a failed delivery goes back in the queue once per request, a waiting one is left alone.
do $$ begin
  if webhook_replay('1d000000-0000-4000-8000-0000000000f2') <> 'STILL_PENDING' then raise exception 'WR1 failed: pending replayed'; end if;
  if webhook_replay('1d000000-0000-4000-8000-0000000000f1') <> 'OK' then raise exception 'WR1 failed: failed not replayed'; end if;
  if (select status || attempts::text || replay_count::text from webhook_delivery where id = '1d000000-0000-4000-8000-0000000000f1') <> 'PENDING01' then raise exception 'WR1 failed: state after replay'; end if;
  if webhook_replay('1d000000-0000-4000-8000-0000000000f1') <> 'STILL_PENDING' then raise exception 'WR1 failed: replayed while waiting'; end if;
  if webhook_replay(gen_random_uuid()) <> 'NOT_FOUND' then raise exception 'WR1 failed: unknown'; end if;
  raise notice 'WR1 pass: replay puts a delivery back in the queue';
end $$;

-- WR2: no more than five replays, nothing older than 30 days, nothing for a switched-off endpoint.
do $$ declare i int; begin
  for i in 2..5 loop
    reset role; update webhook_delivery set status = 'FAILED' where id = '1d000000-0000-4000-8000-0000000000f1';
    set local role schoomano_app; perform set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);
    if webhook_replay('1d000000-0000-4000-8000-0000000000f1') <> 'OK' then raise exception 'WR2 failed: replay % refused', i; end if;
  end loop;
  reset role; update webhook_delivery set status = 'FAILED' where id = '1d000000-0000-4000-8000-0000000000f1';
  set local role schoomano_app; perform set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);
  if webhook_replay('1d000000-0000-4000-8000-0000000000f1') <> 'LIMIT' then raise exception 'WR2 failed: sixth replay allowed'; end if;
  reset role; update webhook_delivery set status = 'FAILED' where id = '1d000000-0000-4000-8000-0000000000f2';
  set local role schoomano_app; perform set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);
  if webhook_replay('1d000000-0000-4000-8000-0000000000f2') <> 'TOO_OLD' then raise exception 'WR2 failed: old event replayed'; end if;
  reset role; update webhook_endpoint set active = false, disabled_at = now(), disabled_reason = 'test' where id = '1f000000-0000-4000-8000-0000000000f1';
  update webhook_delivery set replay_count = 0, status = 'FAILED' where id = '1d000000-0000-4000-8000-0000000000f1';
  set local role schoomano_app; perform set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);
  if webhook_replay('1d000000-0000-4000-8000-0000000000f1') <> 'ENDPOINT_OFF' then raise exception 'WR2 failed: switched-off endpoint'; end if;
  raise notice 'WR2 pass: limits';
end $$;
rollback;
