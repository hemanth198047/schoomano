-- B195 / M26: a step can ask for one of several roles (ANY_OF) or for all of them (ALL_OF, in parallel). A step still has
-- one position and a request still moves one step at a time; what changes is when a step counts as done. Each decision records
-- the role it was made as, the same role cannot approve twice, and nobody can decide twice at one step, so one person holding
-- two roles still counts once. Steps made before this are unchanged: one role, one decision.

alter table workflow_step add column mode text not null default 'SINGLE' check (mode in ('SINGLE','ANY_OF','ALL_OF'));

create table workflow_step_role (
  id         uuid primary key default gen_random_uuid(),
  tenant_id  uuid not null references tenant(id),
  step_id    uuid not null,
  role_key   text not null check (role_key ~ '^[a-z][a-z0-9_]{2,40}$'),
  unique (tenant_id, step_id, role_key),
  foreign key (tenant_id, step_id) references workflow_step(tenant_id, id)
);
alter table workflow_step_role enable row level security;
alter table workflow_step_role force row level security;
create policy tenant_isolation on workflow_step_role using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert on workflow_step_role to schoomano_app;

create function workflow_step_role_guard() returns trigger language plpgsql as $$
declare s record; d record;
begin
  if tg_op <> 'INSERT' then raise exception 'roles of a step are not edited' using errcode = 'check_violation'; end if;
  select * into s from workflow_step where tenant_id = new.tenant_id and id = new.step_id;
  select * into d from workflow_definition where tenant_id = s.tenant_id and id = s.definition_id;
  if d.status <> 'DRAFT' then raise exception 'only a draft chain takes steps' using errcode = 'check_violation'; end if;
  if s.mode = 'SINGLE' then raise exception 'a single-role step takes no more roles' using errcode = 'check_violation'; end if;
  if s.role_key = new.role_key then raise exception 'that role is already on the step' using errcode = 'check_violation'; end if;
  if (select count(*) from workflow_step_role r where r.tenant_id = new.tenant_id and r.step_id = new.step_id) >= 3 then
    raise exception 'a step can have at most 4 roles' using errcode = 'check_violation'; end if;
  return new;
end $$;
create trigger workflow_step_role_check before insert or update or delete on workflow_step_role for each row execute function workflow_step_role_guard();

alter table workflow_decision add column role_key text;
alter table workflow_decision add constraint workflow_decision_has_role check (role_key is not null) not valid;
alter table workflow_decision drop constraint workflow_decision_tenant_id_request_id_position_key;
alter table workflow_decision add constraint workflow_decision_one_per_role unique (tenant_id, request_id, position, role_key);
alter table workflow_decision add constraint workflow_decision_one_per_person unique (tenant_id, request_id, position, decider_id);

-- Every role that can act at a step.
create function workflow_step_roles(p_tenant uuid, p_definition uuid, p_position int) returns setof text
  language sql stable as $$
  select s.role_key from workflow_step s where s.tenant_id = p_tenant and s.definition_id = p_definition and s.position = p_position
  union all
  select r.role_key from workflow_step_role r join workflow_step s on s.tenant_id = r.tenant_id and s.id = r.step_id
   where s.tenant_id = p_tenant and s.definition_id = p_definition and s.position = p_position
$$;

-- The roles that can still act at a pending request's current step (an ALL_OF step drops a role once it has approved).
create function workflow_open_roles(p_tenant uuid, p_request uuid) returns setof text
  language sql stable as $$
  select ro from workflow_request r, workflow_step_roles(r.tenant_id, r.definition_id, r.current_step) ro
   where r.tenant_id = p_tenant and r.id = p_request and r.status = 'PENDING'
     and not exists (select 1 from workflow_decision x where x.tenant_id = r.tenant_id and x.request_id = r.id and x.position = r.current_step and x.role_key = ro)
$$;

-- Has this step been approved enough to let the request move on?
create function workflow_step_done(p_tenant uuid, p_request uuid, p_position int) returns boolean
  language sql stable as $$
  select case when s.mode = 'ALL_OF'
           then (select count(distinct x.role_key) from workflow_decision x
                  where x.tenant_id = r.tenant_id and x.request_id = r.id and x.position = p_position and x.decision = 'APPROVED')
                >= (select count(*) from workflow_step_roles(r.tenant_id, r.definition_id, p_position))
           else exists (select 1 from workflow_decision x
                  where x.tenant_id = r.tenant_id and x.request_id = r.id and x.position = p_position and x.decision = 'APPROVED') end
    from workflow_request r join workflow_step s on s.tenant_id = r.tenant_id and s.definition_id = r.definition_id and s.position = p_position
   where r.tenant_id = p_tenant and r.id = p_request
$$;
grant execute on function workflow_step_roles(uuid, uuid, int), workflow_open_roles(uuid, uuid), workflow_step_done(uuid, uuid, int) to schoomano_app;

create or replace function public.workflow_guard()
 RETURNS trigger
 LANGUAGE plpgsql
