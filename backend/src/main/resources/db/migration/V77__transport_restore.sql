-- B107: a retired route can run again, but only with a running vehicle (or none).
create or replace function route_edit_guard() returns trigger language plpgsql as $$
begin
  if new.campus_id is distinct from old.campus_id then
    raise exception 'a route cannot move campus' using errcode = 'check_violation';
  end if;
  if (new.vehicle_id is distinct from old.vehicle_id or (new.active and not old.active)) and new.vehicle_id is not null
     and not exists (select 1 from vehicle v where v.tenant_id = new.tenant_id and v.id = new.vehicle_id and v.active and v.campus_id = new.campus_id) then
    raise exception 'choose a running vehicle of this campus' using errcode = 'check_violation';
  end if;
  if old.active and not new.active and exists (
      select 1 from transport_assignment a where a.tenant_id = new.tenant_id and a.route_id = new.id and a.status = 'ACTIVE') then
    raise exception 'students are still on this route' using errcode = 'check_violation';
  end if;
  return new;
end $$;
