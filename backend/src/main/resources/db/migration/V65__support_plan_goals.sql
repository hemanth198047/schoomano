-- B90 support plan goals (M10): what a support case is trying to achieve for the child, and how each goal ended.
--  * A goal is written once and never edited. It ends once, as met or dropped (dropping needs a reason).
--  * Up to 10 goals can be open on one case. A closed case takes no new goals and its goals stay as they were.

create table support_plan_goal (
  id           uuid primary key default gen_random_uuid(),
  tenant_id    uuid not null references tenant(id),
  case_id      uuid not null,
  goal         text not null check (char_length(btrim(goal)) between 5 and 300),
  target_on    date,
  status       text not null default 'OPEN' check (status in ('OPEN','MET','DROPPED')),
  outcome_note text check (outcome_note is null or char_length(outcome_note) <= 500),
  created_by   uuid not null,
  created_at   timestamptz not null default clock_timestamp(),
  concluded_by uuid,
  concluded_at timestamptz,
  check ((status = 'OPEN') = (concluded_at is null and concluded_by is null)),
  check (status <> 'DROPPED' or char_length(coalesce(btrim(outcome_note), '')) >= 5),
  foreign key (tenant_id, case_id) references student_support_case(tenant_id, id),
  foreign key (tenant_id, created_by) references person(tenant_id, id),
  foreign key (tenant_id, concluded_by) references person(tenant_id, id)
);
create index support_goal_by_case on support_plan_goal (tenant_id, case_id, created_at);

create function support_plan_goal_guard() returns trigger language plpgsql as $$
declare c record;
begin
  if tg_op = 'DELETE' then
    raise exception 'goals are permanent' using errcode = 'check_violation';
  end if;
  select status, opened_on into c from student_support_case where tenant_id = new.tenant_id and id = new.case_id;
  if c.status = 'CLOSED' then
    raise exception 'a closed case keeps its goals as they were' using errcode = 'check_violation';
  end if;
  if tg_op = 'INSERT' then
    if new.status <> 'OPEN' then
      raise exception 'a goal starts open' using errcode = 'check_violation';
    end if;
    if new.target_on is not null and (new.target_on < current_date or new.target_on > current_date + 730) then
      raise exception 'the target date must be within the next two years' using errcode = 'check_violation';
    end if;
    if (select count(*) from support_plan_goal g where g.case_id = new.case_id and g.status = 'OPEN') >= 10 then
      raise exception 'a case has at most 10 open goals' using errcode = 'check_violation';
    end if;
  else
    if (new.case_id, new.goal, new.target_on, new.created_by, new.created_at)
       is distinct from (old.case_id, old.goal, old.target_on, old.created_by, old.created_at) then
      raise exception 'a goal cannot be edited' using errcode = 'check_violation';
    end if;
    if old.status <> 'OPEN' then
      raise exception 'a goal ends only once' using errcode = 'check_violation';
    end if;
  end if;
  return new;
end $$;
create trigger support_plan_goal_check before insert or update or delete on support_plan_goal
  for each row execute function support_plan_goal_guard();

alter table support_plan_goal enable row level security;
alter table support_plan_goal force row level security;
create policy tenant_isolation on support_plan_goal using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert on support_plan_goal to schoomano_app;
grant update (status, outcome_note, concluded_by, concluded_at) on support_plan_goal to schoomano_app;
