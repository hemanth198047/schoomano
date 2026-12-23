-- B151 / M16 staff attendance. HR keeps a daily register of the campus's staff: present, late, half day, absent or on leave.
--  * One mark per person per day; it may be corrected later (the audit log keeps who changed it) but is never deleted.
--  * Only active staff of that campus, never for a future day, and not before they joined or after they left.
--  * "On leave" needs an approved leave request that covers the day; a day of approved leave cannot be marked absent or present.
create table staff_attendance (
  id          uuid primary key default gen_random_uuid(),
  tenant_id   uuid not null references tenant(id),
  campus_id   uuid not null,
  person_id   uuid not null,
  on_date     date not null,
  status      text not null check (status in ('PRESENT','LATE','HALF_DAY','ABSENT','ON_LEAVE')),
  note        text check (note is null or char_length(btrim(note)) between 1 and 300),
  marked_by   uuid not null,
  marked_at   timestamptz not null default now(),
  unique (tenant_id, person_id, on_date),
  foreign key (tenant_id, campus_id) references campus(tenant_id, id),
  foreign key (tenant_id, person_id) references staff_profile(tenant_id, person_id),
  foreign key (tenant_id, marked_by) references person(tenant_id, id)
);
create index staff_attendance_by_day on staff_attendance (tenant_id, campus_id, on_date);

create function staff_attendance_guard() returns trigger language plpgsql as $$
declare sp staff_profile%rowtype; on_leave boolean;
begin
  if tg_op = 'DELETE' then
    raise exception 'staff attendance is kept' using errcode = 'check_violation';
  end if;
  if tg_op = 'UPDATE' and (new.person_id <> old.person_id or new.on_date <> old.on_date or new.campus_id <> old.campus_id) then
    raise exception 'a mark cannot move to another person or day' using errcode = 'check_violation';
  end if;
  new.marked_at := now();
  select * into sp from staff_profile where tenant_id = new.tenant_id and person_id = new.person_id;
  if sp.campus_id <> new.campus_id then
    raise exception 'this person works at another campus' using errcode = 'check_violation';
  end if;
  if new.on_date > (now() at time zone 'Asia/Kolkata')::date then
    raise exception 'attendance cannot be marked for a future day' using errcode = 'check_violation';
  end if;
  if new.on_date < sp.joined_on or (sp.left_on is not null and new.on_date > sp.left_on) then
    raise exception 'that day is outside this person''s employment' using errcode = 'check_violation';
  end if;
  select exists (select 1 from leave_request l where l.tenant_id = new.tenant_id and l.person_id = new.person_id and l.status = 'APPROVED'
                  and new.on_date between l.from_date and l.to_date and l.half_day is null) into on_leave;
  if new.status = 'ON_LEAVE' and not exists (select 1 from leave_request l where l.tenant_id = new.tenant_id and l.person_id = new.person_id
                  and l.status = 'APPROVED' and new.on_date between l.from_date and l.to_date) then
    raise exception 'there is no approved leave for that day' using errcode = 'check_violation';
  end if;
  if on_leave and new.status <> 'ON_LEAVE' then
    raise exception 'that day is approved leave' using errcode = 'check_violation';
  end if;
  return new;
end $$;
create trigger staff_attendance_guard before insert or update or delete on staff_attendance
  for each row execute function staff_attendance_guard();

alter table staff_attendance enable row level security;
alter table staff_attendance force row level security;
create policy tenant_isolation on staff_attendance using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert on staff_attendance to schoomano_app;
grant update (status, note, marked_by, marked_at) on staff_attendance to schoomano_app;
