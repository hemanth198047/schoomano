-- B100 files attached to a lesson plan (M07, item 3): a teacher's worksheet, slides as PDF, or a photo of the board plan.
--  * A plan is the author's working material, so its files are too: the author can remove a file, and deleting the plan deletes its files.
--  * A file is at most 5 MB, one of PDF, PNG or JPEG (the API decides the type from the bytes), and a plan has at most 5 files.
--  * The stored size and checksum must match the stored bytes. A file is never edited.

create table lesson_plan_file (
  id           uuid primary key default gen_random_uuid(),
  tenant_id    uuid not null references tenant(id),
  plan_id      uuid not null,
  file_name    text not null check (char_length(btrim(file_name)) between 1 and 120),
  content_type text not null check (content_type in ('application/pdf', 'image/png', 'image/jpeg')),
  size_bytes   integer not null check (size_bytes between 1 and 5242880),
  sha256       text not null check (sha256 ~ '^[0-9a-f]{64}$'),
  content      bytea not null,
  uploaded_by  uuid not null,
  uploaded_at  timestamptz not null default clock_timestamp(),
  unique (tenant_id, id),
  foreign key (tenant_id, plan_id) references lesson_plan(tenant_id, id) on delete cascade,
  foreign key (tenant_id, uploaded_by) references person(tenant_id, id)
);
create index lesson_plan_file_by_plan on lesson_plan_file (tenant_id, plan_id, uploaded_at);

create function lesson_plan_file_guard() returns trigger language plpgsql as $$
begin
  if tg_op = 'UPDATE' then
    raise exception 'a file is never edited' using errcode = 'check_violation';
  end if;
  if tg_op = 'INSERT' then
    if octet_length(new.content) <> new.size_bytes then
      raise exception 'the stored size does not match the file' using errcode = 'check_violation';
    end if;
    if new.sha256 <> encode(sha256(new.content), 'hex') then
      raise exception 'the stored checksum does not match the file' using errcode = 'check_violation';
    end if;
    if (select count(*) from lesson_plan_file f where f.tenant_id = new.tenant_id and f.plan_id = new.plan_id) >= 5 then
      raise exception 'a lesson plan can have at most 5 files' using errcode = 'check_violation';
    end if;
  end if;
  return coalesce(new, old);
end $$;
create trigger lesson_plan_file_check before insert or update or delete on lesson_plan_file
  for each row execute function lesson_plan_file_guard();

alter table lesson_plan_file enable row level security;
alter table lesson_plan_file force row level security;
create policy tenant_isolation on lesson_plan_file using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert, delete on lesson_plan_file to schoomano_app;
