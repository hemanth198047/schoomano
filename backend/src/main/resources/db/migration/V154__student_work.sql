-- B206 / M08: a child's own work for a piece of homework, kept as files (a photo of a notebook page, a scan). The children have
-- no accounts, so a guardian or the class's teacher adds it on the child's behalf. The row only names the child and the homework
-- (files hang from it through the shared attachment table); the child must be in the class and the homework not cancelled.
create table student_work (
  id                uuid primary key default gen_random_uuid(),
  tenant_id         uuid not null references tenant(id),
  homework_id       uuid not null,
  student_person_id uuid not null,
  created_by        uuid not null,
  created_at        timestamptz not null default clock_timestamp(),
  unique (tenant_id, id),
  unique (tenant_id, homework_id, student_person_id),
  foreign key (tenant_id, homework_id) references homework(tenant_id, id),
  foreign key (tenant_id, student_person_id) references person(tenant_id, id),
  foreign key (tenant_id, created_by) references person(tenant_id, id)
);

create function student_work_guard() returns trigger language plpgsql as $$
begin
  if tg_op <> 'INSERT' then raise exception 'student work records are kept' using errcode = 'check_violation'; end if;
  if not exists (select 1 from homework h where h.tenant_id = new.tenant_id and h.id = new.homework_id and h.status = 'ACTIVE') then
    raise exception 'the homework is cancelled' using errcode = 'check_violation';
  end if;
  if not exists (select 1 from homework h join student_enrollment e on e.tenant_id = h.tenant_id and e.class_section_id = h.class_section_id
                  where h.tenant_id = new.tenant_id and h.id = new.homework_id and e.student_person_id = new.student_person_id and e.status = 'ENROLLED') then
    raise exception 'the child is not in this class' using errcode = 'check_violation';
  end if;
  return new;
end $$;
create trigger student_work_check before insert or update or delete on student_work for each row execute function student_work_guard();

alter table student_work enable row level security;
alter table student_work force row level security;
create policy tenant_isolation on student_work using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert on student_work to schoomano_app;

alter table attachment drop constraint attachment_kind_check;
alter table attachment add constraint attachment_kind_check
  check (kind in ('HOMEWORK','PURCHASE_REQUEST','STAFF_CONTRACT','ADMISSION','NOTICE','NOTICE_SCHEDULED','WORKFLOW_REQUEST','SAFEGUARDING_REPORT','LEAVE_REQUEST','STUDENT_WORK'));
