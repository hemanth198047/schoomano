-- B117: photos of a maintenance problem. A photo is a PNG or JPEG of at most 5 MB, a request has at most 5, and a
-- resolved request takes no more. Photos are permanent: no update, no delete. Stored size and checksum must match the bytes.
create table maintenance_photo (
  id           uuid primary key default gen_random_uuid(),
  tenant_id    uuid not null references tenant(id),
  request_id   uuid not null,
  file_name    text not null check (char_length(btrim(file_name)) between 1 and 120),
  content_type text not null check (content_type in ('image/png', 'image/jpeg')),
  size_bytes   integer not null check (size_bytes between 1 and 5242880),
  sha256       text not null check (sha256 ~ '^[0-9a-f]{64}$'),
  content      bytea not null,
  uploaded_by  uuid not null,
  uploaded_at  timestamptz not null default clock_timestamp(),
  unique (tenant_id, id),
  foreign key (tenant_id, request_id) references maintenance_request(tenant_id, id),
  foreign key (tenant_id, uploaded_by) references person(tenant_id, id)
);
create index maintenance_photo_by_request on maintenance_photo (tenant_id, request_id, uploaded_at);

create function maintenance_photo_guard() returns trigger language plpgsql as $$
begin
  if tg_op <> 'INSERT' then
    raise exception 'photos are permanent' using errcode = 'check_violation';
  end if;
  if new.size_bytes <> octet_length(new.content) then
    raise exception 'the stored size does not match the photo' using errcode = 'check_violation';
  end if;
  if new.sha256 <> encode(sha256(new.content), 'hex') then
    raise exception 'the stored checksum does not match the photo' using errcode = 'check_violation';
  end if;
  if (select status from maintenance_request where tenant_id = new.tenant_id and id = new.request_id) = 'RESOLVED' then
    raise exception 'a resolved request takes no new photos' using errcode = 'check_violation';
  end if;
  if (select count(*) from maintenance_photo p where p.tenant_id = new.tenant_id and p.request_id = new.request_id) >= 5 then
    raise exception 'a request has at most 5 photos' using errcode = 'check_violation';
  end if;
  return new;
end $$;
create trigger maintenance_photo_check before insert or update or delete on maintenance_photo
  for each row execute function maintenance_photo_guard();

alter table maintenance_photo enable row level security;
alter table maintenance_photo force row level security;
create policy tenant_isolation on maintenance_photo using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert on maintenance_photo to schoomano_app;
