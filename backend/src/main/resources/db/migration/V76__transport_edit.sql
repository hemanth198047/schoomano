-- B104/B105: edit vehicles, routes and stops. Setup data can change, but never in a way that strands students already on a route.

-- Vehicles: a capacity cannot drop below the students on any running route that uses it, a vehicle in use cannot be retired,
-- and a vehicle never moves campus.
create function vehicle_guard() returns trigger language plpgsql as $$
declare most int;
begin
  if tg_op = 'DELETE' then raise exception 'vehicles are retired, not deleted' using errcode = 'check_violation'; end if;
  if tg_op = 'UPDATE' then
    if new.campus_id is distinct from old.campus_id then
      raise exception 'a vehicle cannot move campus' using errcode = 'check_violation';
    end if;
    if new.capacity < old.capacity then
      select coalesce(max(n), 0) into most from (
        select count(*) n from transport_assignment a join transport_route r on r.tenant_id = a.tenant_id and r.id = a.route_id
         where r.tenant_id = new.tenant_id and r.vehicle_id = new.id and a.status = 'ACTIVE' group by r.id) x;
      if most > new.capacity then
        raise exception 'the vehicle is too small for the students on its route' using errcode = 'check_violation';
      end if;
    end if;
    if old.active and not new.active and exists (
        select 1 from transport_route r where r.tenant_id = new.tenant_id and r.vehicle_id = new.id and r.active) then
      raise exception 'the vehicle is on a running route' using errcode = 'check_violation';
    end if;
  end if;
  return new;
end $$;
create trigger vehicle_check before update or delete on vehicle for each row execute function vehicle_guard();

-- Routes: a route never moves campus, cannot take a retired vehicle, and cannot stop running while students are on it.
create function route_edit_guard() returns trigger language plpgsql as $$
begin
  if new.campus_id is distinct from old.campus_id then
    raise exception 'a route cannot move campus' using errcode = 'check_violation';
  end if;
  if new.vehicle_id is distinct from old.vehicle_id and new.vehicle_id is not null
     and not exists (select 1 from vehicle v where v.tenant_id = new.tenant_id and v.id = new.vehicle_id and v.active and v.campus_id = new.campus_id) then
    raise exception 'choose a running vehicle of this campus' using errcode = 'check_violation';
  end if;
  if old.active and not new.active and exists (
      select 1 from transport_assignment a where a.tenant_id = new.tenant_id and a.route_id = new.id and a.status = 'ACTIVE') then
    raise exception 'students are still on this route' using errcode = 'check_violation';
  end if;
  return new;
end $$;
create trigger transport_route_edit_check before update on transport_route for each row execute function route_edit_guard();

-- Stops: rename, retime, reorder, and remove a stop only while no one has ever used it. A stop stays on its route.
create function route_stop_guard() returns trigger language plpgsql as $$
begin
  if tg_op = 'DELETE' then
    if exists (select 1 from transport_assignment a where a.tenant_id = old.tenant_id and a.stop_id = old.id) then
      raise exception 'students have used this stop' using errcode = 'check_violation';
    end if;
    return old;
  end if;
  if new.route_id is distinct from old.route_id then
    raise exception 'a stop cannot move to another route' using errcode = 'check_violation';
  end if;
  return new;
end $$;
create trigger route_stop_check before update or delete on route_stop for each row execute function route_stop_guard();

grant update (name, pickup_time, sequence), delete on route_stop to schoomano_app;