AS $function$
declare d record; steps int; approved int; r record; want text;
begin
  if tg_table_name = 'workflow_definition' then
    if tg_op = 'DELETE' then raise exception 'chains are kept' using errcode = 'check_violation'; end if;
    if tg_op = 'UPDATE' then
      if (new.campus_id, new.chain_key, new.version, new.name, new.created_by) is distinct from (old.campus_id, old.chain_key, old.version, old.name, old.created_by) then
        raise exception 'a chain cannot be edited, draft a new version' using errcode = 'check_violation'; end if;
      if (old.status, new.status) not in (('DRAFT','DRAFT'),('DRAFT','PUBLISHED'),('PUBLISHED','PUBLISHED'),('PUBLISHED','RETIRED'),('RETIRED','RETIRED')) then
        raise exception 'a chain moves from draft to published to retired' using errcode = 'check_violation'; end if;
      if new.status = 'PUBLISHED' and old.status = 'DRAFT' and (select count(*) from workflow_step s where s.tenant_id = new.tenant_id and s.definition_id = new.id) = 0 then
        raise exception 'a chain needs at least one step' using errcode = 'check_violation'; end if;
      if new.status = 'PUBLISHED' and old.status = 'DRAFT' and exists (
           select 1 from workflow_step s where s.tenant_id = new.tenant_id and s.definition_id = new.id and s.mode <> 'SINGLE'
              and not exists (select 1 from workflow_step_role sr where sr.tenant_id = s.tenant_id and sr.step_id = s.id)) then
        raise exception 'a step for several roles needs at least one more role' using errcode = 'check_violation'; end if;
    end if;
    return new;
  end if;
  if tg_table_name = 'workflow_step' then
    if tg_op <> 'INSERT' then raise exception 'steps are not edited' using errcode = 'check_violation'; end if;
    select status into want from workflow_definition where tenant_id = new.tenant_id and id = new.definition_id;
    if want <> 'DRAFT' then raise exception 'only a draft chain takes steps' using errcode = 'check_violation'; end if;
    if new.position > 1 and not exists (select 1 from workflow_step s where s.tenant_id = new.tenant_id and s.definition_id = new.definition_id and s.position = new.position - 1) then
      raise exception 'steps are added in order' using errcode = 'check_violation'; end if;
    return new;
  end if;
  if tg_table_name = 'workflow_request' then
    if tg_op = 'DELETE' then raise exception 'requests are kept' using errcode = 'check_violation'; end if;
    select * into d from workflow_definition where tenant_id = new.tenant_id and id = new.definition_id;
    select count(*) into steps from workflow_step s where s.tenant_id = new.tenant_id and s.definition_id = new.definition_id;
    if tg_op = 'INSERT' then
      if d.status <> 'PUBLISHED' then raise exception 'requests use a published chain' using errcode = 'check_violation'; end if;
      if d.campus_id <> new.campus_id then raise exception 'the chain belongs to another campus' using errcode = 'check_violation'; end if;
      if new.status <> 'PENDING' or new.current_step <> 1 then raise exception 'a request starts pending at step 1' using errcode = 'check_violation'; end if;
      return new;
    end if;
    if (new.campus_id, new.definition_id, new.requester_id, new.subject, new.details, new.submitted_at) is distinct from
       (old.campus_id, old.definition_id, old.requester_id, old.subject, old.details, old.submitted_at) then
      raise exception 'a request cannot be edited' using errcode = 'check_violation'; end if;
    if old.status <> 'PENDING' then raise exception 'a closed request stays closed' using errcode = 'check_violation'; end if;
    if new.status = 'PENDING' then
      if new.current_step <> old.current_step + 1 or new.current_step > steps then raise exception 'a request moves one step at a time' using errcode = 'check_violation'; end if;
      if not workflow_step_done(new.tenant_id, new.id, old.current_step) then
        raise exception 'the step was not approved' using errcode = 'check_violation'; end if;
    elsif new.status = 'APPROVED' then
      if exists (select 1 from workflow_step s where s.tenant_id = new.tenant_id and s.definition_id = new.definition_id
                   and not workflow_step_done(new.tenant_id, new.id, s.position)) then
        raise exception 'every step must approve first' using errcode = 'check_violation'; end if;
    elsif new.status = 'REJECTED' then
      if not exists (select 1 from workflow_decision x where x.tenant_id = new.tenant_id and x.request_id = new.id and x.decision = 'REJECTED') then
        raise exception 'no step rejected it' using errcode = 'check_violation'; end if;
    end if;
    return new;
  end if;
  -- workflow_decision
  if tg_op <> 'INSERT' then raise exception 'decisions are permanent' using errcode = 'check_violation'; end if;
  select * into r from workflow_request where tenant_id = new.tenant_id and id = new.request_id;
  if r.status <> 'PENDING' then raise exception 'the request is closed' using errcode = 'check_violation'; end if;
  if new.position <> r.current_step then raise exception 'it is not that step''s turn' using errcode = 'check_violation'; end if;
  if new.decider_id = r.requester_id then raise exception 'nobody decides their own request' using errcode = 'check_violation'; end if;
  -- Whether the decider holds one of the step's roles, and which one they act as, is settled by workflow_decider_scope.
  return new;
end $function$;

create or replace function workflow_decider_scope() returns trigger language plpgsql as $$
declare r workflow_request; want text; stands uuid;
begin
  select * into r from workflow_request where tenant_id = new.tenant_id and id = new.request_id;
  for want in select ro from workflow_open_roles(new.tenant_id, new.request_id) ro order by ro loop
    if workflow_holds_role(new.tenant_id, new.decider_id, want, r.campus_id) then
      new.role_key := want; new.delegated_by := null;
      return new;
    end if;
  end loop;
  for want in select ro from workflow_open_roles(new.tenant_id, new.request_id) ro order by ro loop
    stands := workflow_delegator(new.tenant_id, new.decider_id, want, r.campus_id, r.requester_id);
    if stands is not null then
      new.role_key := want; new.delegated_by := stands;
      return new;
    end if;
  end loop;
  raise exception 'the decider does not hold the role for this step at this campus' using errcode = 'check_violation';
end $$;
