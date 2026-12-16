-- B135 / M17 vehicle and driver documents. Each vehicle (or driver, a staff person) carries current papers by kind with an expiry date;
-- a newer paper of the same kind replaces the old one, which stays on record. Nothing is edited or deleted.
create table transport_document (
  id            uuid primary key default gen_random_uuid(),
  tenant_id     uuid not null references tenant(id),
  campus_id     uuid not null,
  vehicle_id    uuid,
  person_id     uuid,
  kind          text not null check (kind in ('INSURANCE','FITNESS','PUC','PERMIT','LICENCE','BADGE','OTHER')),
  reference     text not null check (char_length(btrim(reference)) between 2 and 60),
  issued_on     date,
  valid_until   date not null,
  recorded_by   uuid not null,
  recorded_at   timestamptz not null default now(),
  superseded_at timestamptz,
  unique (tenant_id, id),
  foreign key (tenant_id, campus_id) references campus(tenant_id, id),
  foreign key (tenant_id, vehicle_id) references vehicle(tenant_id, id),
  foreign key (tenant_id, person_id) references person(tenant_id, id),
  foreign key (tenant_id, recorded_by) references person(tenant_id, id),
  check ((vehicle_id is null) <> (person_id is null)),
  check (issued_on is null or valid_until >= issued_on),
  check ((vehicle_id is not null and kind in ('INSURANCE','FITNESS','PUC','PERMIT','OTHER')) or (person_id is not null and kind in ('LICENCE','BADGE','OTHER')))
);
create unique index transport_document_current_vehicle on transport_document (tenant_id, vehicle_id, kind) where vehicle_id is not null and superseded_at is null;
create unique index transport_document_current_person on transport_document (tenant_id, person_id, kind) where person_id is not null and superseded_at is null;
alter table transport_document enable row level security;
alter table transport_document force row level security;
create policy tenant_isolation on transport_document using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert, update (superseded_at) on transport_document to schoomano_app;

create function transport_document_guard() returns trigger language plpgsql as $$
begin
  if tg_op = 'DELETE' then raise exception 'transport papers are kept' using errcode = 'check_violation'; end if;
  if tg_op = 'INSERT' then
    if new.vehicle_id is not null and not exists (select 1 from vehicle v where v.tenant_id = new.tenant_id and v.id = new.vehicle_id and v.campus_id = new.campus_id) then
      raise exception 'the vehicle belongs to another campus' using errcode = 'check_violation'; end if;
    if new.person_id is not null and not exists (select 1 from role_grant g where g.tenant_id = new.tenant_id and g.person_id = new.person_id) then
      raise exception 'a driver must be a staff member' using errcode = 'check_violation'; end if;
    if new.superseded_at is not null then raise exception 'a new paper is current' using errcode = 'check_violation'; end if;
    return new;
  end if;
  if old.superseded_at is not null or new.superseded_at is null
     or (new.tenant_id, new.campus_id, new.vehicle_id, new.person_id, new.kind, new.reference, new.issued_on, new.valid_until, new.recorded_by, new.recorded_at)
        is distinct from (old.tenant_id, old.campus_id, old.vehicle_id, old.person_id, old.kind, old.reference, old.issued_on, old.valid_until, old.recorded_by, old.recorded_at) then
    raise exception 'a paper can only be replaced, once' using errcode = 'check_violation'; end if;
  return new;
end $$;
create trigger transport_document_guard before insert or update or delete on transport_document for each row execute function transport_document_guard();
