-- B115: what a room has in it (projector, 30 chairs, a first-aid kit). One line per item per room; the count can be
-- changed, the item cannot be renamed, and lines are removed when the thing leaves. Only active rooms gain lines.
create table room_equipment (
  id         uuid primary key default gen_random_uuid(),
  tenant_id  uuid not null references tenant(id),
  room_id    uuid not null,
  item       text not null check (char_length(btrim(item)) between 2 and 60),
  quantity   integer not null check (quantity between 1 and 999),
  created_by uuid not null,
  created_at timestamptz not null default clock_timestamp(),
  unique (tenant_id, id),
  foreign key (tenant_id, room_id) references room(tenant_id, id),
  foreign key (tenant_id, created_by) references person(tenant_id, id)
);
create unique index room_equipment_item on room_equipment (tenant_id, room_id, lower(btrim(item)));

alter table room_equipment enable row level security;
alter table room_equipment force row level security;
create policy tenant_isolation on room_equipment using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert, update (quantity), delete on room_equipment to schoomano_app;

create function room_equipment_guard() returns trigger language plpgsql as $$
begin
  if tg_op = 'UPDATE' then
    if (new.room_id, new.item, new.created_by) is distinct from (old.room_id, old.item, old.created_by) then
      raise exception 'only the count of an item can change' using errcode = 'check_violation';
    end if;
    return new;
  end if;
  if (select status from room where tenant_id = new.tenant_id and id = new.room_id) <> 'ACTIVE' then
    raise exception 'the room is retired' using errcode = 'check_violation';
  end if;
  return new;
end $$;
create trigger room_equipment_check before insert or update on room_equipment for each row execute function room_equipment_guard();
