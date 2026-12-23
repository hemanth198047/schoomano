-- B178 / M26: delegation. A person who holds an approval role can hand it to a named colleague for up to 60 days, for one
-- campus. The colleague then decides in their place; the decision records who they stood in for. A delegation is never chained
-- (a delegate cannot delegate again), never covers the delegator's own requests, and can be ended early but not edited.

create table workflow_delegation (
  id           uuid primary key default gen_random_uuid(),
  tenant_id    uuid not null references tenant(id),
  campus_id    uuid not null,
  delegator_id uuid not null,
  delegate_id  uuid not null,
  role_key     text not null check (role_key ~ '^[a-z][a-z0-9_]{2,40}$'),
  starts_at    timestamptz not null default clock_timestamp(),
  ends_at      timestamptz not null,
  reason       text check (reason is null or char_length(reason) <= 300),
  revoked_at   timestamptz,
  created_at   timestamptz not null default clock_timestamp(),
  unique (tenant_id, id),
  foreign key (tenant_id, campus_id) references campus(tenant_id, id),
  foreign key (tenant_id, delegator_id) references person(tenant_id, id),
  foreign key (tenant_id, delegate_id) references person(tenant_id, id),
  check (delegator_id <> delegate_id),
  check (ends_at > starts_at and ends_at <= starts_at + interval '60 days')
);
create index workflow_delegation_delegate_idx on workflow_delegation (tenant_id, delegate_id, ends_at);
alter table workflow_delegation enable row level security;
alter table workflow_delegation force row level security;
create policy tenant_isolation on workflow_delegation using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert, update (revoked_at) on workflow_delegation to schoomano_app;

alter table workflow_decision add column delegated_by uuid;
alter table workflow_decision add foreign key (tenant_id, delegated_by) references person(tenant_id, id);

-- Does this person hold the role directly for the campus (the whole group, the campus's legal entity, or the campus)?
create function workflow_holds_role(p_tenant uuid, p_person uuid, p_role text, p_campus uuid) returns boolean
  language sql stable as $$
  select exists (
    select 1 from role_grant g
     where g.tenant_id = p_tenant and g.person_id = p_person and g.role_key = p_role
       and g.valid_from <= now() and (g.valid_to is null or g.valid_to > now())
       and (g.scope_level = 'GROUP'
            or (g.scope_level = 'CAMPUS' and g.scope_id = p_campus)
            or (g.scope_level = 'LEGAL_ENTITY' and g.scope_id = (select legal_entity_id from campus where tenant_id = p_tenant and id = p_campus))))
$$;

-- Who is this person standing in for, for this role at this campus right now? Null when nobody. The delegator must hold the
-- role directly and must not be the person who made the request.
create function workflow_delegator(p_tenant uuid, p_person uuid, p_role text, p_campus uuid, p_requester uuid) returns uuid
  language sql stable as $$
  select d.delegator_id from workflow_delegation d
   where d.tenant_id = p_tenant and d.delegate_id = p_person and d.role_key = p_role and d.campus_id = p_campus
     and d.revoked_at is null and d.starts_at <= clock_timestamp() and d.ends_at > clock_timestamp()
     and d.delegator_id <> p_requester
     and workflow_holds_role(p_tenant, d.delegator_id, p_role, p_campus)
   order by d.created_at limit 1
$$;

create function workflow_delegation_guard() returns trigger language plpgsql as $$
begin
  if tg_op = 'DELETE' then raise exception 'delegations are kept' using errcode = 'check_violation'; end if;
  if tg_op = 'INSERT' then
    if not workflow_holds_role(new.tenant_id, new.delegator_id, new.role_key, new.campus_id) then
      raise exception 'only someone who holds the role can delegate it' using errcode = 'check_violation'; end if;
    if new.revoked_at is not null then raise exception 'a delegation starts active' using errcode = 'check_violation'; end if;
    return new;
  end if;
  if (new.campus_id, new.delegator_id, new.delegate_id, new.role_key, new.starts_at, new.ends_at, new.reason)
     is distinct from (old.campus_id, old.delegator_id, old.delegate_id, old.role_key, old.starts_at, old.ends_at, old.reason) then
    raise exception 'a delegation is ended, not edited' using errcode = 'check_violation'; end if;
  if old.revoked_at is not null then raise exception 'the delegation has already ended' using errcode = 'check_violation'; end if;
  return new;
end $$;
create trigger workflow_delegation_check before insert or update or delete on workflow_delegation for each row execute function workflow_delegation_guard();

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
      if not exists (select 1 from workflow_decision x where x.tenant_id = new.tenant_id and x.request_id = new.id and x.position = old.current_step and x.decision = 'APPROVED') then
        raise exception 'the step was not approved' using errcode = 'check_violation'; end if;
    elsif new.status = 'APPROVED' then
      select count(*) into approved from workflow_decision x where x.tenant_id = new.tenant_id and x.request_id = new.id and x.decision = 'APPROVED';
      if approved <> steps then raise exception 'every step must approve first' using errcode = 'check_violation'; end if;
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
  select s.role_key into want from workflow_step s where s.tenant_id = new.tenant_id and s.definition_id = r.definition_id and s.position = new.position;
  if not (exists (select 1 from role_grant g where g.tenant_id = new.tenant_id and g.person_id = new.decider_id and g.role_key = want
                    and (g.valid_to is null or g.valid_to > now()))
          or workflow_delegator(new.tenant_id, new.decider_id, want, r.campus_id, r.requester_id) is not null) then
    raise exception 'the decider does not hold the role for this step' using errcode = 'check_violation'; end if;
  return new;
end $function$;

create or replace function workflow_decider_scope() returns trigger language plpgsql as $$
declare r workflow_request; want text; stands uuid;
begin
  select * into r from workflow_request where tenant_id = new.tenant_id and id = new.request_id;
  select s.role_key into want from workflow_step s where s.tenant_id = new.tenant_id and s.definition_id = r.definition_id and s.position = new.position;
  if workflow_holds_role(new.tenant_id, new.decider_id, want, r.campus_id) then
    new.delegated_by := null;
    return new;
  end if;
  stands := workflow_delegator(new.tenant_id, new.decider_id, want, r.campus_id, r.requester_id);
  if stands is null then
    raise exception 'the decider does not hold the role for this step at this campus' using errcode = 'check_violation';
  end if;
  new.delegated_by := stands;
  return new;
end $$;
