-- B83 a maintenance request can be given to a named member of staff (M21).
--  * The assignee must be active staff of the request's campus (staff_profile).
--  * The assignee can be changed or cleared while the request is open or in progress, never after it is resolved.

alter table maintenance_request add column assigned_to uuid;
alter table maintenance_request add constraint maintenance_request_assignee_fk
  foreign key (tenant_id, assigned_to) references person(tenant_id, id);

create function maintenance_assign_guard() returns trigger language plpgsql as $$
begin
  if new.assigned_to is not distinct from old.assigned_to then
    return new;
  end if;
  if old.status = 'RESOLVED' then
    raise exception 'a resolved request keeps its assignee' using errcode = 'check_violation';
  end if;
  if new.assigned_to is not null and not exists (
       select 1 from staff_profile s where s.tenant_id = new.tenant_id and s.person_id = new.assigned_to
          and s.campus_id = new.campus_id and s.status = 'ACTIVE') then
    raise exception 'the assignee must be active staff of this campus' using errcode = 'check_violation';
  end if;
  return new;
end $$;
create trigger maintenance_assign_check before update on maintenance_request
  for each row execute function maintenance_assign_guard();

grant update (assigned_to) on maintenance_request to schoomano_app;
