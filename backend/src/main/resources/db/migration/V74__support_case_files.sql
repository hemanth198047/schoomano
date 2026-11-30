-- B101 files kept with a support case (M10, item 3): a report from an outside professional, a letter from home, a scan of a plan.
--  * A case and its notes are permanent, so its files are too: no update, no delete.
--  * A file is at most 5 MB, one of PDF, PNG or JPEG (the API decides the type from the bytes), and a case has at most 10 files.
--  * A closed case takes no new files. The stored size and checksum must match the stored bytes.

create table support_case_file (
  id           uuid primary key default gen_random_uuid(),
  tenant_id    uuid not null references tenant(id),
  case_id      uuid not null,
  file_name    text not null check (char_length(btrim(file_name)) between 1 and 120),
  content_type text not null check (content_type in ('application/pdf', 'image/png', 'image/jpeg')),
  size_bytes   integer not null check (size_bytes between 1 and 5242880),
  sha256       text not null check (sha256 ~ '^[0-9a-f]{64}$'),
  content      bytea not null,
  uploaded_by  uuid not null,
  uploaded_at  timestamptz not null default clock_timestamp(),
  unique (tenant_id, id),
  foreign key (tenant_id, case_id) references student_support_case(tenant_id, id),
  foreign key (tenant_id, uploaded_by) references person(tenant_id, id)
);
create index support_case_file_by_case on support_case_file (tenant_id, case_id, uploaded_at);

create function support_case_file_guard() returns trigger language plpgsql as $$
begin
  if tg_op <> 'INSERT' then
    raise exception 'case files are permanent' using errcode = 'check_violation';
  end if;
  if octet_length(new.content) <> new.size_bytes then
    raise exception 'the stored size does not match the file' using errcode = 'check_violation';
  end if;
  if new.sha256 <> encode(sha256(new.content), 'hex') then
    raise exception 'the stored checksum does not match the file' using errcode = 'check_violation';
  end if;
  if (select status from student_support_case where tenant_id = new.tenant_id and id = new.case_id) = 'CLOSED' then
    raise exception 'a closed case takes no new files' using errcode = 'check_violation';
  end if;
  if (select count(*) from support_case_file f where f.tenant_id = new.tenant_id and f.case_id = new.case_id) >= 10 then
    raise exception 'a case has at most 10 files' using errcode = 'check_violation';
  end if;
  return new;
end $$;
create trigger support_case_file_check before insert or update or delete on support_case_file
  for each row execute function support_case_file_guard();

alter table support_case_file enable row level security;
alter table support_case_file force row level security;
create policy tenant_isolation on support_case_file using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert on support_case_file to schoomano_app;
