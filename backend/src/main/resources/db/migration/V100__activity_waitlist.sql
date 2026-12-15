-- B134 / M18 activity waiting lists. When an activity is full the office puts an enrolled child in a queue; when a seat opens the
-- first in line is promoted into the activity. An entry is closed once (promoted or removed) and never edited or deleted.
create table activity_waitlist (
  id                uuid primary key default gen_random_uuid(),
  tenant_id         uuid not null references tenant(id),
  activity_id       uuid not null,
  student_person_id uuid not null,
  status            text not null default 'WAITING' check (status in ('WAITING','PROMOTED','REMOVED')),
  added_by          uuid not null,
  added_at          timestamptz not null default now(),
  closed_by         uuid,
  closed_at         timestamptz,
  foreign key (tenant_id, activity_id) references activity(tenant_id, id),
  foreign key (tenant_id, student_person_id) references person(tenant_id, id),
  foreign key (tenant_id, added_by) references person(tenant_id, id),
  foreign key (tenant_id, closed_by) references person(tenant_id, id),
  check ((status = 'WAITING') = (closed_by is null and closed_at is null))
);
create unique index activity_waitlist_one_waiting on activity_waitlist (tenant_id, activity_id, student_person_id) where status = 'WAITING';
alter table activity_waitlist enable row level security;
alter table activity_waitlist force row level security;
create policy tenant_isolation on activity_waitlist using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert, update (status, closed_by, closed_at) on activity_waitlist to schoomano_app;

create function activity_waitlist_guard() returns trigger language plpgsql as $$
declare cap int; act_status text; act_year uuid; taken int;
begin
  if tg_op = 'DELETE' then raise exception 'waiting list entries are kept' using errcode = 'check_violation'; end if;
  if tg_op = 'INSERT' then
    select a.capacity, a.status, a.academic_year_id into cap, act_status, act_year from activity a where a.tenant_id = new.tenant_id and a.id = new.activity_id;
    if new.status <> 'WAITING' then raise exception 'an entry starts waiting' using errcode = 'check_violation'; end if;
    if act_status is distinct from 'OPEN' then raise exception 'the activity is closed' using errcode = 'check_violation'; end if;
    if not exists (select 1 from student_enrollment e where e.student_person_id = new.student_person_id and e.academic_year_id = act_year) then
      raise exception 'the student is not enrolled in that year' using errcode = 'check_violation'; end if;
    if exists (select 1 from activity_member m where m.tenant_id = new.tenant_id and m.activity_id = new.activity_id and m.student_person_id = new.student_person_id and m.status = 'ACTIVE') then
      raise exception 'already a member' using errcode = 'check_violation'; end if;
    select count(*) into taken from activity_member m where m.tenant_id = new.tenant_id and m.activity_id = new.activity_id and m.status = 'ACTIVE';
    if cap is null or taken < cap then raise exception 'the activity has seats left' using errcode = 'check_violation'; end if;
    return new;
  end if;
  if old.status <> 'WAITING' or new.status = 'WAITING'
     or (new.tenant_id, new.activity_id, new.student_person_id, new.added_by, new.added_at) is distinct from (old.tenant_id, old.activity_id, old.student_person_id, old.added_by, old.added_at) then
    raise exception 'an entry can only be closed, once' using errcode = 'check_violation'; end if;
  return new;
end $$;
create trigger activity_waitlist_guard before insert or update or delete on activity_waitlist for each row execute function activity_waitlist_guard();
