-- B91 lesson plans (M07): a teacher's plan for teaching one syllabus unit.
--  * A plan belongs to a unit and to the teacher who wrote it; neither ever changes.
--  * The author can revise the wording and the number of periods, and can delete it.
--  * A unit can have many plans (different teachers, different classes), at most 20.

create table lesson_plan (
  id         uuid primary key default gen_random_uuid(),
  tenant_id  uuid not null references tenant(id),
  unit_id    uuid not null,
  title      text not null check (char_length(btrim(title)) between 2 and 120),
  objectives text not null check (char_length(btrim(objectives)) between 5 and 1000),
  activities text check (activities is null or char_length(activities) <= 3000),
  resources  text check (resources is null or char_length(resources) <= 1000),
  periods    integer not null default 1 check (periods between 1 and 20),
  author_id  uuid not null,
  created_at timestamptz not null default clock_timestamp(),
  updated_at timestamptz not null default clock_timestamp(),
  foreign key (tenant_id, unit_id) references curriculum_unit(tenant_id, id),
  foreign key (tenant_id, author_id) references person(tenant_id, id)
);
create index lesson_plan_by_unit on lesson_plan (tenant_id, unit_id, created_at);

create function lesson_plan_guard() returns trigger language plpgsql as $$
begin
  if tg_op = 'INSERT' then
    if (select count(*) from lesson_plan p where p.unit_id = new.unit_id) >= 20 then
      raise exception 'a unit has at most 20 lesson plans' using errcode = 'check_violation';
    end if;
  elsif tg_op = 'UPDATE' then
    if (new.unit_id, new.author_id, new.created_at) is distinct from (old.unit_id, old.author_id, old.created_at) then
      raise exception 'the unit and author of a plan cannot change' using errcode = 'check_violation';
    end if;
    new.updated_at := clock_timestamp();
  end if;
  return coalesce(new, old);
end $$;
create trigger lesson_plan_check before insert or update on lesson_plan
  for each row execute function lesson_plan_guard();

alter table lesson_plan enable row level security;
alter table lesson_plan force row level security;
create policy tenant_isolation on lesson_plan using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert, delete on lesson_plan to schoomano_app;
grant update (title, objectives, activities, resources, periods, updated_at) on lesson_plan to schoomano_app;
