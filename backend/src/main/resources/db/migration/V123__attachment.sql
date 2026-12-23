-- B163: one table for files attached to records of several modules (homework, purchase requests, staff contracts, admissions).
-- The owner is checked by the API (each module decides who may add and read); the table keeps the file honest:
--  * at most 5 files per record, each at most 5 MB, PDF, PNG or JPEG (the API decides the type from the bytes);
--  * the stored size and checksum must match the bytes; a file is never edited.
create table attachment (
  id           uuid primary key default gen_random_uuid(),
  tenant_id    uuid not null references tenant(id),
  kind         text not null check (kind in ('HOMEWORK','PURCHASE_REQUEST','STAFF_CONTRACT','ADMISSION','NOTICE')),
  owner_id     uuid not null,
  file_name    text not null check (char_length(btrim(file_name)) between 1 and 120),
  content_type text not null check (content_type in ('application/pdf', 'image/png', 'image/jpeg')),
  size_bytes   integer not null check (size_bytes between 1 and 5242880),
  sha256       text not null check (sha256 ~ '^[0-9a-f]{64}$'),
  content      bytea not null,
  uploaded_by  uuid not null,
  uploaded_at  timestamptz not null default clock_timestamp(),
  unique (tenant_id, id),
  foreign key (tenant_id, uploaded_by) references person(tenant_id, id)
);
create index attachment_by_owner on attachment (tenant_id, kind, owner_id, uploaded_at);

create function attachment_guard() returns trigger language plpgsql as $$
begin
  if tg_op = 'UPDATE' then raise exception 'a file is never edited' using errcode = 'check_violation'; end if;
  if tg_op = 'INSERT' then
    if octet_length(new.content) <> new.size_bytes then raise exception 'the stored size does not match the file' using errcode = 'check_violation'; end if;
    if new.sha256 <> encode(sha256(new.content), 'hex') then raise exception 'the stored checksum does not match the file' using errcode = 'check_violation'; end if;
    if (select count(*) from attachment a where a.tenant_id = new.tenant_id and a.kind = new.kind and a.owner_id = new.owner_id) >= 5 then
      raise exception 'a record can have at most 5 files' using errcode = 'check_violation';
    end if;
  end if;
  return coalesce(new, old);
end $$;
create trigger attachment_check before insert or update or delete on attachment for each row execute function attachment_guard();

alter table attachment enable row level security;
alter table attachment force row level security;
create policy tenant_isolation on attachment using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert, delete on attachment to schoomano_app;
