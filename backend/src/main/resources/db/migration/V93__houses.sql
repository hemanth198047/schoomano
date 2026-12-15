-- B127 / M18 houses and house points. A campus has houses; each child belongs to one house; staff award or take away points
-- with a reason. Points are never edited or removed (a mistake is corrected by a second entry); the table of the year is the sum.
create table house (
  id         uuid primary key default gen_random_uuid(),
  tenant_id  uuid not null references tenant(id),
  campus_id  uuid not null,
  name       text not null check (char_length(btrim(name)) between 2 and 40),
  colour     text check (colour is null or colour ~ '^#[0-9A-Fa-f]{6}$'),
  status     text not null default 'ACTIVE' check (status in ('ACTIVE','RETIRED')),
  created_at timestamptz not null default now(),
  unique (tenant_id, id),
  foreign key (tenant_id, campus_id) references campus(tenant_id, id)
);
create unique index house_name_per_campus on house (tenant_id, campus_id, lower(name));
create table house_member (
  tenant_id         uuid not null references tenant(id),
  student_person_id uuid not null,
  house_id          uuid not null,
  assigned_by       uuid not null,
  assigned_at       timestamptz not null default now(),
  primary key (tenant_id, student_person_id),
  foreign key (tenant_id, house_id) references house(tenant_id, id),
  foreign key (tenant_id, student_person_id) references person(tenant_id, id),
  foreign key (tenant_id, assigned_by) references person(tenant_id, id)
);
create index house_member_by_house on house_member (tenant_id, house_id);
create table house_point (
  id                uuid primary key default gen_random_uuid(),
  tenant_id         uuid not null references tenant(id),
  house_id          uuid not null,
  academic_year_id  uuid not null,
  student_person_id uuid,
  points            int not null check (points between -100 and 100 and points <> 0),
  reason            text not null check (char_length(btrim(reason)) between 3 and 200),
  awarded_by        uuid not null,
  awarded_at        timestamptz not null default now(),
  foreign key (tenant_id, house_id) references house(tenant_id, id),
  foreign key (tenant_id, academic_year_id) references academic_year(tenant_id, id),
  foreign key (tenant_id, student_person_id) references person(tenant_id, id),
  foreign key (tenant_id, awarded_by) references person(tenant_id, id)
);
create index house_point_by_year on house_point (tenant_id, academic_year_id, house_id);
alter table house enable row level security;        alter table house force row level security;
alter table house_member enable row level security; alter table house_member force row level security;
alter table house_point enable row level security;  alter table house_point force row level security;
create policy tenant_isolation on house using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
create policy tenant_isolation on house_member using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
create policy tenant_isolation on house_point using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert, update (name, colour, status) on house to schoomano_app;
grant select, insert, update (house_id, assigned_by, assigned_at) on house_member to schoomano_app;
grant select, insert on house_point to schoomano_app;

create function house_guard() returns trigger language plpgsql as $$
declare h house%rowtype; hc uuid; member_house uuid; yc uuid;
begin
  if tg_table_name = 'house' then
    if tg_op = 'DELETE' then raise exception 'houses are kept' using errcode = 'check_violation'; end if;
    if tg_op = 'UPDATE' and old.status = 'RETIRED' and new.status <> 'RETIRED' then raise exception 'a retired house stays retired' using errcode = 'check_violation'; end if;
    return new;
  end if;
  if tg_table_name = 'house_member' then
    if tg_op = 'DELETE' then raise exception 'house membership is kept' using errcode = 'check_violation'; end if;
    select * into h from house where tenant_id = new.tenant_id and id = new.house_id;
    if h.status <> 'ACTIVE' then raise exception 'the house is retired' using errcode = 'check_violation'; end if;
    if not exists (select 1 from student_enrollment e where e.tenant_id = new.tenant_id and e.student_person_id = new.student_person_id
                     and e.campus_id = h.campus_id and e.status = 'ENROLLED') then
      raise exception 'the child is not enrolled at the house campus' using errcode = 'check_violation'; end if;
    return new;
  end if;
  -- house_point
  if tg_op <> 'INSERT' then raise exception 'points are kept as awarded' using errcode = 'check_violation'; end if;
  select * into h from house where tenant_id = new.tenant_id and id = new.house_id;
  if h.status <> 'ACTIVE' then raise exception 'the house is retired' using errcode = 'check_violation'; end if;
  select campus_id into yc from academic_year where tenant_id = new.tenant_id and id = new.academic_year_id;
  if yc is distinct from h.campus_id then raise exception 'the year belongs to another campus' using errcode = 'check_violation'; end if;
  if new.student_person_id is not null then
    select house_id into member_house from house_member where tenant_id = new.tenant_id and student_person_id = new.student_person_id;
    if member_house is distinct from new.house_id then raise exception 'the child is not in this house' using errcode = 'check_violation'; end if;
  end if;
  return new;
end $$;
create trigger house_guard before insert or update or delete on house for each row execute function house_guard();
create trigger house_member_guard before insert or update or delete on house_member for each row execute function house_guard();
create trigger house_point_guard before insert or update or delete on house_point for each row execute function house_guard();
