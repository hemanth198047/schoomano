-- B180 / M07: teaching resources for a curriculum unit: web links, videos, books and worksheets that the teachers of the
-- grade add and everyone who can read the syllabus sees. A link or video must be an https address; a unit keeps at most 30
-- resources; a resource is never edited, only taken down (by the person who added it or a curriculum manager), and the
-- row is kept with who removed it and when.

create table curriculum_resource (
  id         uuid primary key default gen_random_uuid(),
  tenant_id  uuid not null references tenant(id),
  unit_id    uuid not null,
  kind       text not null check (kind in ('LINK', 'VIDEO', 'BOOK', 'WORKSHEET', 'OTHER')),
  title      text not null check (char_length(btrim(title)) between 3 and 160),
  url        text check (url is null or (url ~ '^https://[^ ]+$' and char_length(url) <= 500)),
  note       text check (note is null or char_length(note) <= 500),
  added_by   uuid not null,
  added_at   timestamptz not null default clock_timestamp(),
  removed_by uuid,
  removed_at timestamptz,
  unique (tenant_id, id),
  foreign key (tenant_id, unit_id) references curriculum_unit(tenant_id, id),
  foreign key (tenant_id, added_by) references person(tenant_id, id),
  foreign key (tenant_id, removed_by) references person(tenant_id, id),
  check (kind not in ('LINK', 'VIDEO') or url is not null),
  check ((removed_by is null) = (removed_at is null))
);
create index curriculum_resource_unit_idx on curriculum_resource (tenant_id, unit_id, added_at);

create function curriculum_resource_guard() returns trigger language plpgsql as $$
begin
  if tg_op = 'DELETE' then raise exception 'resources are kept' using errcode = 'check_violation'; end if;
  if tg_op = 'INSERT' then
    if (select count(*) from curriculum_resource r where r.tenant_id = new.tenant_id and r.unit_id = new.unit_id and r.removed_at is null) >= 30 then
      raise exception 'a unit has at most 30 resources' using errcode = 'check_violation'; end if;
    if new.removed_at is not null then raise exception 'a resource starts in use' using errcode = 'check_violation'; end if;
    return new;
  end if;
  if (new.unit_id, new.kind, new.title, new.url, new.note, new.added_by, new.added_at)
     is distinct from (old.unit_id, old.kind, old.title, old.url, old.note, old.added_by, old.added_at) then
    raise exception 'a resource is taken down, not edited' using errcode = 'check_violation'; end if;
  if old.removed_at is not null then raise exception 'the resource is already taken down' using errcode = 'check_violation'; end if;
  return new;
end $$;
create trigger curriculum_resource_check before insert or update or delete on curriculum_resource for each row execute function curriculum_resource_guard();

alter table curriculum_resource enable row level security;
alter table curriculum_resource force row level security;
create policy tenant_isolation on curriculum_resource using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert, update (removed_by, removed_at) on curriculum_resource to schoomano_app;
