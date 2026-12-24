-- B189 / M18: each activity can have up to three leaders who are members of the campus's staff. Until now the lead was only
-- a name. A leader is told when appointed and can find "my activities" from the staff view. Appointments are never edited,
-- only ended; a person leads an activity once at a time; leaders are for open activities.

create table activity_leader (
  id          uuid primary key default gen_random_uuid(),
  tenant_id   uuid not null references tenant(id),
  activity_id uuid not null,
  person_id   uuid not null,
  added_by    uuid not null,
  added_at    timestamptz not null default clock_timestamp(),
  ended_at    timestamptz,
  unique (tenant_id, id),
  foreign key (tenant_id, activity_id) references activity(tenant_id, id),
  foreign key (tenant_id, person_id) references person(tenant_id, id),
  foreign key (tenant_id, added_by) references person(tenant_id, id)
);
create unique index activity_leader_one_active on activity_leader (tenant_id, activity_id, person_id) where ended_at is null;
create index activity_leader_by_person on activity_leader (tenant_id, person_id) where ended_at is null;

create function activity_leader_guard() returns trigger language plpgsql as $$
declare a activity%rowtype;
begin
  if tg_op = 'DELETE' then raise exception 'leaders are kept' using errcode = 'check_violation'; end if;
  if tg_op = 'UPDATE' then
    if (new.activity_id, new.person_id, new.added_by, new.added_at) is distinct from (old.activity_id, old.person_id, old.added_by, old.added_at) then
      raise exception 'an appointment cannot be edited' using errcode = 'check_violation'; end if;
    if old.ended_at is not null then raise exception 'this appointment has already ended' using errcode = 'check_violation'; end if;
    return new;
  end if;
  select * into a from activity where tenant_id = new.tenant_id and id = new.activity_id;
  if a.status <> 'OPEN' then raise exception 'this activity is closed' using errcode = 'check_violation'; end if;
  if new.ended_at is not null then raise exception 'an appointment starts active' using errcode = 'check_violation'; end if;
  if not exists (select 1 from staff_profile s where s.tenant_id = new.tenant_id and s.person_id = new.person_id and s.campus_id = a.campus_id and s.status = 'ACTIVE') then
    raise exception 'a leader must be staff of the campus' using errcode = 'check_violation'; end if;
  if (select count(*) from activity_leader l where l.tenant_id = new.tenant_id and l.activity_id = new.activity_id and l.ended_at is null) >= 3 then
    raise exception 'an activity can have at most 3 leaders' using errcode = 'check_violation'; end if;
  return new;
end $$;
create trigger activity_leader_check before insert or update or delete on activity_leader for each row execute function activity_leader_guard();

alter table activity_leader enable row level security;
alter table activity_leader force row level security;
create policy tenant_isolation on activity_leader using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert, update (ended_at) on activity_leader to schoomano_app;

-- Staff notices about activities (an appointment as a leader) get a kind of their own.
alter table notice drop constraint notice_kind_check;
alter table notice add constraint notice_kind_check
  check (kind in ('ANNOUNCEMENT','ATTENDANCE','SUBSTITUTION','APPROVAL','VISITOR','SECURITY','OPERATIONS','HEALTH','TRANSPORT','SUPPORT','TRIP','ACTIVITY'));

create or replace function notice_tell_staff(p_kind text, p_campus uuid, p_title text, p_body text, p_recipients uuid[], p_created_by uuid)
  returns integer language plpgsql security definer set search_path = public as $$
declare n uuid; r uuid; total integer := 0; t uuid := app_current_tenant(); people uuid[];
begin
  if t is null then raise exception 'no school selected' using errcode = 'check_violation'; end if;
  if p_kind not in ('APPROVAL','VISITOR','SECURITY','OPERATIONS','SUPPORT','ACTIVITY') then raise exception 'not a staff notice kind' using errcode = 'check_violation'; end if;
  if p_recipients is null or cardinality(p_recipients) = 0
     or not exists (select 1 from campus where tenant_id = t and id = p_campus) then
    return 0;
  end if;
  select array_agg(id) into people from person where tenant_id = t and status = 'ACTIVE' and id = any (p_recipients);
  if people is null then return 0; end if;
  insert into notice (tenant_id, campus_id, kind, title, body, sms_text, created_by)
    values (t, p_campus, p_kind, left(p_title, 120), left(p_body, 2000), left(p_title, 160), p_created_by) returning id into n;
  foreach r in array people loop
    insert into notice_delivery (tenant_id, notice_id, recipient_person_id, channel, status, sent_at)
      values (t, n, r, 'IN_APP', 'SENT', now()) on conflict do nothing;
    insert into notice_delivery (tenant_id, notice_id, recipient_person_id, channel, status, skipped_reason)
      values (t, n, r, 'SMS', 'SKIPPED', 'staff notices are in-app only') on conflict do nothing;
    total := total + 1;
  end loop;
  return total;
end $$;
