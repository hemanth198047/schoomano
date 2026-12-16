-- B140 / M01 custom roles. A school can define its own role as a bundle of everyday permissions (the application limits which ones;
-- nothing that changes money, roles, configuration or restricted records can be put in a custom role). A custom role is given to
-- staff like any other, for one campus. It cannot be retired while someone still holds it, and its record is never deleted.
create table custom_role (
  id           uuid primary key default gen_random_uuid(),
  tenant_id    uuid not null references tenant(id),
  role_key     text not null check (role_key ~ '^custom_[a-z0-9_]{2,30}$'),
  display_name text not null check (char_length(btrim(display_name)) between 3 and 60),
  description  text check (description is null or char_length(description) <= 300),
  permissions  text[] not null check (cardinality(permissions) between 1 and 40),
  created_by   uuid not null,
  created_at   timestamptz not null default now(),
  retired_at   timestamptz,
  retired_by   uuid,
  unique (tenant_id, role_key),
  unique (tenant_id, id),
  foreign key (tenant_id, created_by) references person(tenant_id, id),
  foreign key (tenant_id, retired_by) references person(tenant_id, id),
  check ((retired_at is null) = (retired_by is null))
);
create unique index custom_role_name_unique on custom_role (tenant_id, lower(display_name)) where retired_at is null;
alter table custom_role enable row level security;
alter table custom_role force row level security;
create policy tenant_isolation on custom_role using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert, update (display_name, description, permissions, retired_at, retired_by) on custom_role to schoomano_app;

create function custom_role_guard() returns trigger language plpgsql as $$
begin
  if tg_op = 'DELETE' then raise exception 'roles are kept' using errcode = 'check_violation'; end if;
  if tg_op = 'INSERT' then
    if new.retired_at is not null then raise exception 'a new role is not retired' using errcode = 'check_violation'; end if;
    return new;
  end if;
  if (new.tenant_id, new.role_key, new.created_by, new.created_at) is distinct from (old.tenant_id, old.role_key, old.created_by, old.created_at) then
    raise exception 'a role key cannot change' using errcode = 'check_violation'; end if;
  if old.retired_at is not null then raise exception 'a retired role stays retired' using errcode = 'check_violation'; end if;
  if new.retired_at is not null and exists (
       select 1 from role_grant g where g.tenant_id = old.tenant_id and g.role_key = old.role_key and (g.valid_to is null or g.valid_to > now())) then
    raise exception 'someone still holds this role' using errcode = 'check_violation'; end if;
  return new;
end $$;
create trigger custom_role_guard before insert or update or delete on custom_role for each row execute function custom_role_guard();
