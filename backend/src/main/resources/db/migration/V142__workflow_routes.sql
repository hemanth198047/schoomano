-- B186 / M26: routing by amount. A campus can say "a request on chain A for Rs 50,000 or more goes to chain B instead"
-- (for example a purchase chain with an extra principal step). The rule is applied once, when the request is submitted;
-- from then on the request follows the chain it was routed to, exactly like any other. Rules are never edited, only retired.
-- Routes are one hop: the chain a request is routed to is not routed again.

create table workflow_route (
  id               uuid primary key default gen_random_uuid(),
  tenant_id        uuid not null references tenant(id),
  campus_id        uuid not null,
  from_chain_key   text not null check (from_chain_key ~ '^[a-z][a-z0-9-]{2,40}$'),
  to_chain_key     text not null check (to_chain_key ~ '^[a-z][a-z0-9-]{2,40}$'),
  min_amount_paise bigint not null check (min_amount_paise > 0),
  created_by       uuid not null,
  created_at       timestamptz not null default clock_timestamp(),
  retired_at       timestamptz,
  unique (tenant_id, id),
  foreign key (tenant_id, campus_id) references campus(tenant_id, id),
  foreign key (tenant_id, created_by) references person(tenant_id, id),
  check (from_chain_key <> to_chain_key)
);
create unique index workflow_route_one_threshold on workflow_route (tenant_id, campus_id, from_chain_key, min_amount_paise) where retired_at is null;

create function workflow_route_guard() returns trigger language plpgsql as $$
begin
  if tg_op = 'DELETE' then raise exception 'routes are kept' using errcode = 'check_violation'; end if;
  if tg_op = 'UPDATE' then
    if (new.campus_id, new.from_chain_key, new.to_chain_key, new.min_amount_paise, new.created_by)
       is distinct from (old.campus_id, old.from_chain_key, old.to_chain_key, old.min_amount_paise, old.created_by) then
      raise exception 'a route cannot be edited, retire it and add another' using errcode = 'check_violation'; end if;
    if old.retired_at is not null and new.retired_at is distinct from old.retired_at then
      raise exception 'this route is already retired' using errcode = 'check_violation'; end if;
    return new;
  end if;
  if new.retired_at is not null then raise exception 'a route starts active' using errcode = 'check_violation'; end if;
  if not exists (select 1 from workflow_definition d where d.tenant_id = new.tenant_id and d.campus_id = new.campus_id and d.chain_key = new.from_chain_key)
     or not exists (select 1 from workflow_definition d where d.tenant_id = new.tenant_id and d.campus_id = new.campus_id and d.chain_key = new.to_chain_key) then
    raise exception 'both chains must exist on this campus' using errcode = 'check_violation'; end if;
  if (select count(*) from workflow_route r where r.tenant_id = new.tenant_id and r.campus_id = new.campus_id and r.from_chain_key = new.from_chain_key and r.retired_at is null) >= 5 then
    raise exception 'a chain can have at most 5 routes' using errcode = 'check_violation'; end if;
  return new;
end $$;
create trigger workflow_route_check before insert or update or delete on workflow_route for each row execute function workflow_route_guard();

alter table workflow_route enable row level security;
alter table workflow_route force row level security;
create policy tenant_isolation on workflow_route using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert, update (retired_at) on workflow_route to schoomano_app;

-- The chain a request for this amount should really use: the published chain of the route with the highest threshold the
-- amount reaches, or the chain asked for when no route applies (or the target has no published version).
create function workflow_route_chain(p_chain uuid, p_amount bigint) returns uuid
  language sql stable set search_path = public as $$
  select coalesce((
    select t.id
      from workflow_definition f
      join workflow_route r on r.tenant_id = f.tenant_id and r.campus_id = f.campus_id and r.from_chain_key = f.chain_key and r.retired_at is null
      join workflow_definition t on t.tenant_id = r.tenant_id and t.campus_id = r.campus_id and t.chain_key = r.to_chain_key and t.status = 'PUBLISHED'
     where f.id = p_chain and p_amount is not null and r.min_amount_paise <= p_amount
     order by r.min_amount_paise desc limit 1), p_chain);
$$;
grant execute on function workflow_route_chain(uuid, bigint) to schoomano_app;
