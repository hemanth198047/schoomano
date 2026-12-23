-- B176: an old delivery that failed (or that the receiver lost) can be sent again, up to five times, while its event is under 30 days old.
alter table webhook_delivery add column replay_count integer not null default 0 check (replay_count between 0 and 5);
alter table webhook_delivery add column replayed_at timestamptz;
grant select (replay_count, replayed_at) on webhook_delivery to schoomano_app;

create function webhook_replay(p_delivery uuid) returns text language plpgsql security definer set search_path = public as $$
declare t uuid := app_current_tenant(); d webhook_delivery%rowtype; occurred timestamptz; act boolean;
begin
  if t is null then return 'NOT_FOUND'; end if;
  select * into d from webhook_delivery where id = p_delivery and tenant_id = t for update;
  if not found then return 'NOT_FOUND'; end if;
  select e.active into act from webhook_endpoint e where e.id = d.endpoint_id and e.tenant_id = t;
  if not coalesce(act, false) then return 'ENDPOINT_OFF'; end if;
  if d.status = 'PENDING' then return 'STILL_PENDING'; end if;
  select occurred_at into occurred from outbox_event where id = d.outbox_event_id;
  if occurred < now() - interval '30 days' then return 'TOO_OLD'; end if;
  if d.replay_count >= 5 then return 'LIMIT'; end if;
  update webhook_delivery set status = 'PENDING', attempts = 0, next_attempt_at = now(), last_error = null, last_status = null,
         replay_count = replay_count + 1, replayed_at = now() where id = d.id;
  return 'OK';
end $$;
revoke all on function webhook_replay(uuid) from public;
grant execute on function webhook_replay(uuid) to schoomano_app;
