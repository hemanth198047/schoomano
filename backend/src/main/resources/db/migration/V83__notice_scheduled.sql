-- B114: an announcement written now and sent later. A scheduled notice reaches no one until it is released; at the time it
-- is released the audience is worked out then (new joiners are included, leavers are not), exactly as for an immediate send.
create table notice_scheduled (
  id               uuid primary key default gen_random_uuid(),
  tenant_id        uuid not null references tenant(id),
  campus_id        uuid not null,
  class_section_id uuid,
  title            text not null check (char_length(btrim(title)) between 3 and 120),
  body             text not null check (char_length(btrim(body)) between 1 and 2000),
  sms_text         text not null check (char_length(sms_text) between 1 and 160),
  send_at          timestamptz not null,
  created_by       uuid not null,
  created_at       timestamptz not null default clock_timestamp(),
  status           text not null default 'SCHEDULED' check (status in ('SCHEDULED', 'SENT', 'CANCELLED', 'FAILED')),
  cancelled_at     timestamptz,
  notice_id        uuid,
  attempts         integer not null default 0,
  last_error       text,
  unique (tenant_id, id),
  foreign key (tenant_id, campus_id) references campus(tenant_id, id),
  foreign key (tenant_id, class_section_id) references class_section(tenant_id, id),
  foreign key (tenant_id, created_by) references person(tenant_id, id),
  foreign key (tenant_id, notice_id) references notice(tenant_id, id),
  check ((status = 'SENT') = (notice_id is not null)),
  check ((status = 'CANCELLED') = (cancelled_at is not null))
);
create index notice_scheduled_due on notice_scheduled (send_at) where status = 'SCHEDULED';
create index notice_scheduled_by_campus on notice_scheduled (tenant_id, campus_id, send_at);

alter table notice_scheduled enable row level security;
alter table notice_scheduled force row level security;
create policy tenant_isolation on notice_scheduled using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert, update (status, cancelled_at) on notice_scheduled to schoomano_app;

-- New ones must be for a time between five minutes and ninety days away; the wording and time never change afterwards;
-- the app may only cancel one that is still waiting.
create function notice_scheduled_guard() returns trigger language plpgsql as $$
begin
  if tg_op = 'INSERT' then
    if new.status <> 'SCHEDULED' or new.attempts <> 0 then
      raise exception 'a scheduled notice starts as scheduled' using errcode = 'check_violation';
    end if;
    if new.send_at < now() + interval '5 minutes' or new.send_at > now() + interval '90 days' then
      raise exception 'send time must be between 5 minutes and 90 days from now' using errcode = 'check_violation';
    end if;
    return new;
  end if;
  if (new.tenant_id, new.campus_id, new.class_section_id, new.title, new.body, new.sms_text, new.send_at, new.created_by, new.created_at)
     is distinct from
     (old.tenant_id, old.campus_id, old.class_section_id, old.title, old.body, old.sms_text, old.send_at, old.created_by, old.created_at) then
    raise exception 'a scheduled notice cannot be rewritten' using errcode = 'check_violation';
  end if;
  if old.status <> 'SCHEDULED' and new.status is distinct from old.status then
    raise exception 'this notice has already been settled' using errcode = 'check_violation';
  end if;
  return new;
end $$;
create trigger notice_scheduled_check before insert or update on notice_scheduled for each row execute function notice_scheduled_guard();

-- Releases notices whose time has come, across all schools. Each is published as an ordinary announcement from the person
-- who wrote it. A notice that fails is tried again a few times, then marked failed. Safe from several instances.
create function notice_release_due(p_limit integer) returns integer
  language plpgsql security definer set search_path = public as $$
declare s notice_scheduled%rowtype; nid uuid; done integer := 0;
begin
  for s in select * from notice_scheduled where status = 'SCHEDULED' and send_at <= now()
            order by send_at limit p_limit for update skip locked
  loop
    begin
      perform set_config('app.tenant_id', s.tenant_id::text, true);
      insert into notice (tenant_id, campus_id, class_section_id, kind, title, body, sms_text, created_by)
      values (s.tenant_id, s.campus_id, s.class_section_id, 'ANNOUNCEMENT', s.title, s.body, s.sms_text, s.created_by)
      returning id into nid;
      perform notice_publish(nid);
      update notice_scheduled set status = 'SENT', notice_id = nid where id = s.id;
      done := done + 1;
    exception when others then
      update notice_scheduled
         set attempts = attempts + 1, last_error = left(sqlerrm, 300),
             status = case when attempts + 1 >= 3 then 'FAILED' else 'SCHEDULED' end
       where id = s.id;
    end;
  end loop;
  perform set_config('app.tenant_id', '', true);
  return done;
end $$;
revoke all on function notice_release_due(integer) from public;
grant execute on function notice_release_due(integer) to schoomano_app;
