-- B85 files kept with compliance evidence (M24, and the first use of the shared upload rules by a second module).
--  * Evidence is permanent, so its files are too: no update, no delete.
--  * A file is at most 5 MB, one of PDF, PNG or JPEG (the API decides the type from the bytes), and an item of evidence has at most 5 files.
--  * The stored size and checksum must match the stored bytes.

alter table compliance_evidence add constraint compliance_evidence_tenant_id_key unique (tenant_id, id);

create table compliance_evidence_file (
  id           uuid primary key default gen_random_uuid(),
  tenant_id    uuid not null references tenant(id),
  evidence_id  uuid not null,
  file_name    text not null check (char_length(btrim(file_name)) between 1 and 120),
  content_type text not null check (content_type in ('application/pdf', 'image/png', 'image/jpeg')),
  size_bytes   integer not null check (size_bytes between 1 and 5242880),
  sha256       text not null check (sha256 ~ '^[0-9a-f]{64}$'),
  content      bytea not null,
  uploaded_by  uuid not null,
  uploaded_at  timestamptz not null default clock_timestamp(),
  unique (tenant_id, id),
  foreign key (tenant_id, evidence_id) references compliance_evidence(tenant_id, id),
  foreign key (tenant_id, uploaded_by) references person(tenant_id, id)
);
create index compliance_evidence_file_by_evidence on compliance_evidence_file (tenant_id, evidence_id);

create function compliance_evidence_file_guard() returns trigger language plpgsql as $$
begin
  if tg_op <> 'INSERT' then
    raise exception 'evidence files are permanent' using errcode = 'check_violation';
  end if;
  if octet_length(new.content) <> new.size_bytes then
    raise exception 'the stored size does not match the file' using errcode = 'check_violation';
  end if;
  if (select count(*) from compliance_evidence_file where tenant_id = new.tenant_id and evidence_id = new.evidence_id) >= 5 then
    raise exception 'an item of evidence can have at most 5 files' using errcode = 'check_violation';
  end if;
  return new;
end $$;
create trigger compliance_evidence_file_check before insert or update or delete on compliance_evidence_file
  for each row execute function compliance_evidence_file_guard();

alter table compliance_evidence_file enable row level security;
alter table compliance_evidence_file force row level security;
create policy tenant_isolation on compliance_evidence_file using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert on compliance_evidence_file to schoomano_app;
