-- B132 / M16 leave carried forward. HR adds days from last year's unused leave to a person's balance for this year, with a reason.
-- Each person, year and type is carried once and never changed; HR cannot carry days for themselves. The balance check at approval
-- counts the carried days.
create table leave_carry_forward (
  id               uuid primary key default gen_random_uuid(),
  tenant_id        uuid not null references tenant(id),
  person_id        uuid not null,
  academic_year_id uuid not null,
  leave_type       text not null check (leave_type in ('CASUAL','SICK','EARNED')),
  days             numeric(4,1) not null check (days >= 0.5 and days <= 60),
  reason           text not null check (char_length(btrim(reason)) between 5 and 300),
  granted_by       uuid not null,
  granted_at       timestamptz not null default now(),
  unique (tenant_id, person_id, academic_year_id, leave_type),
  foreign key (tenant_id, person_id) references staff_profile(tenant_id, person_id),
  foreign key (tenant_id, academic_year_id) references academic_year(tenant_id, id),
  foreign key (tenant_id, granted_by) references person(tenant_id, id),
  check (granted_by <> person_id)
);
alter table leave_carry_forward enable row level security;
alter table leave_carry_forward force row level security;
create policy tenant_isolation on leave_carry_forward using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert on leave_carry_forward to schoomano_app;
create function leave_carry_guard() returns trigger language plpgsql as $$
begin
  if tg_op <> 'INSERT' then raise exception 'carried leave is kept as granted' using errcode = 'check_violation'; end if;
  return new;
end $$;
create trigger leave_carry_guard before insert or update or delete on leave_carry_forward for each row execute function leave_carry_guard();

create or replace function hr_guard() returns trigger language plpgsql as $$
declare allowance numeric; used numeric;
begin
  if tg_table_name = 'staff_profile' then
    if tg_op = 'DELETE' then raise exception 'staff records are not deleted' using errcode = 'check_violation'; end if;
    if exists (select 1 from student_enrollment where student_person_id = new.person_id) then
      raise exception 'a student cannot have a staff profile' using errcode = 'check_violation';
    end if;
    new.updated_at := now();
    return new;
  end if;
  -- leave_request
  if tg_op = 'DELETE' then raise exception 'leave requests are permanent' using errcode = 'check_violation'; end if;
  if tg_op = 'INSERT' then
    if exists (select 1 from leave_request l where l.tenant_id = new.tenant_id and l.person_id = new.person_id
                  and l.status in ('PENDING','APPROVED') and l.from_date <= new.to_date and l.to_date >= new.from_date
                  and not (l.half_day is not null and new.half_day is not null and l.half_day <> new.half_day)) then
      raise exception 'overlapping leave' using errcode = 'check_violation';
    end if;
    return new;
  end if;
  if (new.person_id, new.leave_type, new.from_date, new.to_date, new.days, new.campus_id, new.academic_year_id, new.half_day)
     is distinct from (old.person_id, old.leave_type, old.from_date, old.to_date, old.days, old.campus_id, old.academic_year_id, old.half_day) then
    raise exception 'a leave request cannot be edited' using errcode = 'check_violation';
  end if;
  if new.status = old.status then return new; end if;
  if old.status <> 'PENDING' then
    raise exception 'a decided request is final' using errcode = 'check_violation';
  end if;
  if new.status = 'APPROVED' then
    if new.decided_by is null or new.decided_by = new.person_id then
      raise exception 'leave must be approved by someone else' using errcode = 'check_violation';
    end if;
    if new.leave_type <> 'UNPAID' then
      perform pg_advisory_xact_lock(hashtext(new.person_id::text || new.academic_year_id::text));
      select coalesce(max(a.days), 0) + coalesce((select sum(c.days) from leave_carry_forward c where c.tenant_id = new.tenant_id and c.person_id = new.person_id
          and c.academic_year_id = new.academic_year_id and c.leave_type = new.leave_type), 0) into allowance from leave_allowance a
       where a.tenant_id = new.tenant_id and a.campus_id = new.campus_id and a.academic_year_id = new.academic_year_id and a.leave_type = new.leave_type;
      select coalesce(sum(l.days), 0) into used from leave_request l
       where l.tenant_id = new.tenant_id and l.person_id = new.person_id and l.academic_year_id = new.academic_year_id
         and l.leave_type = new.leave_type and l.status = 'APPROVED' and l.id <> new.id;
      if used + new.days > allowance then
        raise exception 'insufficient leave balance' using errcode = 'check_violation';
      end if;
    end if;
  end if;
  new.decided_at := now();
  return new;
end $$;
