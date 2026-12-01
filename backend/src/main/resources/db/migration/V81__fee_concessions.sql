-- B112: a concession lowers what one child is charged in a year, by a percentage or a fixed amount, for one fee head or for all.
-- It is applied when an invoice is issued; invoices already issued are never changed. A concession ends (is revoked), it is never edited or deleted.
create table fee_concession (
  id               uuid primary key default gen_random_uuid(),
  tenant_id        uuid not null references tenant(id),
  academic_year_id uuid not null,
  student_person_id uuid not null,
  fee_head_id      uuid,
  kind             text not null check (kind in ('PERCENT', 'FIXED')),
  percent          smallint,
  amount_paise     bigint,
  reason           text not null check (char_length(btrim(reason)) between 5 and 200),
  created_by       uuid not null,
  created_at       timestamptz not null default clock_timestamp(),
  revoked_at       timestamptz,
  revoked_by       uuid,
  unique (tenant_id, id),
  foreign key (tenant_id, academic_year_id) references academic_year(tenant_id, id),
  foreign key (tenant_id, student_person_id) references person(tenant_id, id),
  foreign key (tenant_id, fee_head_id) references fee_head(tenant_id, id),
  foreign key (tenant_id, created_by) references person(tenant_id, id),
  foreign key (tenant_id, revoked_by) references person(tenant_id, id),
  constraint fee_concession_value_check check (
    (kind = 'PERCENT' and percent between 1 and 100 and amount_paise is null)
    or (kind = 'FIXED' and amount_paise between 1 and 100000000 and percent is null)),
  constraint fee_concession_revoked_check check ((revoked_at is null) = (revoked_by is null))
);
-- One running concession per child, year and fee head (or "all heads").
create unique index fee_concession_running on fee_concession
  (tenant_id, academic_year_id, student_person_id, coalesce(fee_head_id, '00000000-0000-0000-0000-000000000000'::uuid))
  where revoked_at is null;
create index fee_concession_by_student on fee_concession (tenant_id, student_person_id, academic_year_id);

create function fee_concession_guard() returns trigger language plpgsql as $$
begin
  if tg_op = 'DELETE' then raise exception 'concessions are ended, not deleted' using errcode = 'check_violation'; end if;
  if tg_op = 'INSERT' then
    if new.revoked_at is not null then raise exception 'a concession starts running' using errcode = 'check_violation'; end if;
    if not exists (select 1 from student_enrollment e join academic_year y on y.tenant_id = e.tenant_id and y.id = new.academic_year_id
                    where e.tenant_id = new.tenant_id and e.student_person_id = new.student_person_id and e.academic_year_id = y.id) then
      raise exception 'the child is not enrolled in this year' using errcode = 'check_violation';
    end if;
    if new.fee_head_id is not null and not exists (
        select 1 from fee_head h join academic_year y on y.tenant_id = h.tenant_id and y.campus_id = h.campus_id
         where h.tenant_id = new.tenant_id and h.id = new.fee_head_id and y.id = new.academic_year_id) then
      raise exception 'the fee head is of another campus' using errcode = 'check_violation';
    end if;
  else
    if old.revoked_at is not null then raise exception 'this concession has already ended' using errcode = 'check_violation'; end if;
    if new.id is distinct from old.id or new.kind is distinct from old.kind or new.percent is distinct from old.percent
       or new.amount_paise is distinct from old.amount_paise or new.reason is distinct from old.reason
       or new.student_person_id is distinct from old.student_person_id or new.fee_head_id is distinct from old.fee_head_id
       or new.academic_year_id is distinct from old.academic_year_id or new.created_by is distinct from old.created_by then
      raise exception 'a concession is ended, not changed' using errcode = 'check_violation';
    end if;
  end if;
  return new;
end $$;
create trigger fee_concession_check before insert or update or delete on fee_concession for each row execute function fee_concession_guard();

alter table fee_concession enable row level security;
alter table fee_concession force row level security;
create policy tenant_isolation on fee_concession using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert, update (revoked_at, revoked_by) on fee_concession to schoomano_app;
