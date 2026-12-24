-- B205 / M-files: a school chooses where new attachment files are kept: in the database (default) or on a volume the school's
-- operator has mounted for the service. Each file knows where it is, so changing the choice never loses an old file. The
-- checksum stored with a file is checked again whenever it is read back.
alter table attachment alter column content drop not null;
alter table attachment add column storage_key text;
alter table attachment add constraint attachment_one_home check ((content is null) <> (storage_key is null));
alter table attachment add constraint attachment_key_shape check (storage_key is null or storage_key ~ '^[0-9a-f-]{36}/[0-9a-f]{2}/[0-9a-f-]{36}$');

create or replace function attachment_guard() returns trigger language plpgsql as $$
begin
  if tg_op = 'UPDATE' then raise exception 'a file is never edited' using errcode = 'check_violation'; end if;
  if tg_op = 'INSERT' then
    if new.content is not null then
      if octet_length(new.content) <> new.size_bytes then raise exception 'the stored size does not match the file' using errcode = 'check_violation'; end if;
      if new.sha256 <> encode(sha256(new.content), 'hex') then raise exception 'the stored checksum does not match the file' using errcode = 'check_violation'; end if;
    elsif split_part(new.storage_key, '/', 1) <> new.tenant_id::text then
      raise exception 'a file is kept under its own school' using errcode = 'check_violation';
    end if;
    if (select count(*) from attachment a where a.tenant_id = new.tenant_id and a.kind = new.kind and a.owner_id = new.owner_id) >= 5 then
      raise exception 'a record can have at most 5 files' using errcode = 'check_violation';
    end if;
  end if;
  return coalesce(new, old);
end $$;

create table school_file_storage (
  tenant_id uuid primary key references tenant(id),
  backend   text not null check (backend in ('DATABASE', 'FILESYSTEM')),
  set_by    uuid not null,
  set_at    timestamptz not null default now(),
  foreign key (tenant_id, set_by) references person(tenant_id, id)
);
alter table school_file_storage enable row level security;
alter table school_file_storage force row level security;
create policy tenant_isolation on school_file_storage using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert, update (backend, set_by, set_at) on school_file_storage to schoomano_app;
