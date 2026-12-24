-- B209 / M22: a campus menu with allergens, each child's dietary needs, and serving records. A child is never recorded as
-- served a meal that contains an allergen they avoid; the database refuses it.
create table meal_menu (
  id         uuid primary key default gen_random_uuid(),
  tenant_id  uuid not null references tenant(id),
  campus_id  uuid not null,
  menu_date  date not null,
  meal       text not null check (meal in ('BREAKFAST','LUNCH','SNACK','DINNER')),
  dishes     text not null check (char_length(btrim(dishes)) between 2 and 500),
  allergens  text[] not null default '{}'
             check (allergens <@ array['GLUTEN','DAIRY','EGG','PEANUT','TREE_NUT','SOY','FISH','SHELLFISH','SESAME','MUSTARD']),
  created_by uuid not null,
  updated_at timestamptz not null default now(),
  unique (tenant_id, id),
  unique (tenant_id, campus_id, menu_date, meal),
  foreign key (tenant_id, campus_id) references campus(tenant_id, id),
  foreign key (tenant_id, created_by) references person(tenant_id, id)
);

create table student_meal_need (
  tenant_id         uuid not null references tenant(id),
  student_person_id uuid not null,
  avoid             text[] not null default '{}'
                    check (avoid <@ array['GLUTEN','DAIRY','EGG','PEANUT','TREE_NUT','SOY','FISH','SHELLFISH','SESAME','MUSTARD']),
  diet              text not null default 'NONE' check (diet in ('NONE','VEG','VEGAN','JAIN')),
  note              text check (note is null or char_length(note) <= 300),
  updated_by        uuid not null,
  updated_at        timestamptz not null default now(),
  primary key (tenant_id, student_person_id),
  foreign key (tenant_id, student_person_id) references person(tenant_id, id),
  foreign key (tenant_id, updated_by) references person(tenant_id, id)
);

create table meal_serving (
  id                uuid primary key default gen_random_uuid(),
  tenant_id         uuid not null references tenant(id),
  menu_id           uuid not null,
  student_person_id uuid not null,
  served_by         uuid not null,
  served_at         timestamptz not null default now(),
  unique (tenant_id, menu_id, student_person_id),
  foreign key (tenant_id, menu_id) references meal_menu(tenant_id, id),
  foreign key (tenant_id, student_person_id) references person(tenant_id, id),
  foreign key (tenant_id, served_by) references person(tenant_id, id)
);

create function meal_serving_guard() returns trigger language plpgsql as $$
declare m meal_menu%rowtype; need text[];
begin
  if tg_op <> 'INSERT' then raise exception 'servings are kept' using errcode = 'check_violation'; end if;
  select * into m from meal_menu where tenant_id = new.tenant_id and id = new.menu_id;
  if not exists (select 1 from student_enrollment e where e.tenant_id = new.tenant_id and e.student_person_id = new.student_person_id
                   and e.campus_id = m.campus_id and e.status = 'ENROLLED') then
    raise exception 'the child is not enrolled at this campus' using errcode = 'check_violation';
  end if;
  select avoid into need from student_meal_need where tenant_id = new.tenant_id and student_person_id = new.student_person_id;
  if need is not null and need && m.allergens then
    raise exception 'allergen clash' using errcode = 'check_violation';
  end if;
  return new;
end $$;
create trigger meal_serving_check before insert or update or delete on meal_serving for each row execute function meal_serving_guard();

create function meal_menu_guard() returns trigger language plpgsql as $$
begin
  if tg_op = 'DELETE' then raise exception 'menus are kept' using errcode = 'check_violation'; end if;
  if (new.tenant_id, new.campus_id, new.menu_date, new.meal) is distinct from (old.tenant_id, old.campus_id, old.menu_date, old.meal) then
    raise exception 'a menu keeps its day and meal' using errcode = 'check_violation';
  end if;
  if exists (select 1 from meal_serving s where s.tenant_id = new.tenant_id and s.menu_id = new.id) and not (new.allergens @> old.allergens) then
    raise exception 'allergens cannot be removed after meals are served' using errcode = 'check_violation';
  end if;
  return new;
end $$;
create trigger meal_menu_check before update or delete on meal_menu for each row execute function meal_menu_guard();

alter table meal_menu enable row level security;
alter table meal_menu force row level security;
create policy tenant_isolation on meal_menu using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
alter table student_meal_need enable row level security;
alter table student_meal_need force row level security;
create policy tenant_isolation on student_meal_need using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
alter table meal_serving enable row level security;
alter table meal_serving force row level security;
create policy tenant_isolation on meal_serving using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert, update (dishes, allergens, updated_at) on meal_menu to schoomano_app;
grant select, insert, update (avoid, diet, note, updated_by, updated_at) on student_meal_need to schoomano_app;
grant select, insert on meal_serving to schoomano_app;
