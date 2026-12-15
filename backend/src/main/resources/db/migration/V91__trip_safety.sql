-- B125 / M19 trip safety. A trip gets a written risk assessment, the most children one adult may look after, and an emergency line.
-- Staff are named for the trip. The office sees whether it is ready (plan written, enough adults for the children with consent),
-- can remind guardians who have not answered (at most once a day per child), and on the day gets a sheet of consenting children
-- with their guardians' numbers.
create table trip_plan (
  tenant_id               uuid not null references tenant(id),
  trip_id                 uuid not null,
  risk_assessment         text not null check (char_length(btrim(risk_assessment)) between 20 and 4000),
  max_students_per_staff  int not null check (max_students_per_staff between 1 and 60),
  emergency_line          text not null check (char_length(btrim(emergency_line)) between 5 and 40),
  recorded_by             uuid not null,
  updated_at              timestamptz not null default now(),
  primary key (tenant_id, trip_id),
  foreign key (tenant_id, trip_id) references trip(tenant_id, id),
  foreign key (tenant_id, recorded_by) references person(tenant_id, id)
);
create table trip_staff (
  tenant_id       uuid not null references tenant(id),
  trip_id         uuid not null,
  staff_person_id uuid not null,
  role            text not null check (role in ('LEAD','ATTENDANT')),
  added_by        uuid not null,
  added_at        timestamptz not null default now(),
  primary key (tenant_id, trip_id, staff_person_id),
  foreign key (tenant_id, trip_id) references trip(tenant_id, id),
  foreign key (tenant_id, staff_person_id) references person(tenant_id, id)
);
create unique index trip_staff_one_lead on trip_staff (tenant_id, trip_id) where role = 'LEAD';
create table trip_reminder (
  tenant_id         uuid not null references tenant(id),
  trip_id           uuid not null,
  student_person_id uuid not null,
  reminded_on       date not null,
  primary key (tenant_id, trip_id, student_person_id, reminded_on),
  foreign key (tenant_id, trip_id) references trip(tenant_id, id)
);
alter table trip_plan enable row level security;  alter table trip_plan force row level security;
alter table trip_staff enable row level security; alter table trip_staff force row level security;
alter table trip_reminder enable row level security; alter table trip_reminder force row level security;
create policy tenant_isolation on trip_plan using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
create policy tenant_isolation on trip_staff using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
create policy tenant_isolation on trip_reminder using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert, update (risk_assessment, max_students_per_staff, emergency_line, recorded_by, updated_at) on trip_plan to schoomano_app;
grant select, insert, delete on trip_staff to schoomano_app;
grant select on trip_reminder to schoomano_app;

create function trip_safety_guard() returns trigger language plpgsql as $$
declare tid uuid; st text;
begin
  tid := case when tg_op = 'DELETE' then old.trip_id else new.trip_id end;
  select status into st from trip where id = tid;
  if st <> 'PLANNED' then raise exception 'the trip is not open' using errcode = 'check_violation'; end if;
  if tg_op = 'UPDATE' and new.trip_id <> old.trip_id then raise exception 'a plan stays with its trip' using errcode = 'check_violation'; end if;
  return case when tg_op = 'DELETE' then old else new end;
end $$;
create trigger trip_plan_guard before insert or update on trip_plan for each row execute function trip_safety_guard();
create trigger trip_staff_guard before insert or delete on trip_staff for each row execute function trip_safety_guard();

alter table notice drop constraint notice_kind_check;
alter table notice add constraint notice_kind_check
  check (kind in ('ANNOUNCEMENT','ATTENDANCE','SUBSTITUTION','APPROVAL','VISITOR','SECURITY','OPERATIONS','HEALTH','TRANSPORT','SUPPORT','TRIP'));

-- Reminds the guardians of every invited child who has not answered yet. Open trips only, until the consent deadline.
create function trip_remind_consent(p_trip uuid) returns integer
  language plpgsql security definer set search_path = public as $$
declare t uuid := app_current_tenant(); tr trip%rowtype; s record; g record; nid uuid; total integer := 0;
        today date := (now() at time zone 'Asia/Kolkata')::date;
begin
  if t is null then raise exception 'no school selected' using errcode = 'check_violation'; end if;
  select * into tr from trip where id = p_trip and tenant_id = t;
  if not found then raise exception 'trip not found' using errcode = 'check_violation'; end if;
  if tr.status <> 'PLANNED' then raise exception 'the trip is not open' using errcode = 'check_violation'; end if;
  if today > tr.consent_deadline then raise exception 'the consent deadline has passed' using errcode = 'check_violation'; end if;
  for s in select p.student_person_id, st.given_name from trip_participant p join person st on st.tenant_id = p.tenant_id and st.id = p.student_person_id
            where p.tenant_id = t and p.trip_id = p_trip and p.status = 'INVITED'
              and not exists (select 1 from trip_consent c where c.tenant_id = t and c.trip_id = p_trip and c.student_person_id = p.student_person_id)
              and not exists (select 1 from trip_reminder r where r.tenant_id = t and r.trip_id = p_trip and r.student_person_id = p.student_person_id and r.reminded_on = today)
  loop
    if not exists (select 1 from notice_audience(t, null, null, s.student_person_id, false)) then continue; end if;
    insert into notice (tenant_id, campus_id, kind, title, body, sms_text, created_by)
    values (t, tr.campus_id, 'TRIP', 'Please answer: ' || tr.name,
            'We still need your answer for ' || s.given_name || ' on the trip "' || tr.name || '" to ' || tr.destination || ' on ' || to_char(tr.trip_date, 'DD Mon YYYY')
              || '. Please give or decline consent in the app by ' || to_char(tr.consent_deadline, 'DD Mon YYYY') || '.',
            'Schoomano: a school trip needs your answer. Please open the app.', tr.created_by)
    returning id into nid;
    for g in select * from notice_audience(t, null, null, s.student_person_id, false) loop
      perform notice_deliver(t, nid, g.guardian_id, g.student_id);
      total := total + 1;
    end loop;
    insert into trip_reminder (tenant_id, trip_id, student_person_id, reminded_on) values (t, p_trip, s.student_person_id, today);
  end loop;
  return total;
end $$;
revoke all on function trip_remind_consent(uuid) from public;
grant execute on function trip_remind_consent(uuid) to schoomano_app;

-- Guardians' numbers for the children going, for the day sheet.
create function trip_day_contacts(p_trip uuid)
  returns table (student_id uuid, guardian_name text, mobile text)
  language plpgsql security definer set search_path = public as $$
declare t uuid := app_current_tenant();
begin
  if t is null then raise exception 'no school selected' using errcode = 'check_violation'; end if;
  return query
    select p.student_person_id, trim(coalesce(g.given_name, '') || ' ' || coalesce(g.family_name, '')), g.mobile_e164
      from trip_participant p
      cross join lateral notice_audience(t, null, null, p.student_person_id, false) a
      join person g on g.tenant_id = t and g.id = a.guardian_id
     where p.tenant_id = t and p.trip_id = p_trip and p.status = 'INVITED'
       and (select c.decision from trip_consent c where c.tenant_id = t and c.trip_id = p_trip and c.student_person_id = p.student_person_id
             order by c.decided_at desc, c.id limit 1) = 'GIVEN'
     order by 1, 2;
end $$;
revoke all on function trip_day_contacts(uuid) from public;
grant execute on function trip_day_contacts(uuid) to schoomano_app;
