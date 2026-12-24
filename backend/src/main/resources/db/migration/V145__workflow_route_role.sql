-- B193 / M26: a routing rule can also depend on who is asking. "Requests of Rs 20,000 or more from a teacher go to chain B."
-- With no role named, a rule applies to everyone, as before. A rule that names a role wins over one that does not; among
-- rules of the same kind, the highest amount the request reaches wins.

alter table workflow_route add column requester_role_key text check (requester_role_key is null or requester_role_key ~ '^[a-z][a-z0-9_]{2,40}$');
drop index workflow_route_one_threshold;
create unique index workflow_route_one_threshold on workflow_route (tenant_id, campus_id, from_chain_key, min_amount_paise, coalesce(requester_role_key, ''))
  where retired_at is null;

create or replace function workflow_route_guard() returns trigger language plpgsql as $$
begin
  if tg_op = 'DELETE' then raise exception 'routes are kept' using errcode = 'check_violation'; end if;
  if tg_op = 'UPDATE' then
    if (new.campus_id, new.from_chain_key, new.to_chain_key, new.min_amount_paise, new.created_by, new.requester_role_key)
       is distinct from (old.campus_id, old.from_chain_key, old.to_chain_key, old.min_amount_paise, old.created_by, old.requester_role_key) then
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

create function workflow_route_chain(p_chain uuid, p_amount bigint, p_requester uuid) returns uuid
  language sql stable set search_path = public as $$
  select coalesce((
    select t.id
      from workflow_definition f
      join workflow_route r on r.tenant_id = f.tenant_id and r.campus_id = f.campus_id and r.from_chain_key = f.chain_key and r.retired_at is null
      join workflow_definition t on t.tenant_id = r.tenant_id and t.campus_id = r.campus_id and t.chain_key = r.to_chain_key and t.status = 'PUBLISHED'
     where f.id = p_chain and p_amount is not null and r.min_amount_paise <= p_amount
       and (r.requester_role_key is null
            or exists (select 1 from role_grant g where g.tenant_id = r.tenant_id and g.person_id = p_requester and g.role_key = r.requester_role_key
                          and (g.valid_to is null or g.valid_to > now())))
     order by (r.requester_role_key is not null) desc, r.min_amount_paise desc limit 1), p_chain);
$$;
grant execute on function workflow_route_chain(uuid, bigint, uuid) to schoomano_app;
