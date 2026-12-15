-- B128 / M17 transport incident log. The attendant or office records a delay, breakdown, accident or behaviour incident on a
-- route. It stays on file; only closing it (with what was done) and telling the route's guardians (once) change it afterwards.
create table transport_incident (
  id             uuid primary key default gen_random_uuid(),
  tenant_id      uuid not null references tenant(id),
  campus_id      uuid not null,
  route_id       uuid not null,
  kind           text not null check (kind in ('DELAY','BREAKDOWN','ACCIDENT','BEHAVIOUR','OTHER')),
  severity       text not null check (severity in ('MINOR','MAJOR')),
  description    text not null check (char_length(btrim(description)) between 5 and 500),
  occurred_at    timestamptz not null default now(),
  reported_by    uuid not null,
  reported_at    timestamptz not null default now(),
  status         text not null default 'OPEN' check (status in ('OPEN','RESOLVED')),
  resolution     text check (resolution is null or char_length(btrim(resolution)) between 5 and 500),
  resolved_by    uuid,
  resolved_at    timestamptz,
  notified_at    timestamptz,
  notified_count int,
  foreign key (tenant_id, campus_id) references campus(tenant_id, id),
  foreign key (tenant_id, route_id) references transport_route(tenant_id, id),
  foreign key (tenant_id, reported_by) references person(tenant_id, id),
  foreign key (tenant_id, resolved_by) references person(tenant_id, id),
  check ((status = 'RESOLVED') = (resolution is not null and resolved_by is not null and resolved_at is not null)),
  check ((notified_at is null) = (notified_count is null))
);
create index transport_incident_by_route on transport_incident (tenant_id, route_id, occurred_at desc);
alter table transport_incident enable row level security;
alter table transport_incident force row level security;
create policy tenant_isolation on transport_incident using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert, update (status, resolution, resolved_by, resolved_at) on transport_incident to schoomano_app;

create function transport_incident_guard() returns trigger language plpgsql as $$
declare rc uuid;
begin
  if tg_op = 'DELETE' then raise exception 'incidents are kept' using errcode = 'check_violation'; end if;
  if tg_op = 'INSERT' then
    select campus_id into rc from transport_route where tenant_id = new.tenant_id and id = new.route_id;
    if rc is distinct from new.campus_id then raise exception 'the route belongs to another campus' using errcode = 'check_violation'; end if;
    if new.status <> 'OPEN' or new.notified_at is not null then raise exception 'an incident starts open and untold' using errcode = 'check_violation'; end if;
    if new.occurred_at > now() + interval '5 minutes' then raise exception 'an incident cannot be in the future' using errcode = 'check_violation'; end if;
    return new;
  end if;
  if (new.tenant_id, new.campus_id, new.route_id, new.kind, new.severity, new.description, new.occurred_at, new.reported_by, new.reported_at)
     is distinct from (old.tenant_id, old.campus_id, old.route_id, old.kind, old.severity, old.description, old.occurred_at, old.reported_by, old.reported_at) then
    raise exception 'an incident is kept as reported' using errcode = 'check_violation'; end if;
  if old.status = 'RESOLVED' and (new.status, new.resolution, new.resolved_by, new.resolved_at) is distinct from (old.status, old.resolution, old.resolved_by, old.resolved_at) then
    raise exception 'a closed incident stays closed' using errcode = 'check_violation'; end if;
  if old.notified_at is not null and (new.notified_at, new.notified_count) is distinct from (old.notified_at, old.notified_count) then
    raise exception 'guardians were already told' using errcode = 'check_violation'; end if;
  return new;
end $$;
create trigger transport_incident_guard before insert or update or delete on transport_incident for each row execute function transport_incident_guard();

-- Tells the guardians of every child on the route, once. Behaviour incidents are never sent: they name no one and concern the school.
create function transport_incident_notify(p_incident uuid) returns integer
  language plpgsql security definer set search_path = public as $$
declare t uuid := app_current_tenant(); i transport_incident%rowtype; r transport_route%rowtype; s record; g record; nid uuid; total integer := 0; headline text;
begin
  if t is null then raise exception 'no school selected' using errcode = 'check_violation'; end if;
  select * into i from transport_incident where id = p_incident and tenant_id = t for update;
  if not found then raise exception 'incident not found' using errcode = 'check_violation'; end if;
  if i.kind = 'BEHAVIOUR' then raise exception 'behaviour incidents are not sent to guardians' using errcode = 'check_violation'; end if;
  if i.notified_at is not null then raise exception 'guardians were already told' using errcode = 'check_violation'; end if;
  select * into r from transport_route where tenant_id = t and id = i.route_id;
  headline := case i.kind when 'DELAY' then 'Bus delayed' when 'BREAKDOWN' then 'Bus breakdown' when 'ACCIDENT' then 'Bus incident' else 'Bus update' end;
  for s in select a.student_person_id, st.given_name from transport_assignment a join person st on st.tenant_id = a.tenant_id and st.id = a.student_person_id
            where a.tenant_id = t and a.route_id = i.route_id and a.status = 'ACTIVE'
  loop
    if not exists (select 1 from notice_audience(t, null, null, s.student_person_id, false)) then continue; end if;
    insert into notice (tenant_id, campus_id, kind, title, body, sms_text, created_by)
    values (t, i.campus_id, 'TRANSPORT', headline || ': ' || r.name,
            i.description || ' (route ' || r.name || ', ' || to_char(i.occurred_at at time zone 'Asia/Kolkata', 'DD Mon HH24:MI') || ').',
            'Schoomano: there is a bus update for your child''s route. Please open the app.', i.reported_by)
    returning id into nid;
    for g in select * from notice_audience(t, null, null, s.student_person_id, false) loop
      perform notice_deliver(t, nid, g.guardian_id, g.student_id);
      total := total + 1;
    end loop;
  end loop;
  update transport_incident set notified_at = now(), notified_count = total where id = p_incident;
  return total;
end $$;
revoke all on function transport_incident_notify(uuid) from public;
grant execute on function transport_incident_notify(uuid) to schoomano_app;
